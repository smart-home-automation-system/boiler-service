package cloud.cholewa.boiler.history;

import cloud.cholewa.boiler.infrastructure.error.InvalidPeriodException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

//HAS-574: the bounds of a read of the history of the furnace - one day at least, 92 days of totals, 7 days of periods
class FurnacePeriodTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 9);

    @Test
    void should_take_one_day_as_from_midnight_to_the_next() {
        final FurnacePeriod period = FurnacePeriod.ofHistory(DAY, DAY);

        assertThat(period.start()).isEqualTo(DAY.atStartOfDay());
        assertThat(period.end()).isEqualTo(DAY.plusDays(1).atStartOfDay());
    }

    @Test
    void should_refuse_from_after_to() {
        final LocalDate dayBefore = DAY.minusDays(1);

        assertThatThrownBy(() -> FurnacePeriod.ofDays(DAY, dayBefore))
            .isInstanceOf(InvalidPeriodException.class)
            .hasMessage("from 2026-12-09 is after to 2026-12-08");
    }

    @Test
    void should_take_at_most_92_days_of_totals() {
        assertThat(FurnacePeriod.ofDays(DAY.minusDays(91), DAY).from()).isEqualTo(DAY.minusDays(91));
        final LocalDate tooEarly = DAY.minusDays(92);

        assertThatThrownBy(() -> FurnacePeriod.ofDays(tooEarly, DAY))
            .isInstanceOf(InvalidPeriodException.class)
            .hasMessage("A period has at most 92 days, from 2026-09-08 to 2026-12-09 has 93");
    }

    @Test
    void should_take_at_most_7_days_of_periods() {
        assertThat(FurnacePeriod.ofHistory(DAY.minusDays(6), DAY).from()).isEqualTo(DAY.minusDays(6));
        final LocalDate tooEarly = DAY.minusDays(7);

        assertThatThrownBy(() -> FurnacePeriod.ofHistory(tooEarly, DAY))
            .isInstanceOf(InvalidPeriodException.class)
            .hasMessage("A period has at most 7 days, from 2026-12-02 to 2026-12-09 has 8");
    }
}
