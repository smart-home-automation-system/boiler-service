package cloud.cholewa.boiler.model;

import java.time.LocalDate;

/**
 * One day of {@code GET /home/boiler/furnace/days} (HAS-574) - the contract of the charts of the dashboard (HAS-575).
 * A period across midnight is split between its days; today counts up to the time of the read. A day the history does
 * not reach (before the first row, or after today) is left out, never answered as zeros. The minutes are whole minutes,
 * rounded; the part of a day no state covers (before the first row) is in none of them.
 *
 * @param enabledMinutes the output of the furnace on - idle and burning together
 * @param burningMinutes the burner on
 * @param unknownMinutes the Pro 4 did not answer its read
 * @param burnerStarts   the periods of burning that started that day, each a start of the burner
 */
public record FurnaceDayReply(
    LocalDate date,
    long enabledMinutes,
    long burningMinutes,
    long unknownMinutes,
    int burnerStarts
) {
}
