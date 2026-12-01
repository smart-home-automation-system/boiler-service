package cloud.cholewa.boiler.service;

/**
 * What {@link PowerCutRule} made of one control pass (HAS-559).
 *
 * @param verdict      whether the power of the Pro 4 is to be cut now
 * @param silentPasses how many passes in a row the Pro 4 has said nothing to every call; 0 with {@code NONE}
 * @param attempt      the number of the attempt within the outage, with {@code DUE} only
 * @param reason       why a cut is held back, with {@code HELD} only
 */
public record PowerCutJudgement(Verdict verdict, int silentPasses, int attempt, String reason) {

    public enum Verdict {
        /** Nothing points at a hung Pro 4. */
        NONE,
        /** The Pro 4 has been silent long enough, and a cut is allowed: attempt {@code attempt}. */
        DUE,
        /** The Pro 4 has been silent long enough, but a cut is not allowed now: {@code reason}. */
        HELD
    }

    static PowerCutJudgement none() {
        return new PowerCutJudgement(Verdict.NONE, 0, 0, null);
    }

    static PowerCutJudgement due(final int silentPasses, final int attempt) {
        return new PowerCutJudgement(Verdict.DUE, silentPasses, attempt, null);
    }

    static PowerCutJudgement held(final int silentPasses, final String reason) {
        return new PowerCutJudgement(Verdict.HELD, silentPasses, 0, reason);
    }

    public boolean isDue() {
        return verdict == Verdict.DUE;
    }

    public boolean isHeld() {
        return verdict == Verdict.HELD;
    }
}
