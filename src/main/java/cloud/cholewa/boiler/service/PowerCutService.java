package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.client.ShellyClient;
import cloud.cholewa.boiler.config.PowerGuardProperties;
import cloud.cholewa.commons.notification.NotificationPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.function.Supplier;

/**
 * Acts on what {@link PowerCutRule} decided at the end of a control pass (HAS-559, HAS-560). With
 * {@code boiler.power-guard.enabled} a due cut is carried out - the power of the Pro 4 cut for
 * {@value ShellyClient#CUT_SECONDS} s by one command the guard reverses itself - and a guard found off with no
 * cut behind it is switched back on; each is logged at WARN and published as a warn with what the guard
 * answered. Without it, a dry run: "would cut the power now", "would switch the power guard on", nothing is
 * switched. The return of the Pro 4 after a cut is logged and published as an info.
 * <p>
 * The commands are never retried, here or in the client: a call that failed may have been carried out, and
 * the rule counts the attempt either way. After a cut the outputs of the Pro 4 start off ({@code initial_state:
 * off}); the next pass reads them - their cached state is older than a minute after the silent passes - and
 * turns on what is needed.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PowerCutService {

    //the end of the pass waits this long at most: a command to the guard (10 s to connect, 5 s for the answer)
    //and the confirm of the publish (10 s); the publisher bounds the wait for the confirm, not a send that hangs
    //before it
    static final Duration LIMIT = Duration.ofSeconds(45);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final PowerCutRule powerCutRule;
    private final ShellyClient shellyClient;
    private final PowerGuardProperties properties;
    private final NotificationPublisher notificationPublisher;
    private final Clock clock;

    /**
     * Closes the pass of the rule and acts on its judgement. Never signals an error and never takes longer than
     * {@link #LIMIT}. Deferred: the reactive {@code @Scheduled} method calling this is invoked once and
     * resubscribed for every run. A notification that did not get through is not repeated - the attempt is
     * counted, and the command was sent.
     */
    public Mono<Void> decide() {
        return Mono.fromCallable(powerCutRule::closePass)
            .doOnNext(this::logHeld)
            .flatMap(this::act)
            .timeout(LIMIT)
            .onErrorResume(throwable -> {
                log.error(
                    "Decision on the power of the boiler room Shelly not completed: {}: {}",
                    throwable.getClass().getSimpleName(),
                    throwable.getMessage()
                );
                return Mono.empty();
            });
    }

    private Mono<Void> act(final PowerCutJudgement judgement) {
        return switch (judgement.verdict()) {
            case DUE -> switched(() -> cut(judgement), () -> wouldCutText(judgement));
            case RESTORE -> switched(this::restore, PowerCutService::wouldRestoreText);
            case RETURNED -> returned(judgement);
            case NONE, HELD -> Mono.empty();
        };
    }

    //the command when the cut is enabled - built only then: a dry run never touches the client - the words of
    //the dry run otherwise; a warn either way
    private Mono<Void> switched(final Supplier<Mono<String>> command, final Supplier<String> dryRun) {
        //the flag of the configuration, not a value of the chain, picks the source: a command that completed
        //empty must never read as the dry run
        return Mono.defer(() -> properties.enabled() ? command.get() : Mono.fromSupplier(dryRun))
            .doOnNext(text -> log.warn("{}", text))
            .flatMap(notificationPublisher::publishReminder);
    }

    //told to the rule as the command goes out: the Pro 4 is awaited back whatever the guard answers
    private Mono<String> cut(final PowerCutJudgement judgement) {
        return shellyClient.cutPowerGuard()
            .doOnSubscribe(subscription -> powerCutRule.recordCut(judgement.attempt()))
            .map(reply -> cutText(judgement))
            .onErrorResume(throwable -> Mono.just(cutNotConfirmedText(judgement)));
    }

    private Mono<String> restore() {
        return shellyClient.switchPowerGuardOn()
            .map(reply -> restoredText())
            .onErrorResume(throwable -> Mono.just(restoreNotConfirmedText()));
    }

    private Mono<Void> returned(final PowerCutJudgement judgement) {
        return Mono.fromSupplier(() -> returnedText(judgement))
            .doOnNext(text -> log.info("{}", text))
            .flatMap(notificationPublisher::publishInfo);
    }

    private void logHeld(final PowerCutJudgement judgement) {
        if (judgement.isHeld()) {
            log.info(
                "The boiler room Shelly said nothing for {} passes, its power is not cut: {}",
                judgement.silentPasses(),
                judgement.reason()
            );
        }
    }

    private static String silence(final PowerCutJudgement judgement) {
        return "The Shelly in the boiler room has said nothing to any call for " + judgement.silentPasses() + " passes";
    }

    private static String cutText(final PowerCutJudgement judgement) {
        return silence(judgement) + " - its power is cut for " + ShellyClient.CUT_SECONDS + " s now (attempt "
            + judgement.attempt() + " of " + PowerCutRule.ATTEMPTS_PER_OUTAGE + ")."
            + " It starts with every output off; the next pass turns on what is needed.";
    }

    private static String cutNotConfirmedText(final PowerCutJudgement judgement) {
        return silence(judgement) + " - the power cut was sent, but the power guard did not confirm it (attempt "
            + judgement.attempt() + " of " + PowerCutRule.ATTEMPTS_PER_OUTAGE + "). It may have been carried out.";
    }

    private static String wouldCutText(final PowerCutJudgement judgement) {
        return silence(judgement) + " - would cut the power now (attempt " + judgement.attempt() + ")."
            + " A dry run: the power guard is not switched.";
    }

    private static String restoredText() {
        return "The power guard of the boiler room was off with no power cut of this service behind it,"
            + " so the Shelly of the furnace had no power - switched it on.";
    }

    private static String restoreNotConfirmedText() {
        return "The power guard of the boiler room was off with no power cut of this service behind it,"
            + " so the Shelly of the furnace had no power - switching it on was not confirmed.";
    }

    private static String wouldRestoreText() {
        return "The power guard of the boiler room is off with no power cut of this service behind it"
            + " - would switch it on now. A dry run: the power guard is not switched.";
    }

    private String returnedText(final PowerCutJudgement judgement) {
        final Duration silent = Duration.between(judgement.silentSince(), judgement.answeredAt());
        return "The Shelly in the boiler room answers again after the power cut (attempt " + judgement.attempt()
            + "): it said nothing to any call from " + time(judgement.silentSince()) + " to "
            + time(judgement.answeredAt()) + " (" + Math.max(1, silent.toMinutes()) + " min).";
    }

    private String time(final Instant instant) {
        return TIME.format(instant.atZone(clock.getZone()));
    }
}
