package cloud.cholewa.boiler.history;

import cloud.cholewa.boiler.model.FurnaceDayReply;
import cloud.cholewa.boiler.model.FurnacePeriodReply;
import io.r2dbc.spi.Readable;
import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * The reads of the history of the furnace (HAS-574) on the table furnace_state (HAS-573, V1). PostgreSQL only -
 * {@code FurnaceHistoryRepositoryTest} runs them against a PostgreSQL in Docker. One statement a call, so a read holds a
 * connection of the pool of 2 for one round trip at a time.
 * <p>
 * A state lasts from its row to the next row by id; the last row lasts up to {@code now}, which the service gives from
 * its clock - never {@code LOCALTIMESTAMP}: the session of the database runs in UTC, the rows are the local time of the
 * house. Only the rows from the last one at or before the start of the period to the first one at or after its end are
 * read. A length is counted in the zone given ({@code AT TIME ZONE}), so an hour the clocks skip or repeat is counted as
 * it passed, and a period whose times are out of order (the repeated hour) counts as nothing, never below zero. Nothing
 * is written while no pod runs, so the last row before a downtime lasts through it - accepted (HAS-573).
 */
@Repository
@RequiredArgsConstructor
public class FurnaceHistoryRepository {

    //the periods of the rows that may reach into [start, end): the window functions over those rows alone
    private static final String PERIODS = """
        bounds AS (
            SELECT COALESCE((SELECT MAX(id) FROM furnace_state WHERE changed_at <= :start), 0) AS first_id,
                   COALESCE((SELECT MIN(id) FROM furnace_state WHERE changed_at >= :end), 9223372036854775807) AS last_id
        ),
        periods AS (
            SELECT furnace_state.state,
                   furnace_state.changed_at AS started_at,
                   COALESCE(LEAD(furnace_state.changed_at) OVER (ORDER BY furnace_state.id), CAST(:now AS TIMESTAMP))
                       AS ended_at,
                   LAG(furnace_state.state) OVER (ORDER BY furnace_state.id) AS previous_state
            FROM furnace_state
            CROSS JOIN bounds
            WHERE furnace_state.id BETWEEN bounds.first_id AND bounds.last_id
        )
        """;

    //every day of [start, end) that began before now and that a period reaches: the periods split at midnight, the part
    //of each that falls in the day summed by state; a start of the burner is a period of burning starting in the day
    private static final String DAYS = "WITH " + PERIODS + """
        ,
        days AS (
            SELECT day AS day_start, day + INTERVAL '1 day' AS day_end
            FROM generate_series(CAST(:start AS TIMESTAMP), CAST(:end AS TIMESTAMP) - INTERVAL '1 day',
                                 INTERVAL '1 day') AS day
            WHERE day < CAST(:now AS TIMESTAMP)
        ),
        parts AS (
            SELECT days.day_start,
                   periods.state,
                   GREATEST(0, EXTRACT(EPOCH FROM
                       (LEAST(periods.ended_at, days.day_end) AT TIME ZONE CAST(:zone AS TEXT))
                       - (GREATEST(periods.started_at, days.day_start) AT TIME ZONE CAST(:zone AS TEXT)))) AS seconds,
                   periods.state = 'burning'
                       AND periods.previous_state IS DISTINCT FROM 'burning'
                       AND periods.started_at >= days.day_start AS burner_start
            FROM days
            JOIN periods ON periods.started_at < days.day_end AND periods.ended_at > days.day_start
        )
        SELECT CAST(day_start AS DATE) AS day,
               CAST(ROUND(COALESCE(SUM(seconds) FILTER (WHERE state IN ('idle', 'burning')), 0) / 60) AS BIGINT)
                   AS enabled_minutes,
               CAST(ROUND(COALESCE(SUM(seconds) FILTER (WHERE state = 'burning'), 0) / 60) AS BIGINT) AS burning_minutes,
               CAST(ROUND(COALESCE(SUM(seconds) FILTER (WHERE state = 'unknown'), 0) / 60) AS BIGINT) AS unknown_minutes,
               COUNT(*) FILTER (WHERE burner_start) AS burner_starts
        FROM parts
        GROUP BY day_start
        ORDER BY day_start
        """;

    //the periods that reach into [start, end) and began before now, cut to it, the earliest first; a period whose times
    //are out of order (stored in the hour the clocks repeat) ends where it starts, never before
    private static final String HISTORY = "WITH " + PERIODS + """
        SELECT GREATEST(started_at, CAST(:start AS TIMESTAMP)) AS period_start,
               GREATEST(LEAST(ended_at, CAST(:end AS TIMESTAMP)), started_at, CAST(:start AS TIMESTAMP)) AS period_end,
               state
        FROM periods
        WHERE started_at < CAST(:end AS TIMESTAMP)
          AND started_at < CAST(:now AS TIMESTAMP)
          AND ended_at > CAST(:start AS TIMESTAMP)
        ORDER BY started_at
        """;

    private static final String START = "start";
    private static final String END = "end";
    private static final String NOW = "now";
    private static final String ZONE = "zone";

    private final DatabaseClient databaseClient;

    //the totals of every day of the period the history reaches, up to now
    public Flux<FurnaceDayReply> days(final FurnacePeriod period, final LocalDateTime now, final ZoneId zone) {
        return databaseClient.sql(DAYS)
            .bind(START, period.start())
            .bind(END, period.end())
            .bind(NOW, now)
            .bind(ZONE, zone.getId())
            .map(FurnaceHistoryRepository::day)
            .all();
    }

    //the periods of the period asked for, the open one ending at now
    public Flux<FurnacePeriodReply> history(final FurnacePeriod period, final LocalDateTime now) {
        return databaseClient.sql(HISTORY)
            .bind(START, period.start())
            .bind(END, period.end())
            .bind(NOW, now)
            .map(FurnaceHistoryRepository::period)
            .all();
    }

    private static FurnaceDayReply day(final Readable row) {
        return new FurnaceDayReply(
            row.get("day", LocalDate.class),
            row.get("enabled_minutes", Long.class),
            row.get("burning_minutes", Long.class),
            row.get("unknown_minutes", Long.class),
            row.get("burner_starts", Long.class).intValue());
    }

    private static FurnacePeriodReply period(final Readable row) {
        return new FurnacePeriodReply(
            row.get("period_start", LocalDateTime.class),
            row.get("period_end", LocalDateTime.class),
            row.get("state", String.class));
    }
}
