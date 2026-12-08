package cloud.cholewa.boiler.history;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.r2dbc.test.autoconfigure.DataR2dbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import reactor.test.StepVerifier;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

//The table furnace_state as the migration V1 of the service creates it (HAS-573), in a PostgreSQL in Docker - the setup
//of the repository tests of media-service. Without a Docker the test fails
@DataR2dbcTest
@Testcontainers
@ActiveProfiles("test")
@Import(FurnaceStateRepository.class)
class FurnaceStateRepositoryTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 8, 18, 30, 15, 123456000);

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @Autowired
    private FurnaceStateRepository sut;

    @Autowired
    private DatabaseClient databaseClient;

    @DynamicPropertySource
    static void connectToTheContainer(final DynamicPropertyRegistry registry) {
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://%s:%d/%s".formatted(
            POSTGRES.getHost(), POSTGRES.getMappedPort(5432), POSTGRES.getDatabaseName()));
        registry.add("spring.r2dbc.username", POSTGRES::getUsername);
        registry.add("spring.r2dbc.password", POSTGRES::getPassword);
    }

    @BeforeAll
    static void migrate() {
        Flyway.configure()
            .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
            .load()
            .migrate();
    }

    @BeforeEach
    void forgetTheStates() {
        databaseClient.sql("DELETE FROM furnace_state").then().as(StepVerifier::create).verifyComplete();
    }

    @Test
    void should_have_no_last_state_in_an_empty_table() {
        sut.lastState().as(StepVerifier::create).verifyComplete();
    }

    //the time keeps its microseconds and the state its text - the values the reads of HAS-574 take
    @Test
    void should_insert_a_row_with_the_text_of_the_state_and_its_time() {
        sut.insert(new FurnaceStateChange(FurnaceState.BURNING, AT)).as(StepVerifier::create).verifyComplete();

        assertThat(rows()).containsExactly(Map.of("state", "burning", "changed_at", AT));
    }

    //by the order of the inserts, not by the time: the local time goes back an hour once a year
    @Test
    void should_read_the_state_of_the_last_inserted_row() {
        sut.insert(new FurnaceStateChange(FurnaceState.IDLE, AT)).as(StepVerifier::create).verifyComplete();
        sut.insert(new FurnaceStateChange(FurnaceState.UNKNOWN, AT.minusHours(1))).as(StepVerifier::create).verifyComplete();

        sut.lastState().as(StepVerifier::create).expectNext(FurnaceState.UNKNOWN).verifyComplete();
    }

    @Test
    void should_store_every_state() {
        for (final FurnaceState state : FurnaceState.values()) {
            sut.insert(new FurnaceStateChange(state, AT)).as(StepVerifier::create).verifyComplete();
            sut.lastState().as(StepVerifier::create).expectNext(state).verifyComplete();
        }
    }

    //the check of V1 refuses a state the service does not know
    @Test
    void should_refuse_a_state_the_migration_does_not_know() {
        databaseClient.sql("INSERT INTO furnace_state (state, changed_at) VALUES ('on', :at)")
            .bind("at", AT)
            .then()
            .as(StepVerifier::create)
            .verifyError(DataIntegrityViolationException.class);
    }

    private List<Map<String, Object>> rows() {
        return databaseClient.sql("SELECT state, changed_at FROM furnace_state ORDER BY id")
            .map(row -> Map.<String, Object>of(
                "state", row.get("state", String.class),
                "changed_at", row.get("changed_at", LocalDateTime.class)))
            .all()
            .collectList()
            .block();
    }
}
