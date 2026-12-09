# boiler-service

Drives the three devices of the boiler room — the furnace, the hot water pump and the heating
pump — as relays of one Shelly Pro 4. It does not decide whether the house needs heat: once a
minute it asks `water-service` and `heating-service`, and turns their two answers into relay
states.

Part of the smart-home-automation-system organization — org-wide conventions, the
repository map and working rules come from the workspace-level context
(`organization-repository/claude/organization.md`). The user writes the code in this
repository themselves; Claude's default role here is analysis, code review and security
review.

## Role in the system

- Calls: `water-service` (`GET /home/water/status/active`) and `heating-service`
  (`GET /home/heating/status/active`) directly over the cluster network, the Shelly Pro 4
  on the LAN over HTTP, and since HAS-558 its **power guard** (FURNACE GUARD, a Plus 1PM in series
  before the Pro 4, `shelly.actor.plus.guard.*`) - read in every pass, `GET /rpc/Switch.GetStatus?id=0`, and
  switched since HAS-560 (`Switch.Set`, below).
- Runs as **one replica with the `Recreate` strategy** (`deployment-tools/workshop/boiler-service.yaml`, since
  HAS-559): during the rolling update of 1.5.0 the old and the new pod drove the same relays for a few seconds.
- Is called by: anything outside the cluster through `api-gateway-service`
  (`/home/boiler/**`); no service inside the cluster calls it.
- Publishes to: the headers exchange `notification` on the `/notification` virtual host of
  RabbitMQ (HAS-109) — an alert when the Shelly stops answering, read by
  `notification-service`. It consumes nothing.
- **A database of its own since HAS-573**: `home-automation-boiler` on the managed PostgreSQL, the history of the
  states of the furnace (below). R2DBC through the pooled `ConnectionFactory` of `cholewa-commons` (`database.*`,
  `database.pool.max-size` 2 - pinned by `BoilerServiceApplicationTest`), Flyway over JDBC (`flyway-url`, the key
  `flyway-url-boiler` of the secret `database`; built from `database.*` when not set). `database-password` has no
  default in any profile: `cholewa.required-properties` refuses the start without it. Nothing but the history is
  stored: the control state stays in memory.
- Uses libraries: `cholewa-commons` 2.0.0 (error handling and, since 1.8.0 / HAS-206, the
  notification publisher and the name of the RabbitMQ connection), `smart-home-sdk`
  1.31.0 (`SystemActiveReply` only), `shelly-client` 2.8.0 (`Relay`, `ShellyPro4StatusResponse` for the two
  pumps, and `SwitchStatus` for the furnace since HAS-571 and for the power guard; its own clients and MQTT
  decoder are switched off -
  `shelly.client.enabled: false`, pinned by `BoilerServiceApplicationTest`: the devices are called by
  `ShellyClient`).
- Spring Boot 4.2.0 since HAS-558: the classic RabbitMQ support is `spring-boot-starter-rabbitmq` and
  `org.springframework.boot.rabbitmq.autoconfigure` (`RabbitTemplateCustomizer` of `RabbitConfig`) -
  `cholewa-commons` 2.0.0 needs it, the two move together. The Maven plugins the parent manages carry no
  version of their own (only `tidy-maven-plugin` does).
- Endpoints: `GET /home/boiler/status`, a read of the in-memory state, and since HAS-574 the two reads of the history
  of the furnace, `GET /home/boiler/furnace/days` and `/furnace/history` (below).

## The control pass — what must not be broken

`StatusCron.updateStatus` runs with `fixedDelay` one minute (10 s initial delay), so a slow
pass postpones the next one instead of overlapping with it. A pass queries both services, then
`BoilerService.controlBoilerDevices` drives the devices **in a fixed order: hot water pump,
heating pump, furnace** - then **reads the power guard** (HAS-558, below) and, as the last step, **stores the state of
the furnace** (HAS-573, below).

- **The pass is bounded** (HAS-306, `ScheduledPass.bounded` of `cholewa-commons` 1.11.0, `StatusCron.LIMIT`
  3 min): Spring blocks a scheduler thread until a reactive fixed-delay pass completes, and a pass hung on
  a dead connection stopped every task of blinds-service for 1.5 h on 2026-10-22 - here it would leave
  the furnace as it is. **The bound is above the fixed delay on purpose**: a pass may legitimately take
  about two minutes (the two flags at 15 s, six Shelly calls at 15 s each - connect and response - and
  the read of the power guard at 15 s since HAS-558, the store of the state of the furnace at 10 s since HAS-573; the
  reports, 30 s, run after the bound), and a pass
  cut while it drives the furnace is worse than a late one;
  `fixedDelay` never lets two passes overlap, so the bound only ends a pass that will never end. The
  pass is built anew for every run (`StatusCronTest` subscribes twice). **The report of the monitor runs
  after the bound**, not inside it: a cut pass still closes the pass of the monitor (otherwise its calls
  were counted into the next one). The scheduler has the pool of
  10 of the library (one task today). After the reports, still outside the bound, comes the decision on the power of
  the Pro 4 (HAS-559, below).
- **Every step has its own `onErrorResume`** (`skip(...)`). The pass used to be a fail-fast
  `then()` chain: one slow relay reply cancelled the remaining devices, including the furnace,
  which is controlled last and then kept burning until the next successful pass (HAS-128).
  A new step in the chain gets its own `onErrorResume`, never a shared one at the end.
- **Skipping a step is safe only because device state is written exclusively from a device
  response.** `BoilerConfig` (in-memory, one `DeviceStatus` per device) is updated in the
  `doOnNext` of a status read or of a relay command, never from what the service intended. A
  pump that did not confirm it runs is therefore never the reason the furnace fires. Do not
  write state optimistically before the device answered.
- The furnace follows the cached pump states: on when at least one pump works, off when both
  are off. The hot water pump has priority — while it works the heating pump is switched off.
- Device state is re-read from the Shelly only when the cached entry is older than a minute
  (`lastMessage` timestamp). A skipped step leaves the timestamp stale, so the next pass asks
  the device again.
- **An unreachable neighbour means "not active".** `HeatingClient` and `WaterClient` answer
  `active=false` on any error, so a failing `water-service` or `heating-service` makes the
  boiler idle, not stuck on. `ShellyClient` does the opposite: every failure becomes a
  `BoilerException`, which the pass skips.
- All three HTTP clients have a 5 s `responseTimeout` and a 10 s connect timeout
  (`AppConfig`). **No Logbook handler is put on them** (HAS-306): since `cholewa-commons` 1.10.0 the
  injected `WebClient.Builder` carries Logbook in the reactive chain, so every call is logged once, with
  its `traceId` - a `LogbookClientHandler` here would log it a second time, without the trace. When changing a timeout, check what it now aborts — that is how the fail-fast
  chain above became a problem.
- The state lives in the memory of one instance. After a restart every device reads as "not
  working" until the first pass has asked the Shelly, and a second replica would drive the
  same relays from its own copy of the state — do not scale the Deployment.
- The reactive `@Scheduled` method is invoked once and resubscribed for every run. Nothing in
  `updateStatus` is computed while the `Mono` is built — keep time and state reads inside
  operator lambdas or `Mono.defer`, as the services do.

## Burning, not only enabled (HAS-571, epic HAS-570)

Output 0 of the Pro 4PM is the **enable input** of the furnace, not its supply: the relay on means the furnace was
asked to work, and it decides itself whether to fire (not when it is too hot, for one). The power of the output tells
the two apart - in 19 856 logged reads (2026-11-18 - 2026-12-02) the output on drew about 1.5 W (pf about 0.57) in
68 %, 3-8 W in 1 %, about 12 W (pf about 0.94) in 31 %, never above 20 W; the owner (2026-12-02): about 12 W is the
burner on, gas burning.

- **No new call to the device.** `ShellyClient.getFurnaceStatus` reads the same `Switch.GetStatus` as before, but as
  `SwitchStatus` (its `apower` is a `Double`; `ShellyPro4StatusResponse.apower` is an `Integer` and would read 1.5 W
  as 1). `{}` is still a failure (`SWITCH_HAS_OUTPUT`, shared with the power guard). The pumps keep
  `ShellyPro4StatusResponse`.
- **The rule** (`FurnaceService.updateBurning`): burning = output on and `apower` >= `boiler.furnace.burning-from`
  (`FurnaceProperties`, watts, default 8, 3-11 - pinned by `FurnacePropertiesTest`); output off is `false`; output on
  without `apower` is unknown.
- **State from an answer alone**, like every device state here: `DeviceStatus.burning` is a `Boolean`, `null` while
  unknown - before the first read, and after a command that switched the output on until the next read (a command
  that switched it off writes `false`). A failed read or command keeps the last value with its time; so does a power
  cut of the Pro 4 (nothing is written at a cut), until the next read - a client judges `burning` together with the
  age of `lastMessageReply.timestamp`.
- **`GET /home/boiler/status`** carries `furnace.burning`, left out while unknown and for the pumps (`DeviceStatusReply`
  is shared, `NON_NULL`) - the contract of the dashboard task HAS-572, pinned by `BoilerControllerTest`.
- **Not an input of the control pass**: nothing is driven by it, no alert; its history is the table of HAS-573 (below).

## The history of the furnace (HAS-573, epic HAS-570)

The dashboard charts how long the furnace was enabled and how long its burner worked (HAS-574 the reads, HAS-575 the
charts), so the states are stored in the database `home-automation-boiler` - one table, `furnace_state` (Flyway V1):
`id`, `state` (`off` / `idle` / `burning` / `unknown`, a check of the migration) and `changed_at` (the local time of the
house, `TIMESTAMP`, as in media-service). A state lasts from its row to the next one; the last row is found by `id`,
never by the time (it goes back an hour once a year). No backfill: the history starts with the deploy of HAS-573.

- **The rule of the writes: a row on a change only.** `FurnaceStateRecorder` keeps the latest state a read saw and the
  state of the last row; `store()` inserts only when they differ. A new pod reads the last row first, so its first read
  writes a row only when the furnace is not as the table left it.
- **The state comes from a status read of the Pro 4 alone** (`FurnaceService` calls `observe(...)`, never after a
  command): output off is `off`, output on with `burning` true / false is `burning` / `idle`, output on without `apower`
  is `unknown` (`FurnaceState.of`). **A read that failed is `unknown`**, so a hung Pro 4 is never counted as burning or
  as idle. The resolution is the read of the pass, one minute: a burner cycle shorter than that can be missed, and a
  switch-off shows as `off` with the read of the next pass.
- **The time of a row is the time of the read that first saw the state**, also when it is stored later.
- **The database never fails nor stalls the pass.** `store()` is the last step of `controlBoilerDevices`, after the
  devices and the power guard, with its own `onErrorResume`; it is bounded at 10 s (`FurnaceStateRecorder.LIMIT`) and
  swallows every error itself with a WARN. A state not stored is tried again with the next pass, after a new read of the
  last row (an insert cut by the bound may have been carried out). Only the latest state is kept: a change seen and
  changed back while the database is down is lost - accepted, the history is for charts. A store cancelled by the
  bound of the pass forgets the last row as well (`doOnCancel`). A WARN every pass while the database is down -
  accepted (Loki), no alert.
- **A database that is down at the start never stops the start** (`FlywayConfig`, a `FlywayMigrationStrategy`): a
  failed migration is an ERROR and the service starts without it - with `Recreate` the old pod is already gone, and
  the furnace must not wait for its history. Once V1 is applied the history only pauses until the database answers.
  Accepted with it: a broken later migration shows as that ERROR and as failing stores, not as a pod that does not
  start - read the start log after every release with a migration.
- **Nothing is written when a pod goes away** (deploy, crash): the last row seems to last through the downtime until
  the next pod's first read that differs. The reads of HAS-574 accept it (below).
- `FurnaceStateRepository` (`DatabaseClient`, a statement each - a pass holds one of the 2 connections for one round
  trip at a time); `FurnaceStateRepositoryTest` runs it on the table of the migration in a PostgreSQL in Docker.
- The text of a state is the contract of the table: renaming one needs a migration of the stored rows
  (`FurnaceStateTest`).

## The daily times of the furnace (HAS-574, epic HAS-570)

Two reads of `furnace_state` for the charts of the dashboard (HAS-575), `FurnaceHistoryController` ->
`FurnaceHistoryService` -> `FurnaceHistoryRepository`. The days are dates of the house (`yyyy-MM-dd`), `from` and `to`
both included; `FurnacePeriod` bounds them - one day at least, **92 days** for the days, **7 days** for the history -
and anything else is **400 `INVALID_PERIOD`** (`FurnaceError`, a `DomainExceptionProcessor`; the name is wire contract,
pinned by `FurnaceErrorTest`). A date that is not a date is a 400 of WebFlux.

- `GET /home/boiler/furnace/days?from=&to=` - per day `date`, `enabledMinutes` (idle and burning), `burningMinutes`,
  `unknownMinutes` and `burnerStarts` (`FurnaceDayReply`; whole minutes, rounded). A period across midnight is split
  between its days; a start belongs to the day it started on. **A day the history does not reach is left out** - before
  the first row, or after today - never answered as zeros; a day inside a long `off` is answered with zeros.
- `GET /home/boiler/furnace/history?from=&to=` - the periods `start`, `end`, `state` (`FurnacePeriodReply`), the
  earliest first, cut to the days asked for; the period still open ends at the time of the read.
- **Straight from the rows** (owner, 2026-12-09): every period of `burning` is a start of the burner. The toggling
  burning / idle every 2-3 min while the house heats is real cycling of the burner, not the power around the 8 W
  threshold - the power of output 0 is 1.5 W or 12 W (one read of 715 between 3 and 8 W), and `aenergy.by_minute` of the
  Pro 4 shows each cycle: about 2 min at 12.5 W, 3 min at 1.5 W, about 12 starts an hour. The burning minutes of the rows
  agree with that energy within a few per cent (73.5 against 74.4 min on 2026-12-09 05:00-08:10). Nothing is merged.
- **"Now" is a bind parameter from the clock of the service, never `LOCALTIMESTAMP`**: the session of the managed
  PostgreSQL runs in UTC while `changed_at` is the local time of the house (a query with `LOCALTIMESTAMP` gave the open
  period -40 min). A length is counted `AT TIME ZONE` the zone of the clock, so the hour the clocks skip or repeat is
  counted as it passed, never below zero.
- The statements read only the rows from the last one at or before the start to the first one at or after the end (by
  `id`, then the window functions `LEAD` / `LAG` over them); PostgreSQL only - `FurnaceHistoryRepositoryTest` runs them
  in a PostgreSQL in Docker (the totals of a day, the split at midnight, the open period, the days left out, the hour
  the clocks skip, the timeline cut to the day).
- **The downtime of a pod is not visible**: nothing is written while no pod runs, so the last row lasts through it -
  accepted with HAS-573; a deploy of about a minute moves at most a minute between the states.

## The Shelly monitor — telling the household the device is gone (HAS-109)

A Shelly that stops answering used to show only in the log, as three skipped steps a minute,
while the furnace kept the state it was left in. `ShellyAvailabilityMonitor` (since HAS-558 a subclass of
`DeviceAvailabilityMonitor`, which holds every rule below; the power guard has the second subclass) turns that into
notifications: an **alert** (`error`) once its calls have been failing for
`boiler.shelly-monitor.offline-after` (5 min), a **reminder** (`warn`) every
`reminder-interval` (1 h) while it lasts, one **info** when the device answers again. The
numbers are the owner's (2026-10-06): five minutes lets a restart or a firmware update pass
unnoticed. "Urgent" means the red alert on Discord — an SMS waits for the SMS library
(HAS-68) and will be a change in `notification-service`, not here.

- **`ShellyClient` is the only source of truth.** All six calls go through `watched(...)`,
  which tells a `ShellyCallListener` — the monitor — how the call ended and which kind it was
  (`ShellyCall.STATUS` or `COMMAND`). A failure is
  everything that leaves the device undriven: no connection, a timeout, a 4xx or 5xx, a 200
  that does not decode, a 200 without a body, and a 200 with JSON that is not the model
  (`{}` decodes into an object of nulls and used to read as "the relay is off" — each call
  now checks the one field it is made for: `output` of a status, `ison` of a command. The
  real device was seen sending both: `output` in the production log, `ison` in a read of
  `/relay/0`, the endpoint the commands use). A new call to the Shelly goes through
  `watched(...)` as well. The listener is an interface in the `client` package so that the
  client does not depend on the services that use it.
- **The device is judged by whole passes, not by single calls.** A pass in which any call
  failed is a **failed** pass. A pass without a failure **proves** the device works when it
  answered every kind of call that had been failing — or, failing that, when it answered and
  nothing has failed for `offline-after`: a command is sent only when a relay has to change,
  and without this second way out an outage of the commands would stay open for days and the
  next real one would arrive as a yellow reminder dated from the old start. Every other pass — one that did not
  call the device, or made only status reads while it is the commands that fail — says
  nothing. Judged call by call, two devices that are not driven would never be reported: one
  whose status reads answer while every command is refused (a firmware update changing one
  path), and one that gets a call through now and then — and after an alert, every stray
  answer would send a green "works again" followed by a new red alert five minutes later.
- **The outage is counted from the first failed call after the device was last proven to
  work.** An alert or a reminder goes out only at the end of a failed pass, and a reported
  outage ends with the first pass that proves the device. Time alone proves nothing: a
  failure that nothing followed for as long as `offline-after` is forgotten, so a second one
  hours later does not read as "failing since this morning".
- **An outage whose alert never got through is announced afterwards.** The device and the
  broker tend to go down together (power, network). If the alert was due and the device comes
  back before the broker, the info "works again, its calls failed from … to …" still goes out
  once the broker takes it.
- **The texts say "failing calls", not "offline"**, and that the furnace and the pumps "may
  not be controlled": a device answering 401 to its commands is not a power cut, and the
  alert should not send the owner looking for one.
- **`StatusCron` asks the monitor at the end of every pass**, after the devices were driven —
  also when the pass itself ended with an error, which `StatusCron` logs and swallows first.
  `report()` never signals an error and is cut off after 30 s (`PUBLISH_TIMEOUT`): a broker
  that is down or hangs must neither fail nor stall the control of the furnace. It is
  deferred, because the reactive `@Scheduled` method is invoked once and resubscribed;
  `ShellyAvailabilityMonitorTest` subscribes twice to the same `Mono` for that.
- **The state moves on only when the broker has taken the message** (correlated confirm and no
  return, `NotificationPublisher` of `cholewa-commons`). A failed publish is logged at ERROR and tried again with
  the next pass, as the same kind of message — so a broker outage delays an alert by a
  minute at a time, it does not turn it into a reminder an hour later. The other side of
  that, accepted: a broker so slow that it confirms after the 10 s limit has taken the
  message, and the next pass sends it again — duplicates for as long as the broker is that
  slow. And a broker that hangs holds the end of the pass for up to 30 s; with `fixedDelay`
  the next pass starts that much later. A pending alert or reminder is tried again at the end
  of the next failed pass — during an outage that is every pass; the pending news of a
  return at the end of every pass.
- **The publisher is the library's, the two rules above are the monitor's** (HAS-206). Since
  `cholewa-commons` 1.8.0 the service has no publisher of its own: `cholewa.notification.*` in
  `application.yaml` switches on `cholewaNotificationPublisher` (`enabled: true`, `exchange`,
  `env` — `prod`, `dev` in `local` — and `confirm-timeout: 10s`; before HAS-206 the keys were
  `notification.exchange` / `notification.env`). The library retries nothing and swallows
  nothing, so "never fail, never stall" stays in `report()` — its `onErrorResume` and the 30 s.
  What the move changed: a refused, an unroutable and an unconfirmed message arrive as
  `NotificationPublishException` (a `BoilerException` and Reactor's `TimeoutException`
  before) — the monitor matches on no type, only the class named in its ERROR line differs —
  and what the monitor chains after a publish runs on `boundedElastic`, not on the thread of
  the broker connection; its state is `synchronized` either way. The library refuses to start
  without the correlated confirms, the returns and the `mandatory` flag. It does **not**
  install a returns callback — a template takes one — so `RabbitConfig` still does, for the
  ERROR line of an unroutable message. `ShellyAvailabilityMonitorPublishingTest` runs the
  monitor against the real library publisher over a mocked `RabbitOperations`: the wire
  format of a notification of this service and every way a publish fails. Re-run it on every
  bump of `cholewa-commons`.
- **The state is in memory.** After a restart during an outage the new pod counts from its own
  first failed call and sends the alert again five minutes later; if the device returns
  before that, no info is sent, because this pod never reported it gone. A duplicate, never a
  silence — accepted instead of a database.
- **One connection, auto-configured.** Publishing is all this service does on the broker, so
  `spring.rabbitmq.*` points straight at the `/notification` virtual host and the
  auto-configured `RabbitTemplate` is used — unlike `heating-service`, which needs a second,
  hand-built connection. Do not declare a `ConnectionFactory` or `RabbitTemplate` bean:
  `RabbitAutoConfiguration` backs off, and `mandatory`, `observation-enabled`, the confirms and
  the returns set in `application.yaml` are silently lost. `BoilerServiceApplicationTest` pins
  them. Should the service ever consume from another virtual host, that takes the
  `heating-service` shape (`NotificationRabbitConfig` there).
- The broker password (`rabbitmq-password`, the key `notification-password` of the secret
  `rabbitmq`) has **no default in a document a pod runs with**: with one the pod would start,
  turn Ready and fail every publish. That alone did not stop a pod without the variable -
  Spring Boot's binder keeps a placeholder it cannot resolve as its text, so the password bound
  as the string `${rabbitmq-password}`. **`cholewa.required-properties` of `cholewa-commons` refuses the start**
  when the password is missing or empty (since HAS-306; the own `BrokerPasswordCheck` of HAS-217 is
  gone, as in heating-service): before the first bean, so before anything is scheduled, naming the
  property and the variable, never a value. It does not cover a wrong password, nor a missing secret
  key (Kubernetes stops that container itself); it covers a manifest that lost or renamed the `env`
  entry, and an empty value. The `local` document has a dummy default, the `test` document a value;
  `RequiredPropertiesTest` ties the list to the placeholder. The connection is opened by the first publish, so a wrong
  password shows only with the first alert — a green rollout proves nothing about it. The
  smoke test after a deploy is `GET /actuator/health` on the management port through a
  port-forward: the RabbitMQ health indicator opens the connection, so `UP` means the broker
  took the password and the connection shows on the broker under the pod's name. That proves
  the connection, not the route: **nothing in the service can force a publish** (an endpoint
  for it would be reachable through the gateway), so the exchange and the headers are proven
  by running the jar outside the cluster with the Shelly pointed at a dead address and a short
  `offline-after`, against the real broker with `cholewa.notification.env: dev`, and reading the message from
  `notification.dev.alert` — done before the first release (HAS-109, with the admin user of the
  broker). The probes do
  not do this — the `readiness` and `liveness` groups leave the broker out, on purpose: a
  broker that is down must not restart the service that drives the furnace.
- The connection is named after the pod (the org convention of HAS-106) by
  `cholewaPodConnectionNameStrategy` of `cholewa-commons` since HAS-206 — the rule is the one
  the bean in `RabbitConfig` had: `HOSTNAME` when it starts with `boiler-service-`, otherwise
  `boiler-service-local`. Do not declare a `ConnectionNameStrategy` here: the library's backs
  off. `BoilerServiceApplicationTest` pins that the connection factory carries it.
- `ShellyMonitorProperties` has a unit and both bounds: a bare number is minutes, `offline-after`
  2 min – 1 h, `reminder-interval` 5 min – 24 h.

## The power guard (HAS-558, epic HAS-556)

FURNACE GUARD (a Shelly Plus 1PM, `shellyplus1pm-441793a6d23c`, address reserved in UniFi) is wired in
series before the Pro 4: its relay feeds it, so a hung Pro 4 can be powered off for 15 s (`auto_on` of the
guard brings the power back by itself). Its settings and the first cuts by hand are in
`deployment-tools/scripts/shelly/devices.md`. No MQTT and no registry entry, on purpose: the service reaches
it by its address (`shelly.actor.plus.guard.host` / `port`; `localhost:1` in `test`, pinned by
`BoilerServiceApplicationTest`).

- **Only `PowerCutService` switches it** (HAS-560, below), through the two commands of `ShellyClient`
  (`cutPowerGuard`, `switchPowerGuardOn`). Never add another call that switches the guard - an "off" powers the
  furnace and both pumps off.
- **Read in every pass, last**: `PowerGuardService.readPowerGuard` is the fourth step of
  `controlBoilerDevices`, after the furnace, with its own `onErrorResume` - a slow or failing guard can
  neither delay nor cancel the three devices (`BoilerServiceTest`). Unlike the Pro 4 it is read every pass,
  not once a minute of cache: the read is what shows it is reachable.
- **`ShellyClient.getPowerGuardStatus`** goes through `watched(...)` like every call of the Pro 4 - the same
  `shellyWebClient`, timeouts and ERROR line of a failure - but tells **a listener of its own**: the client has
  two (`callListener` for the Pro 4, `guardListener` for the guard, by `@Qualifier`), so a failing guard never
  counts against the Pro 4 nor the other way round. Its answer is `SwitchStatus` of `shelly-client`, read for
  `output` (`{}` is a failure, not a guard that is off).
- **State**: `BoilerConfig.powerGuard`, written from an answer alone; `GET /home/boiler/status` shows
  `powerGuard` (`output`, `lastMessage`) and leaves it out until the guard answered once - an unread guard is
  not one that is off. A failed read keeps the last state with its time.
- **Its monitor** is `PowerGuardAvailabilityMonitor`: the rules and limits of the Pro 4 monitor (below), its
  own words - "The power guard of the boiler room has been failing calls since ... The Shelly of the furnace
  cannot be restarted automatically." The two monitors are one class, `DeviceAvailabilityMonitor`,
  parameterised by `MonitoredDevice` (the subject of a message, the label of the ERROR line, the
  consequence), each subclass logging under its own name. `StatusCron` closes both after the bound, together
  (`Mono.when`), so a hanging broker holds the end of a pass for 30 s, not 60.

## The cut of the power of the Pro 4 (HAS-559 the decision, HAS-560 the cut)

The Pro 4 (fw 2.2.0) sometimes hangs right after a switch-off of the furnace and the pump: no ping, no RPC, until its
power is cut. `PowerCutRule` decides when that is due, `PowerCutService` acts on it. `boiler.power-guard.enabled`
switches the guard: `true` in the manifest of the cluster (`BOILER_POWERGUARD_ENABLED`, since 1.7.0), `false` - the
default of `application.yaml`, so that no run outside the cluster switches it - a dry run that only logs and publishes
"would cut the power now" / "would switch it on now". **The owner enabled it without waiting for a real hang to judge
the dry run** (2026-12-01: hangs can be weeks apart; he watches it in daily use, a problem becomes a new task).

- **Silent, not failed.** `ShellyCallListener.recordFailure` carries a `CallFailure`: `SILENT` (a
  `WebClientRequestException`, an `IOException` - connect timeout, refused, reset, premature close - or a timeout of
  reactor-netty or Reactor, anywhere in the cause chain) or `ANSWERED` (an error status, a body that does not decode or
  is not the model, and **every kind not known** - a cut is never decided on a guess; an answer is looked for before
  silence, as a decoding error may carry the parser's `IOException`). The monitors treat both alike.
- **Who hears what.** The client tells the rule every call of the Pro 4 (`cutListener`, `@Qualifier("powerCutRule")`,
  beside the monitor), never a call of the guard; `PowerGuardService` tells it the relay of the guard from an answer
  alone. The rule has no dependency on the client, so HAS-560 can give the service that cuts the client without a
  cycle; `ShellyAvailabilityMonitor` asks it `cutsUsedUp()` for its reminder.
- **The rule, per pass** (`closePass()`): a pass that called the Pro 4 and got nothing back from any call is silent;
  one with any answer resets the count; one without a call of the Pro 4 says nothing (its status is cached for a
  minute). A cut is due after `silent-passes` (3, 3-10) silent passes in a row, with the guard answering in the same
  pass with `output: true`, the pod up for `warm-up` (5 min). Held, with the reason logged at INFO: the guard silent
  (both devices silent - a cut changes nothing), its relay off within a minute of a cut (otherwise it is a `RESTORE`,
  below), the warm-up, the limits. Attempts: the second
  `second-attempt-after` (10 min) after the first, the third `third-attempt-after` (30 min) after the second, at most 3
  per outage and 6 per 24 h; the count of silent passes starts anew after an attempt. **An outage ends with a pass that
  proves the Pro 4** - called, every call answered; an error status keeps it open. A due cut counts as an attempt at
  once, carried out or not: the dry run spends the limits as the cut will.
- **When the limits are used up**, the hourly reminder of the Pro 4 adds "The limit of automatic power cuts is used
  up." (`DeviceAvailabilityMonitor.reminderNote()`).
- **In the pass**: `StatusCron` runs `PowerCutService.decide()` after the reports of the monitors - an alert about the
  Pro 4 is never held up by it - outside the bound of the pass, so a cut pass still closes the pass of the rule. It is
  deferred (`Mono.fromCallable`), bounded at 45 s (`PowerCutService.LIMIT`: a command to the guard, 15 s at most, and
  the confirm of a publish, 10 s) and never signals an error. A notification that did not get through is not repeated.
- **The cut** (HAS-560): `GET /rpc/Switch.Set?id=0&on=false&toggle_after=15` (`ShellyClient.CUT_SECONDS`, the same as
  the `auto_on` delay of the guard) - one command the guard reverses itself, so the service never sends "on" for the
  heating to get its power back. **Never retried** (no retry in the client or the service; a test pins one request): a
  call that failed may have been carried out, so the rule hears of the cut (`recordCut`) as the command goes out,
  whatever the answer. The answer is `SwitchSetReply` (`was_on`; `{}` is a failure), heard by the monitor of the guard
  as a `COMMAND`. A warn "its power is cut for 15 s now (attempt n of 3)", or "sent, but not confirmed - it may have
  been carried out".
- **The return** (HAS-560): the first pass after a cut in which the Pro 4 answers anything (an error status too - it has
  power and runs) is a `RETURNED` judgement - an info "answers again after the power cut (attempt n): it said nothing
  from HH:mm to HH:mm (m min)", from the first silent call of the silence (3 silent passes are below the 5 min of its
  monitor, so its alert may never have been due). Told once; never without a cut.
- **The Pro 4 starts with every output off** (`initial_state: off`, a rule of the guard): nothing is written to
  `BoilerConfig` at a cut - state comes from an answer alone - and none is needed: after 3 silent passes every cached
  entry is older than a minute, so the next pass reads the three outputs and turns on what is needed (1-2 minutes
  without heat).
- **A guard read off** (`RESTORE`, HAS-560): read off in a pass with no cut of this service in the last minute
  (`PowerCutRule.RESTORE_AFTER`), the guard is switched on (`Switch.Set?id=0&on=true`, never retried) with a warn; it wins
  over every other verdict of the pass. Accepted with the task: the rule knows only its own cuts, so a cut by hand read
  by a pass within its 15 s is cut short, and a guard that stays off (an overpower trip) is switched on with a warn in
  every pass - the guard is no maintenance switch (its `auto_on` makes it none anyway).
- **State in memory**, like the rest: a restart resets the counters (accepted, owner); the warm-up keeps a pod that
  restarts from deciding at once.
- `PowerGuardProperties` (`boiler.power-guard.*`): a bare duration is minutes, `warm-up` 5 min - 1 h, the two waits
  10 min - 6 h, pinned by `PowerGuardPropertiesTest`.

## Errors

`BoilerExceptionProcessor` answers a `BoilerException` with 500 and logs it at ERROR in the
`cholewa-commons` format (`Handled [BoilerException]: …`). Its `details` is the exception
message, which is always one of the fixed texts in `ShellyClient` — the actual device failure
is logged there, with the stack trace, and never reaches a response. Keep it that way: do not
put the cause's message into a `BoilerException`.

Today no `BoilerException` reaches the HTTP layer at all: the only endpoint reads the cached
state, and the control pass swallows the exception in `skip(...)`. The processor matters from
the first endpoint that calls the Shelly on request.

## Tests

- Surefire activates the `test` profile for every
  class (`systemPropertyVariables` in the pom), and the `test` document of `application.yaml`
  switches the console back to plain text and logbook to the `http` style. Without it the
  `@SpringBootTest` context installs the logstash encoder for every test that follows in the
  same JVM.
- **A test context must never run the control pass** — on the home network it would switch the
  real relays ten seconds after the context started. Two guards, both tied to the `test`
  profile: `SchedulingConfig` (`@EnableScheduling`, `@Profile("!test")`) schedules nothing, and
  the `test` document points the Shelly at `localhost:1`. Surefire activates the profile only
  under Maven, so **every `@SpringBootTest` also carries `@ActiveProfiles("test")`** — started
  from an IDE without it, the class comes up with `home` and the real address.
  `BoilerServiceApplicationTest` pins that nothing is scheduled. Nothing in a test connects
  to the broker either: no listener exists, and a publisher connects with its first send.
- The client tests use `com.squareup.okhttp3:mockwebserver3` (`mockwebserver3.*`,
  `MockResponse.Builder`, `close()`). Do not go back to the legacy `mockwebserver` artifact —
  it puts JUnit 4 on the classpath, where a JUnit 4 test compiles and never runs.
- `BoilerServiceTest` pins the fail-safe pass: the furnace is still controlled when either
  pump fails. `BoilerServiceApplicationTest` is the only proof that the whole context starts
  with the libraries as they are — it is what a library bump has to pass. It also pins that
  the publisher and the connection name strategy in the context are the library's and that no
  second one exists, and sets `HOSTNAME` to a pod name so that the connection name reads the
  same on every machine.
- Surefire includes only `**/*Test.java` and `**/*IT.java`; a class named `...Tests` is
  silently skipped.
- **`mvn verify` needs a running Docker** since HAS-573: `FurnaceStateRepositoryTest` (and since HAS-574
  `FurnaceHistoryRepositoryTest`) takes a PostgreSQL from
  Testcontainers and migrates it with the Flyway of the service. A context test reaches no database: the `test` document
  switches Flyway off, and the pool opens nothing eagerly.
- A migration is rehearsed against a throwaway PostgreSQL in Docker that speaks SSL, never by a local run against
  production: the jar with every device, both neighbours and the broker at `localhost:1` - done for V1 (HAS-573): the
  first pass stored `unknown`, a second start stored nothing, the pool connected over TLS.

## Build & run

- Build: `mvn verify` (JDK 21). The enforcer runs `dependencyConvergence`, so a new
  dependency with a conflicting transitive version fails the build — pin the version in
  `dependencyManagement`, do not exclude annotations javac needs (the `apiguardian-api`
  exclusion once produced `unknown enum constant` warnings for every logbook class; since
  logbook 4.2.0 no pin is needed).
- Run locally: `mvn spring-boot:run -Dspring-boot.run.profiles=local` — application on 6007,
  Actuator on 8007, `heating-service` and `water-service` expected on `localhost:6002` and
  `localhost:6006`. **The Shelly address is the real device in every profile but `test`, so a
  local run switches the real relays** — ten seconds after the start. Since HAS-573 it needs `database-password` and
  the `database-*` variables of a database to talk to (never production from a workstation). It needs
  `rabbitmq-password` in the environment only to publish a notification (the `local` profile has a dummy). With the neighbours not running
  locally both read as "not active", and the pass turns the pumps and the furnace off, against
  the instance in the cluster, which turns them back on within a minute. Start it locally only
  with the Shelly address overridden or with that fight understood.
- In the cluster: 6200 / 8200, probes on `/actuator/health/{readiness,liveness}`, JSON logs,
  tracing without an exporter (see the org context).
- Release: `gh release create <X.Y.Z>` triggers `release.yml`, which pushes
  `magikabdul/boiler-service:<X.Y.Z>` to Docker Hub; the manifest lives in `deployment-tools`
  (`workshop/boiler-service.yaml`). Tags have no `v` prefix. Release flow: the `release` skill.
