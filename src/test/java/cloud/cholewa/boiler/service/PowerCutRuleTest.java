package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.client.CallFailure;
import cloud.cholewa.boiler.client.ShellyCall;
import cloud.cholewa.boiler.config.PowerGuardProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every test is a sequence of control passes a minute apart: the calls of a pass and the read of the guard
 * tell the rule how they ended, and the pass ends by asking it for its judgement. The rule is built at 10:00
 * Warsaw time and the tests start once its warm-up of 5 min is over, unless they test the warm-up itself.
 */
class PowerCutRuleTest {

    private static final Duration PASS = Duration.ofMinutes(1);
    private static final PowerGuardProperties PROPERTIES = new PowerGuardProperties(
        false, 3, Duration.ofMinutes(5), Duration.ofMinutes(10), Duration.ofMinutes(30));

    //10:00 in Warsaw
    private final MovableClock clock = new MovableClock(Instant.parse("2026-12-01T09:00:00Z"));

    private PowerCutRule sut;

    @BeforeEach
    void setUp() {
        sut = new PowerCutRule(PROPERTIES, clock);
        clock.advance(PROPERTIES.warmUp());
    }

    //10:05, 10:06, 10:07
    @Test
    void should_cut_once_the_pro_4_said_nothing_for_the_passes_in_a_row() {
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.none());
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.none());
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.due(3, 1));
    }

    @Test
    void should_honour_the_number_of_passes_configured() {
        sut = new PowerCutRule(new PowerGuardProperties(
            false, 5, Duration.ofMinutes(5), Duration.ofMinutes(10), Duration.ofMinutes(30)), clock);
        clock.advance(PROPERTIES.warmUp());

        assertThat(hungPasses(4)).hasSize(4)
            .allMatch(judgement -> judgement.verdict() == PowerCutJudgement.Verdict.NONE);
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.due(5, 1));
    }

    //an error status is a Pro 4 that is alive: never a reason for a cut, and the silence counts again
    @Test
    void should_count_the_silence_again_after_a_pass_the_pro_4_answered_in() {
        hungPasses(2);
        sut.recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        sut.recordGuardOutput(true);
        assertThat(closePass()).isEqualTo(PowerCutJudgement.none());

        assertThat(hungPasses(2)).hasSize(2)
            .allMatch(judgement -> judgement.verdict() == PowerCutJudgement.Verdict.NONE);
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.due(3, 1));
    }

    //one call that got an answer is enough: the Pro 4 is not hung
    @Test
    void should_not_take_a_pass_with_one_answered_call_for_a_silent_one() {
        hungPasses(2);
        sut.recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
        sut.recordAnswer(ShellyCall.COMMAND);
        sut.recordGuardOutput(true);

        assertThat(closePass()).isEqualTo(PowerCutJudgement.none());
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.none());
    }

    //the status of the Pro 4 is cached for a minute: a pass may not call it at all, and says nothing then
    @Test
    void should_neither_count_nor_break_the_silence_in_a_pass_that_did_not_call_the_pro_4() {
        hungPasses(2);
        sut.recordGuardOutput(true);
        assertThat(closePass()).isEqualTo(PowerCutJudgement.none());

        assertThat(hungPass()).isEqualTo(PowerCutJudgement.due(3, 1));
    }

    //both devices silent - a power cut of the boiler room, the network: a cut would change nothing
    @Test
    void should_hold_the_cut_when_the_guard_did_not_answer_in_the_pass() {
        hungPasses(2);
        sut.recordFailure(ShellyCall.STATUS, CallFailure.SILENT);

        assertThat(closePass()).isEqualTo(PowerCutJudgement.held(3, "the power guard did not answer in this pass"));
        assertThat(sut.cutsUsedUp()).isFalse();
    }

    //the guard answered in an earlier pass: not proof that it is there now
    @Test
    void should_judge_the_guard_by_the_pass_alone() {
        hungPasses(2);
        sut.recordFailure(ShellyCall.STATUS, CallFailure.SILENT);

        assertThat(closePass().verdict()).isEqualTo(PowerCutJudgement.Verdict.HELD);
    }

    //the Pro 4 has no power at all: cutting it again would not help. Within a minute of a cut it is the cut itself
    @Test
    void should_hold_the_cut_when_the_relay_of_the_guard_is_off_right_after_a_cut() {
        hungPasses(2);
        sut.recordCut(1);
        sut.recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
        sut.recordGuardOutput(false);

        assertThat(closePass()).isEqualTo(PowerCutJudgement.held(3, "the relay of the power guard is off"));
    }

    //HAS-560: off with no cut of this service behind it - the Pro 4 has no power for no reason: switch it on
    @Test
    void should_restore_the_guard_found_off_with_no_cut_behind_it() {
        hungPasses(2);
        sut.recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
        sut.recordGuardOutput(false);

        assertThat(closePass()).isEqualTo(PowerCutJudgement.restore(3));
    }

    //the status of the Pro 4 may be cached: the guard is read in every pass, and judged in every pass
    @Test
    void should_restore_the_guard_found_off_in_a_pass_that_did_not_call_the_pro_4() {
        sut.recordGuardOutput(false);

        assertThat(closePass()).isEqualTo(PowerCutJudgement.restore(0));
    }

    //a cut 10:07; the guard read off at 10:07:30 is the cut, at 10:08:30 it is not
    @Test
    void should_restore_the_guard_found_off_a_minute_after_a_cut() {
        hungPasses(3);
        sut.recordCut(1);

        clock.advance(Duration.ofSeconds(30));
        sut.recordGuardOutput(false);
        assertThat(closePass().verdict()).isEqualTo(PowerCutJudgement.Verdict.NONE);

        sut.recordGuardOutput(false);
        assertThat(closePass().verdict()).isEqualTo(PowerCutJudgement.Verdict.RESTORE);
    }

    @Test
    void should_not_restore_the_guard_that_is_on() {
        sut.recordGuardOutput(true);

        assertThat(closePass()).isEqualTo(PowerCutJudgement.none());
    }

    //HAS-560: silent from the first silent call of 10:05 (the clock of the calls), cut at 10:07, back at 10:08
    @Test
    void should_tell_the_return_of_the_pro_4_after_a_cut_with_its_silence() {
        final Instant silentSince = clock.instant();
        hungPasses(3);
        sut.recordCut(1);

        assertThat(answeringPass())
            .isEqualTo(PowerCutJudgement.returned(1, silentSince, Instant.parse("2026-12-01T09:08:00Z")));
    }

    //an error status is a Pro 4 that has power and runs: it is back, though the outage of the attempts goes on
    @Test
    void should_tell_the_return_of_the_pro_4_that_answered_with_an_error() {
        hungPasses(3);
        sut.recordCut(1);
        sut.recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        sut.recordGuardOutput(true);

        assertThat(closePass().verdict()).isEqualTo(PowerCutJudgement.Verdict.RETURNED);
    }

    //the return is told once; and without a cut an answer after a silence is nothing to tell
    @Test
    void should_tell_the_return_once_and_never_without_a_cut() {
        hungPasses(2);
        assertThat(answeringPass()).isEqualTo(PowerCutJudgement.none());

        hungPasses(3);
        sut.recordCut(1);
        assertThat(answeringPass().verdict()).isEqualTo(PowerCutJudgement.Verdict.RETURNED);
        assertThat(answeringPass()).isEqualTo(PowerCutJudgement.none());
    }

    //a second cut while the Pro 4 is still silent: the return names the latest, the silence starts at the first
    @Test
    void should_tell_the_return_after_the_latest_of_several_cuts() {
        final Instant silentSince = clock.instant();
        hungPasses(3);
        sut.recordCut(1);
        hungPasses(10);
        sut.recordCut(2);

        assertThat(answeringPass())
            .isEqualTo(PowerCutJudgement.returned(2, silentSince, Instant.parse("2026-12-01T09:18:00Z")));
    }

    //a pass that did not call the Pro 4 shows nothing of its return
    @Test
    void should_not_tell_the_return_in_a_pass_that_did_not_call_the_pro_4() {
        hungPasses(3);
        sut.recordCut(1);
        sut.recordGuardOutput(true);

        assertThat(closePass()).isEqualTo(PowerCutJudgement.none());
    }

    //a pod that has just started has seen too little of the silence: built at 10:00, it may cut from 10:05
    @Test
    void should_hold_the_cut_while_the_service_warms_up() {
        sut = new PowerCutRule(PROPERTIES, clock);

        assertThat(hungPasses(2)).hasSize(2)
            .allMatch(judgement -> judgement.verdict() == PowerCutJudgement.Verdict.NONE);
        assertThat(hungPasses(3)).containsExactly(
            PowerCutJudgement.held(3, "the service runs for less than 5 min"),
            PowerCutJudgement.held(4, "the service runs for less than 5 min"),
            PowerCutJudgement.held(5, "the service runs for less than 5 min")
        );
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.due(6, 1));
    }

    //first cut 10:07, then the Pro 4 is judged anew - three silent passes - and the second waits until 10:17
    @Test
    void should_allow_the_second_attempt_ten_minutes_after_the_first() {
        hungPasses(3);

        final List<PowerCutJudgement> waiting = hungPasses(9);

        assertThat(waiting.subList(0, 2)).hasSize(2)
            .allMatch(judgement -> judgement.verdict() == PowerCutJudgement.Verdict.NONE);
        assertThat(waiting.subList(2, 9)).hasSize(7).allMatch(
            judgement -> "the next attempt is allowed at 10:17".equals(judgement.reason()));
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.due(10, 2));
    }

    //second cut 10:17, the third waits until 10:47
    @Test
    void should_allow_the_third_attempt_thirty_minutes_after_the_second() {
        hungPasses(13);

        final List<PowerCutJudgement> waiting = hungPasses(29);

        assertThat(waiting.subList(2, 29)).hasSize(27).allMatch(
            judgement -> "the next attempt is allowed at 10:47".equals(judgement.reason()));
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.due(30, 3));
    }

    @Test
    void should_stop_after_three_attempts_in_one_outage() {
        assertThat(hungPasses(43)).filteredOn(PowerCutJudgement::isDue).hasSize(3);

        final List<PowerCutJudgement> afterwards = hungPasses(120);

        assertThat(afterwards).hasSize(120).noneMatch(PowerCutJudgement::isDue);
        assertThat(afterwards.get(119).reason()).isEqualTo("the limit of 3 attempts in this outage is used up");
        assertThat(sut.cutsUsedUp()).isTrue();
    }

    //a pass that proves the Pro 4 - called, every call answered - ends the outage: the next one starts afresh
    @Test
    void should_count_the_attempts_anew_after_a_pass_that_proves_the_pro_4() {
        hungPasses(43);
        assertThat(sut.cutsUsedUp()).isTrue();

        workingPass();

        assertThat(sut.cutsUsedUp()).isFalse();
        hungPasses(2);
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.due(3, 1));
    }

    //an error status shows the Pro 4 alive, not that it works: the outage, and its attempts, go on
    @Test
    void should_not_end_the_outage_with_a_pass_the_pro_4_answered_with_an_error() {
        hungPasses(3);
        sut.recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        sut.recordGuardOutput(true);
        closePass();

        final List<PowerCutJudgement> next = hungPasses(9);

        assertThat(next).filteredOn(PowerCutJudgement::isDue).extracting(PowerCutJudgement::attempt).containsExactly(2);
    }

    //three outages, three attempts each, the last ones within 24 h of the first: the seventh waits for a day
    @Test
    void should_stop_after_six_attempts_in_a_day() {
        hungPasses(43);
        workingPass();
        hungPasses(43);
        workingPass();

        final List<PowerCutJudgement> third = hungPasses(3);

        assertThat(third.get(2)).isEqualTo(PowerCutJudgement.held(3, "the limit of 6 attempts in 24 h is used up"));
        assertThat(sut.cutsUsedUp()).isTrue();
    }

    //the first attempt was at 10:07: the 24 h end at 10:07 the next day
    @Test
    void should_allow_an_attempt_again_once_the_first_of_the_day_is_24_hours_old() {
        hungPasses(43);
        workingPass();
        hungPasses(43);
        workingPass();
        hungPasses(3);

        clock.set(Instant.parse("2026-12-02T09:06:00Z"));
        assertThat(hungPass().verdict()).isEqualTo(PowerCutJudgement.Verdict.HELD);
        assertThat(hungPass()).isEqualTo(PowerCutJudgement.due(5, 1));
    }

    @Test
    void should_have_cuts_left_before_any_attempt() {
        assertThat(sut.cutsUsedUp()).isFalse();
    }

    private PowerCutJudgement hungPass() {
        sut.recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
        sut.recordGuardOutput(true);
        return closePass();
    }

    private List<PowerCutJudgement> hungPasses(final int passes) {
        final List<PowerCutJudgement> judgements = new ArrayList<>();
        for (int pass = 0; pass < passes; pass++) {
            judgements.add(hungPass());
        }
        return judgements;
    }

    private void workingPass() {
        sut.recordAnswer(ShellyCall.STATUS);
        sut.recordAnswer(ShellyCall.COMMAND);
        sut.recordGuardOutput(true);
        assertThat(closePass()).isEqualTo(PowerCutJudgement.none());
    }

    private PowerCutJudgement answeringPass() {
        sut.recordAnswer(ShellyCall.STATUS);
        sut.recordGuardOutput(true);
        return closePass();
    }

    private PowerCutJudgement closePass() {
        final PowerCutJudgement judgement = sut.closePass();
        clock.advance(PASS);
        return judgement;
    }

    private static final class MovableClock extends Clock {

        private static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");

        private Instant now;

        private MovableClock(final Instant now) {
            this.now = now;
        }

        void advance(final Duration duration) {
            now = now.plus(duration);
        }

        void set(final Instant instant) {
            now = instant;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZONE;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
