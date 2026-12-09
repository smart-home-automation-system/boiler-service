# boiler-service

---

[![CI](https://github.com/smart-home-automation-system/boiler-service/actions/workflows/CI.yml/badge.svg)](https://github.com/smart-home-automation-system/boiler-service/actions/workflows/CI.yml)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_boiler-service&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_boiler-service)
[![Vulnerabilities](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_boiler-service&metric=vulnerabilities)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_boiler-service)

![GitHub Release Date - Published_At](https://img.shields.io/github/release-date/smart-home-automation-system/boiler-service?style=plastic)
![GitHub Release](https://img.shields.io/github/v/release/smart-home-automation-system/boiler-service?style=plastic)

---

![GitHub top language](https://img.shields.io/github/languages/top/smart-home-automation-system/boiler-service?style=plastic)
![Java](https://img.shields.io/badge/java-21-yellow?style=plastic)
![SpringBoot](https://img.shields.io/badge/SpringBoot-4.2.0-blue?style=plastic)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_boiler-service&metric=coverage)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_boiler-service)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=smart-home-automation-system_boiler-service&metric=ncloc)](https://sonarcloud.io/summary/new_code?id=smart-home-automation-system_boiler-service)

![GitHub issues](https://img.shields.io/github/issues/smart-home-automation-system/boiler-service?style=plastic)
![GitHub contributors](https://img.shields.io/github/contributors/smart-home-automation-system/boiler-service?style=plastic)
![GitHub pull requests](https://img.shields.io/github/issues-pr-raw/smart-home-automation-system/boiler-service?style=plastic)

![GitHub last commit](https://img.shields.io/github/last-commit/smart-home-automation-system/boiler-service?style=plastic)
![GitHub commit activity](https://img.shields.io/github/commit-activity/m/smart-home-automation-system/boiler-service?style=plastic)

---

# Description

Handles the devices in the boiler room: the furnace and the two circulation pumps (hot
water and heating). The service does not decide *whether* the house needs heat — it asks
`water-service` for the hot water status and `heating-service` for the rooms status, and
translates both answers into relay states on a Shelly Pro 4 device over HTTP.

The decision loop runs on a scheduler with a one-minute delay between passes (`StatusCron`,
10 s initial delay). It is a reactive `@Scheduled` method using `fixedDelay`, so a slow pass
postpones the next one instead of overlapping with it and racing on the shared device state.
Every pass queries both services, then drives the devices in a fixed order — hot water
pump, heating pump, furnace:

- the furnace runs when at least one pump is working and is switched off once both are off;
- the hot water pump has priority over the heating pump: while hot water is being heated the
  heating pump stays off, and enabling it is refused until hot water is done;
- the heating pump follows `heating-service` whenever the hot water pump is idle, but
  disabling it is always allowed.

Device state is kept in memory (`BoilerConfig`) and re-read from the Shelly device only when
the cached entry is older than a minute, so a stuck loop does not turn into a burst of device
calls. Every HTTP client has a 5 s response timeout, and if `heating-service` or
`water-service` cannot be reached, the client falls back to `active=false` — an unreachable
neighbour makes the boiler idle rather than blocked.

The output of the furnace is its **enable input**, not its supply: on asks the furnace to work, and the furnace
decides itself whether to fire. The power the output draws tells the two apart (HAS-571) — about 1.5 W enabled and
idle, about 12 W with the burner on. Every status read of the furnace (once a minute, as above) takes its `apower`:
the furnace is **burning** when the output is on and its power is at or above `boiler.furnace.burning-from` (8 W).
Like the rest of the state it comes from an answer of the device alone — after a command that switched the output off
it is not burning, after one that switched it on it is not known until the next read; a failed read keeps the last
value with its time. Nothing is driven by it.

The **states of the furnace are stored** (HAS-573) in a database of the service's own, `home-automation-boiler`, for
the charts of the dashboard: the table `furnace_state` gets a row — `off`, `idle` (enabled, the burner off), `burning`
or `unknown` with the time of the read — **only when the state changed**. A status read that failed is `unknown`, so a
hung Pro 4 is never counted as burning or as idle. Storing is the last step of every pass, bounded at 10 s, and a
failing database never fails nor delays the control of the devices: a state not stored is tried again with the next
pass. The resolution is the one-minute read of the pass; the history starts with the deploy, nothing is backfilled.

The **daily times** (HAS-574) are read from those rows as they are: the totals of each day — enabled (idle and
burning), burning, unknown, and the starts of the burner, every period of burning one — and the periods of a range for
a timeline. A period across midnight is split between its days, the open one ends at the time of the read, and a day
the history does not reach is left out rather than answered as zeros.

| Property | Value | Description |
|---|---|---|
| `boiler.furnace.burning-from` | `8` (3–11) | the power in watts at and above which the enabled output of the furnace means the burner is on |

The Shelly itself is watched too. When its calls have been failing for five minutes — no
connection, a timeout, an error status or an answer that is not one, in every control pass —
(`boiler.shelly-monitor.offline-after`) the service publishes an alert, repeats it every hour
(`reminder-interval`) for as long as that lasts, and publishes one info when the device is
proven to work again — see [Messaging](#messaging).

The Pro 4 is powered through a **power guard** — a Shelly Plus 1PM in series before it, whose relay can
cut the power of a hung Pro 4 for 15 s. Every control pass ends with a read of the guard, after the three
devices, so a slow or failing guard never delays them (HAS-558). The guard is watched the same way as the
Pro 4, with messages of its own.

At the end of every pass the service **decides whether the power of the Pro 4 is to be cut** (HAS-559,
`boiler.power-guard.*`) and, with `enabled: true` (the manifest of the cluster, HAS-560), **cuts it**: one
`Switch.Set?id=0&on=false&toggle_after=15` to the guard, which turns itself back on after 15 s — never retried, a
call that failed may have been carried out. The Pro 4 starts with every output off and the next pass turns on what
is needed (1–2 minutes without heat); when it answers again, an info says for how long it said nothing. A guard
read off with no cut of this service in the last minute is switched back on (`Switch.Set?id=0&on=true`) with a
warn - so the guard is no maintenance switch, and a cut by hand may be cut short by a pass that reads it. With
`enabled: false` (the default outside the cluster) it is a dry run that only reports what it would do. A cut is
due when the Pro 4 said nothing at all — no connection,
no answer in time — to every call of `silent-passes` (3) passes in a row, the guard answered in the same pass
with its relay on, and the service has run for `warm-up` (5 min). A Pro 4 that answers with an error is alive and
never a reason. Attempts of one outage: the second `second-attempt-after` (10 min) after the first, the third
`third-attempt-after` (30 min) after the second; at most 3 per outage and 6 per 24 h, and the hourly reminder about
the Pro 4 says when they are used up. An outage ends with a pass in which the Pro 4 answered every call. The
counters live in memory: a restart resets them.

| Property | Value | Description |
|---|---|---|
| `boiler.power-guard.enabled` | `false` | whether the guard is switched (the cut, and a guard found off switched on); `false` is a dry run. The cluster sets `true` (`BOILER_POWERGUARD_ENABLED`) |
| `boiler.power-guard.silent-passes` | `3` (3–10) | passes in a row in which the Pro 4 said nothing to any call |
| `boiler.power-guard.warm-up` | `5m` (5 min – 1 h) | how long the service runs before it decides anything; a bare number is minutes |
| `boiler.power-guard.second-attempt-after` | `10m` (10 min – 6 h) | the wait after the first attempt of an outage |
| `boiler.power-guard.third-attempt-after` | `30m` (10 min – 6 h) | the wait after the second |

## Run locally

```bash
mvn verify
mvn spring-boot:run -Dspring-boot.run.profiles=local
```

| | Application | Actuator |
|---|---|---|
| `local` profile | 6007 | 8007 |
| in the cluster (`home` profile) | 6200 | 8200 |

> **A local run drives the real device.** The `local` profile moves the ports and the two
> sibling services, not the Shelly: ten seconds after the start the control pass switches the
> relays in the boiler room. With the siblings not running locally both read as "not active",
> so the pass turns the pumps and the furnace off — against the instance in the cluster, which
> turns them back on within a minute. Override `shelly.actor.pro.boiler.host` unless that is
> what you want.

`mvn verify` needs a running Docker: the repository test takes a PostgreSQL from Testcontainers.

**The database** (HAS-573): PostgreSQL over R2DBC with a pool of 2 connections (`database.pool.max-size`, the pool of
`cholewa-commons`), the schema by Flyway (`src/main/resources/db/migration`, over JDBC). It is configured by the
variables below; the password has no default in any profile — **without it the service does not start**
(`cholewa.required-properties`).

| Variable | Property | Description |
|---|---|---|
| `database-host`, `database-port` | `database.host`, `database.port` | the server (default `localhost:5432`) |
| `database-name` | `database.name` | `home-automation-boiler` in the cluster |
| `database-user`, `database-password` | `database.username`, `database.password` | the user of the services; the password is required |
| `flyway-url` | `spring.flyway.url` | the JDBC URL of the migrations; built from `database.*` when not set |

Other outbound traffic is HTTP to the Shelly Pro 4 in the boiler room, to its power guard and to the two
sibling services, plus RabbitMQ for the notifications. The addresses come from the
`shelly.actor.*` (`pro.boiler`, `plus.guard`), `internal.service.*` and `spring.rabbitmq.*` properties; the `local` profile
points `heating-service`, `water-service` and the broker at `localhost` (6002, 6006, 5672).
The broker password (`rabbitmq-password`) has no default in the cluster: **without it, or with
an empty one, the service does not start** and says so (`cholewa.required-properties`). The `local`
profile falls back to a dummy, so a run on a workstation needs the real password only to
publish a notification — the connection is opened by the first one.

The control pass runs every minute on the pool of the scheduler and is bounded: a pass that has not
ended after 3 minutes - a call hung on a dead connection - is cut off with a WARN, and the next one runs
(HAS-306).

The control state lives in the memory of one instance (only the history of the furnace is in the database), so the Deployment in `deployment-tools` runs **one replica with
the `Recreate` strategy** (since HAS-559): a rolling update had the old and the new pod drive the same relays for
a few seconds. Never scale it.

## API

All paths are served under the `/home/boiler` base path (`spring.webflux.base-path`). From
outside the cluster the service is reached through `api-gateway-service`, which routes
`/home/boiler/**` to it.

| Method | Path | Description |
|---|---|---|
| `GET` | `/home/boiler/status` | Current state of the furnace and of both pumps (`hot_water`, `heating`) — each with its working flag and the timestamped message describing the last change; a device the loop has not touched yet comes back as `{"working": false}`, without the message; the furnace also carries `burning` (HAS-571) — `true` when its output draws at least `burning-from`, `false` when it draws less or is off — left out while not known (before the first read, and after a switch-on until the next read), never for the pumps; `powerGuard` (`output` — the relay that feeds the Pro 4 — and the time of the last read in `lastMessage`) once the guard was read, left out before that |
| `GET` | `/home/boiler/furnace/days?from=&to=` | The totals of every day from `from` to `to` (dates, both included, at most 92 days; HAS-574): `[{"date", "enabledMinutes", "burningMinutes", "unknownMinutes", "burnerStarts"}]` — whole minutes; `enabledMinutes` is idle and burning together, `burnerStarts` the periods of burning that started that day; a period across midnight is split between its days, today counts up to the time of the read; a day before the first stored state or after today is left out |
| `GET` | `/home/boiler/furnace/history?from=&to=` | The periods of the furnace from `from` to `to` (dates, both included, at most 7 days; HAS-574): `[{"start", "end", "state"}]`, the earliest first, `state` one of `off`, `idle`, `burning`, `unknown`; cut to the days asked for, the period still open ending at the time of the read |

A period outside the bounds of a read (`from` after `to`, or too many days) is a `400` with the code `INVALID_PERIOD`.

Actuator endpoints, including the `readiness` and `liveness` health groups used by the
Kubernetes probes, live on the management port, not on the application one.

# Messaging

Publishes to RabbitMQ, virtual host `/notification`, headers exchange `notification` — the
exchange, its queues and bindings are pre-declared by the RabbitMQ infrastructure, and
`notification-service` posts what arrives there on Discord. The service consumes nothing.

| When | Headers | Payload |
|---|---|---|
| calls to the Shelly have been failing for `offline-after` (5 min), in every pass | `category=alert`, `level=error` | plain text: since when its calls fail, and that the furnace and the pumps are not being controlled |
| they still fail, every `reminder-interval` (1 h) | `category=alert`, `level=warn` | plain text, the same with the time that has passed |
| a reported device gets through a pass in which what had failed works again — or it answers and nothing has failed for `offline-after` | `category=info`, `level=info` | plain text: from when to when its calls failed |
| the reads of the power guard have been failing for `offline-after` (5 min), in every pass; a reminder every `reminder-interval`; an info when it answers again | the same as for the Pro 4 | plain text naming the power guard: the Shelly of the furnace cannot be restarted automatically |
| the power of the Pro 4 is cut (HAS-560) | `category=alert`, `level=warn` | plain text: for how many passes the Pro 4 said nothing, "its power is cut for 15 s now (attempt n of 3)" - or that the cut was sent but not confirmed and may have been carried out |
| the Pro 4 answers again after a cut | `category=info`, `level=info` | plain text: the attempt, and from when to when it said nothing to any call |
| the guard was read off with no cut of this service in the last minute, and switched on | `category=alert`, `level=warn` | plain text: the Shelly of the furnace had no power, switched on - or that switching it on was not confirmed |
| with `enabled: false`, a cut or a switch-on is due | `category=alert`, `level=warn` | plain text: "would cut the power now (attempt n)" / "would switch it on now", and that the guard is not switched |

Every message also carries `env` (`prod`, `dev` in the `local` profile), the other header the
exchange routes by. A notification counts as sent only when the broker confirmed it **and**
did not return it as unroutable; otherwise it is logged at ERROR and tried again with the next
pass, a minute later. The state of the monitor lives in memory: after a restart in the middle
of an outage the alert is sent a second time.

The publisher is the one of `cholewa-commons` (`NotificationPublisher`, since 1.8.0), switched
on over the service's only connection — the same library names that connection after the pod
(the name of the pod as it is, for example `boiler-service-5968757896-bghz5`;
`boiler-service-local` outside the cluster):

| Property | Value | Description |
|---|---|---|
| `cholewa.notification.enabled` | `true` | switches the publisher on; it refuses to start without the correlated confirms, the returns and the `mandatory` flag of `spring.rabbitmq.*` |
| `cholewa.notification.exchange` | `notification` | the headers exchange |
| `cholewa.notification.env` | `prod`, `dev` in the `local` profile | the value of the `env` header |
| `cholewa.notification.confirm-timeout` | `10s` | how long the confirmation of the broker is waited for; a later one counts as not sent, and the next pass publishes the message again |
