package cloud.cholewa.boiler.model;

import java.time.LocalDateTime;

/**
 * One period of {@code GET /home/boiler/furnace/history} (HAS-574) - the timeline of the dashboard (HAS-575): the local
 * time of the house, cut to the period asked for; the period still open ends at the time of the read.
 *
 * @param state {@code off}, {@code idle}, {@code burning} or {@code unknown} - the texts of the table furnace_state
 */
public record FurnacePeriodReply(LocalDateTime start, LocalDateTime end, String state) {
}
