package cloud.cholewa.boiler.history;

import cloud.cholewa.boiler.infrastructure.error.InvalidPeriodException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * The days a read of the history of the furnace covers (HAS-574) - dates of the house, {@code from} and {@code to} both
 * included. The lower bound is one day ({@code from} not after {@code to}), the upper bound is the read's own: at most
 * {@link #LONGEST_DAYS} days for the totals of the days, {@link #LONGEST_HISTORY} days for the periods of the timeline
 * (about 600 rows a day while the house heats). Outside them 400 {@code INVALID_PERIOD}.
 */
public record FurnacePeriod(LocalDate from, LocalDate to) {

    static final int LONGEST_DAYS = 92;
    static final int LONGEST_HISTORY = 7;

    public FurnacePeriod {
        if (from.isAfter(to)) {
            throw new InvalidPeriodException("from " + from + " is after to " + to);
        }
    }

    public static FurnacePeriod ofDays(final LocalDate from, final LocalDate to) {
        return bounded(new FurnacePeriod(from, to), LONGEST_DAYS);
    }

    public static FurnacePeriod ofHistory(final LocalDate from, final LocalDate to) {
        return bounded(new FurnacePeriod(from, to), LONGEST_HISTORY);
    }

    //the first moment of the period
    public LocalDateTime start() {
        return from.atStartOfDay();
    }

    //the first moment after the period
    public LocalDateTime end() {
        return to.plusDays(1).atStartOfDay();
    }

    private static FurnacePeriod bounded(final FurnacePeriod period, final int longest) {
        final long days = ChronoUnit.DAYS.between(period.from(), period.to()) + 1;
        if (days > longest) {
            throw new InvalidPeriodException("A period has at most " + longest + " days, from " + period.from()
                + " to " + period.to() + " has " + days);
        }
        return period;
    }
}
