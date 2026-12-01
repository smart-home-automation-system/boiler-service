package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.client.CallFailure;
import cloud.cholewa.boiler.client.ShellyCall;
import cloud.cholewa.boiler.client.ShellyCallListener;
import cloud.cholewa.boiler.config.PowerGuardProperties;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/**
 * Decides when the power of a hung Pro 4 is cut through its power guard (HAS-559, epic HAS-556), and tells when
 * it answers again after a cut and when the guard is found off with no cut behind it (HAS-560). It hears every
 * call of the Pro 4 from the client, the relay of the guard from {@link PowerGuardService} and every cut carried
 * out from {@link PowerCutService}, and judges each control pass as a whole when {@link #closePass()} closes it.
 * <p>
 * A cut is due when the Pro 4 was called in {@code silentPasses} passes in a row and said nothing at all to
 * any call of them (a {@link CallFailure#SILENT} failure: no connection, no answer in time - the way it
 * hangs), the guard answered in the same pass with its relay on, and the pod has run for {@code warmUp}.
 * An answered failure is a Pro 4 that is alive, never a reason for a cut. Attempts of one outage: the second
 * {@code secondAttemptAfter} after the first, the third {@code thirdAttemptAfter} after the second, at most
 * {@value #ATTEMPTS_PER_OUTAGE} per outage and {@value #ATTEMPTS_PER_DAY} per 24 h. An outage ends with a
 * pass that proves the Pro 4 - called, and every call answered. A pass that did not call it says nothing.
 * <p>
 * After a cut, the first pass the Pro 4 answers in - anything, an error status too: it has power and runs - is
 * its return, told with the time it said nothing for. A guard read off with no cut of this service in the last
 * {@code RESTORE_AFTER} has the Pro 4 without power for no reason this service knows of: it is switched back on.
 * <p>
 * The state lives in memory, like the rest of this service: a restart of the pod resets the counters
 * (accepted, owner) - the warm-up keeps a pod that restarts again and again from cutting at once.
 */
@Service
public class PowerCutRule implements ShellyCallListener {

    static final int ATTEMPTS_PER_OUTAGE = 3;
    static final int ATTEMPTS_PER_DAY = 6;
    //a guard read off within this time after a cut is the cut itself: the guard turns itself back on after 15 s
    static final Duration RESTORE_AFTER = Duration.ofMinutes(1);
    private static final Duration DAY = Duration.ofHours(24);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final PowerGuardProperties properties;
    private final Clock clock;
    private final Instant startedAt;

    //what the pass in progress has shown so far; a guard that did not answer leaves its relay null
    private int callsInPass;
    private int silentInPass;
    private int failedInPass;
    private Boolean guardOutputInPass;
    private Instant firstSilentInPass;

    private int silentPasses;
    //the first call of the silence going on; null while the Pro 4 answers
    private Instant silentSince;
    //the attempts of the outage going on and the time of its latest; 0 and null outside one
    private int outageAttempts;
    private Instant lastAttemptAt;
    //every attempt of the last 24 h, the oldest first
    private final Deque<Instant> attempts = new ArrayDeque<>();
    //the latest cut carried out, and its attempt while its return has not been told; 0 once it was
    private Instant lastCutAt;
    private int cutAwaitingReturn;

    public PowerCutRule(final PowerGuardProperties properties, final Clock clock) {
        this.properties = properties;
        this.clock = clock;
        this.startedAt = clock.instant();
    }

    @Override
    public synchronized void recordAnswer(final ShellyCall call) {
        callsInPass++;
    }

    @Override
    public synchronized void recordFailure(final ShellyCall call, final CallFailure failure) {
        callsInPass++;
        failedInPass++;
        if (failure == CallFailure.SILENT) {
            silentInPass++;
            if (firstSilentInPass == null) {
                firstSilentInPass = clock.instant();
            }
        }
    }

    /** The guard answered in this pass; {@code output} is its relay - on while it feeds the Pro 4. */
    public synchronized void recordGuardOutput(final boolean output) {
        guardOutputInPass = output;
    }

    /**
     * A cut of attempt {@code attempt} was sent to the guard (HAS-560) - whatever the guard answered: a call
     * that failed may have been carried out. The Pro 4 is now awaited back, and a guard read off within
     * {@link #RESTORE_AFTER} is this cut.
     */
    public synchronized void recordCut(final int attempt) {
        lastCutAt = clock.instant();
        cutAwaitingReturn = attempt;
    }

    /**
     * Closes the control pass and judges it. A due cut is counted as an attempt at once, whether it is carried
     * out or not: a dry run spends the limits as the cut does. A guard found off wins over every other verdict -
     * the Pro 4 has no power, and nothing else can be judged.
     */
    public synchronized PowerCutJudgement closePass() {
        final Instant now = clock.instant();
        final boolean called = callsInPass > 0;
        final boolean silent = called && silentInPass == callsInPass;
        final boolean proven = called && failedInPass == 0;
        final Boolean guardOutput = guardOutputInPass;
        final Instant firstSilent = firstSilentInPass;
        callsInPass = 0;
        silentInPass = 0;
        failedInPass = 0;
        guardOutputInPass = null;
        firstSilentInPass = null;
        forgetAttemptsBefore(now.minus(DAY));

        if (proven) {
            outageAttempts = 0;
            lastAttemptAt = null;
        }
        final PowerCutJudgement judgement = judge(called, silent, guardOutput, firstSilent, now);
        return Boolean.FALSE.equals(guardOutput) && noCutWithin(now)
            ? PowerCutJudgement.restore(judgement.silentPasses())
            : judgement;
    }

    /** No further cut is allowed in the outage going on, or in the last 24 h - the reminder of the Pro 4 says so. */
    public synchronized boolean cutsUsedUp() {
        forgetAttemptsBefore(clock.instant().minus(DAY));
        return outageAttempts >= ATTEMPTS_PER_OUTAGE || attempts.size() >= ATTEMPTS_PER_DAY;
    }

    private PowerCutJudgement judge(
        final boolean called,
        final boolean silent,
        final Boolean guardOutput,
        final Instant firstSilent,
        final Instant now
    ) {
        if (!called) {
            return PowerCutJudgement.none();
        }
        if (!silent) {
            return answered(now);
        }
        if (silentSince == null) {
            silentSince = firstSilent;
        }
        silentPasses++;
        if (silentPasses < properties.silentPasses()) {
            return PowerCutJudgement.none();
        }
        return heldBecause(guardOutput, now)
            .map(reason -> PowerCutJudgement.held(silentPasses, reason))
            .orElseGet(() -> attempt(now));
    }

    //the silence is over: the return of the Pro 4 when a cut is behind it, nothing otherwise
    private PowerCutJudgement answered(final Instant now) {
        final int cut = cutAwaitingReturn;
        //a cut follows silent passes, so the silence has its start; the time of the cut is only a fallback
        final Instant since = silentSince == null ? lastCutAt : silentSince;
        silentPasses = 0;
        silentSince = null;
        cutAwaitingReturn = 0;
        return cut == 0 ? PowerCutJudgement.none() : PowerCutJudgement.returned(cut, since, now);
    }

    private boolean noCutWithin(final Instant now) {
        return lastCutAt == null || lastCutAt.isBefore(now.minus(RESTORE_AFTER));
    }

    private Optional<String> heldBecause(final Boolean guardOutput, final Instant now) {
        if (guardOutput == null) {
            return Optional.of("the power guard did not answer in this pass");
        }
        if (Boolean.FALSE.equals(guardOutput)) {
            return Optional.of("the relay of the power guard is off");
        }
        if (Duration.between(startedAt, now).compareTo(properties.warmUp()) < 0) {
            return Optional.of("the service runs for less than " + properties.warmUp().toMinutes() + " min");
        }
        if (outageAttempts >= ATTEMPTS_PER_OUTAGE) {
            return Optional.of("the limit of " + ATTEMPTS_PER_OUTAGE + " attempts in this outage is used up");
        }
        if (attempts.size() >= ATTEMPTS_PER_DAY) {
            return Optional.of("the limit of " + ATTEMPTS_PER_DAY + " attempts in 24 h is used up");
        }
        final Instant nextAttemptAt = nextAttemptAt();
        if (now.isBefore(nextAttemptAt)) {
            return Optional.of("the next attempt is allowed at " + TIME.format(nextAttemptAt.atZone(clock.getZone())));
        }
        return Optional.empty();
    }

    private Instant nextAttemptAt() {
        if (lastAttemptAt == null) {
            return Instant.MIN;
        }
        final Duration wait = outageAttempts == 1 ? properties.secondAttemptAfter() : properties.thirdAttemptAfter();
        return lastAttemptAt.plus(wait);
    }

    private PowerCutJudgement attempt(final Instant now) {
        final int silentBefore = silentPasses;
        outageAttempts++;
        lastAttemptAt = now;
        attempts.addLast(now);
        //the Pro 4 is judged anew after a cut: it needs the time to start, and the wait before the next attempt
        //is the longer of the two. The silence itself goes on - its start is told with the return
        silentPasses = 0;
        return PowerCutJudgement.due(silentBefore, outageAttempts);
    }

    private void forgetAttemptsBefore(final Instant limit) {
        while (!attempts.isEmpty() && !attempts.peekFirst().isAfter(limit)) {
            attempts.removeFirst();
        }
    }
}
