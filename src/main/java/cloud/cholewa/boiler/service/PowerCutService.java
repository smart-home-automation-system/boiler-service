package cloud.cholewa.boiler.service;

import cloud.cholewa.commons.notification.NotificationPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;

/**
 * Acts on what {@link PowerCutRule} decided at the end of a control pass (HAS-559) - in a dry run: a due cut
 * is logged at WARN and published as a warn "would cut the power now (attempt n)", and the power guard is
 * never switched. The cut itself is HAS-560, behind {@code boiler.power-guard.enabled}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PowerCutService {

    //the publisher bounds the wait for the confirm, not a send that hangs before it: the end of the pass
    //waits this long at most
    static final Duration LIMIT = Duration.ofSeconds(30);

    private final PowerCutRule powerCutRule;
    private final NotificationPublisher notificationPublisher;

    /**
     * Closes the pass of the rule and acts on its judgement. Never signals an error and never takes longer than
     * {@link #LIMIT}. Deferred: the reactive {@code @Scheduled} method calling this is invoked once and
     * resubscribed for every run. A warn that did not get through is not repeated - the attempt is counted.
     */
    public Mono<Void> decide() {
        return Mono.fromCallable(powerCutRule::closePass)
            .doOnNext(this::logHeld)
            .filter(PowerCutJudgement::isDue)
            .doOnNext(judgement -> log.warn("{}", wouldCutText(judgement)))
            .flatMap(judgement -> notificationPublisher.publishReminder(wouldCutText(judgement)))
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

    private void logHeld(final PowerCutJudgement judgement) {
        if (judgement.isHeld()) {
            log.info(
                "The boiler room Shelly said nothing for {} passes, its power is not cut: {}",
                judgement.silentPasses(),
                judgement.reason()
            );
        }
    }

    private static String wouldCutText(final PowerCutJudgement judgement) {
        return "The Shelly in the boiler room has said nothing to any call for " + judgement.silentPasses()
            + " passes - would cut the power now (attempt " + judgement.attempt() + ")."
            + " A dry run: the power guard is not switched.";
    }
}
