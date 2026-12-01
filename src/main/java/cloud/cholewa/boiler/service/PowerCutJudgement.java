package cloud.cholewa.boiler.service;

import java.time.Instant;

/**
 * What {@link PowerCutRule} made of one control pass (HAS-559, HAS-560).
 *
 * @param verdict      what is to be done about the power of the Pro 4 now
 * @param silentPasses how many passes in a row the Pro 4 has said nothing to every call; 0 with {@code NONE}
 *                     and {@code RETURNED}
 * @param attempt      the number of the attempt within the outage, with {@code DUE}; the number of the latest
 *                     cut, with {@code RETURNED}
 * @param reason       why a cut is held back, with {@code HELD} only
 * @param silentSince  the first call the Pro 4 said nothing to, with {@code RETURNED} only
 * @param answeredAt   the end of the pass in which it answered again, with {@code RETURNED} only
 */
public record PowerCutJudgement(
    Verdict verdict,
    int silentPasses,
    int attempt,
    String reason,
    Instant silentSince,
    Instant answeredAt
) {

    public enum Verdict {
        /** Nothing points at a hung Pro 4, and nothing is to be told. */
        NONE,
        /** The Pro 4 has been silent long enough, and a cut is allowed: attempt {@code attempt}. */
        DUE,
        /** The Pro 4 has been silent long enough, but a cut is not allowed now: {@code reason}. */
        HELD,
        /** The Pro 4 answers again after a cut of its power (HAS-560). */
        RETURNED,
        /** The relay of the guard was read off with no cut of this service in the last minute (HAS-560). */
        RESTORE
    }

    static PowerCutJudgement none() {
        return new PowerCutJudgement(Verdict.NONE, 0, 0, null, null, null);
    }

    static PowerCutJudgement due(final int silentPasses, final int attempt) {
        return new PowerCutJudgement(Verdict.DUE, silentPasses, attempt, null, null, null);
    }

    static PowerCutJudgement held(final int silentPasses, final String reason) {
        return new PowerCutJudgement(Verdict.HELD, silentPasses, 0, reason, null, null);
    }

    static PowerCutJudgement returned(final int attempt, final Instant silentSince, final Instant answeredAt) {
        return new PowerCutJudgement(Verdict.RETURNED, 0, attempt, null, silentSince, answeredAt);
    }

    static PowerCutJudgement restore(final int silentPasses) {
        return new PowerCutJudgement(Verdict.RESTORE, silentPasses, 0, null, null, null);
    }

    public boolean isDue() {
        return verdict == Verdict.DUE;
    }

    public boolean isHeld() {
        return verdict == Verdict.HELD;
    }
}
