package cloud.cholewa.boiler.history;

import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

//The table furnace_state (HAS-573, V1) - FurnaceStateRepositoryTest runs it against a PostgreSQL in Docker on the table
//the migration creates. A statement each, so a pass holds a connection of the pool of 2 for one round trip at a time
@Repository
@RequiredArgsConstructor
public class FurnaceStateRepository {

    private static final String INSERT = """
        INSERT INTO furnace_state (state, changed_at)
        VALUES (:state, :changedAt)
        """;

    //by id, not by changed_at: the local time of the house goes back an hour once a year
    private static final String LAST_STATE = """
        SELECT state
        FROM furnace_state
        ORDER BY id DESC
        LIMIT 1
        """;

    private final DatabaseClient databaseClient;

    public Mono<Void> insert(final FurnaceStateChange change) {
        return databaseClient.sql(INSERT)
            .bind("state", change.state().value())
            .bind("changedAt", change.changedAt())
            .fetch().rowsUpdated().then();
    }

    //the state of the last row, empty while the table has none
    public Mono<FurnaceState> lastState() {
        return databaseClient.sql(LAST_STATE)
            .map(row -> FurnaceState.fromValue(row.get("state", String.class)))
            .one();
    }
}
