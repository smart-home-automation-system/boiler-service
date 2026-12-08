package cloud.cholewa.boiler.cron;

import cloud.cholewa.boiler.client.HeatingClient;
import cloud.cholewa.boiler.client.WaterClient;
import cloud.cholewa.boiler.service.BoilerService;
import cloud.cholewa.boiler.service.PowerCutService;
import cloud.cholewa.boiler.service.PowerGuardAvailabilityMonitor;
import cloud.cholewa.boiler.service.ShellyAvailabilityMonitor;
import cloud.cholewa.commons.scheduling.ScheduledPass;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;

@Slf4j
@Component
@RequiredArgsConstructor
public class StatusCron {

    //Bounded (HAS-306): a pass that never ends - a call hung on a dead connection - held the one thread of
    //the scheduler for good in blinds-service on 2026-10-22, and here it would leave the furnace as it is.
    //The bound is above the fixed delay on purpose: a pass may legitimately take about two minutes (the
    //water and heating flags at 15 s, six calls of the Shelly at 15 s each - connect and response - and
    //one read of the power guard at 15 s since HAS-558, and the store of the state of the furnace, bounded at 10 s,
    //since HAS-573: about two minutes, the reports run after the bound),
    //and a pass cut in the middle of driving the furnace and the pumps is worse than a late one. fixedDelay
    //never lets two passes overlap, so the bound only ends one that will never end on its own; the next pass
    //reads the relays again
    static final Duration LIMIT = Duration.ofMinutes(3);

    private final HeatingClient heatingClient;
    private final WaterClient waterClient;
    private final BoilerService boilerService;
    private final ShellyAvailabilityMonitor shellyAvailabilityMonitor;
    private final PowerGuardAvailabilityMonitor powerGuardAvailabilityMonitor;
    private final PowerCutService powerCutService;

    //The reports close the pass of the monitors even when the bound cut the pass: inside the bound they would
    //be cancelled with it, and the calls of the cut pass would be counted into the next one. Each is bounded
    //on its own (30 s) and signals no error; the two run together, so the end of the pass waits 30 s at most.
    //Then the decision on the power of the Pro 4 (HAS-559) and its cut (HAS-560), bounded at 45 s and signalling
    //no error as well: after the reports, so an alert about the Pro 4 is never held up by it
    @Scheduled(fixedDelayString = "PT1m", initialDelayString = "PT10s")
    public Mono<Void> updateStatus() {
        return ScheduledPass.bounded("boiler control pass", LIMIT, this::controlPass)
            //after the devices, never before: by now the monitors have heard how every call of this
            //pass ended. They read the time and their state at subscription and signal no error
            .then(Mono.when(shellyAvailabilityMonitor.report(), powerGuardAvailabilityMonitor.report()))
            //deferred in the service: the rule closes the pass at subscription
            .then(powerCutService.decide());
    }

    private Mono<Void> controlPass() {
        return waterClient.querySystemActive()
            .zipWith(heatingClient.querySystemActive())
            .doOnNext(tuple ->
                log.info("Received status: water={}, heating={}", tuple.getT1().getActive(), tuple.getT2().getActive()))
            .flatMap(tuple ->
                boilerService.controlBoilerDevices(tuple.getT1(), tuple.getT2()))
            //every step of the pass handles its own failures; should one escape all the same, it
            //must not take the report below with it - a device that is gone would go unannounced
            //for as long as the error repeats
            .onErrorResume(throwable -> {
                log.error("Control pass failed", throwable);
                return Mono.empty();
            })
            .then();
    }
}
