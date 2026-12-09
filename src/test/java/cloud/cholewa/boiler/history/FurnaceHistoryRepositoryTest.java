package cloud.cholewa.boiler.history;

import cloud.cholewa.boiler.model.FurnaceDayReply;
import cloud.cholewa.boiler.model.FurnacePeriodReply;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.r2dbc.test.autoconfigure.DataR2dbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import reactor.test.StepVerifier;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

//HAS-574: the totals of the days and the periods of the timeline on the table of the migration V1, in a PostgreSQL in
//Docker (the setup of FurnaceStateRepositoryTest). Without a Docker the test fails
@DataR2dbcTest
@Testcontainers
@ActiveProfiles("test")
@Import({FurnaceHistoryRepository.class, FurnaceStateRepository.class})
class FurnaceHistoryRepositoryTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 8);
    private static final LocalDate NEXT_DAY = DAY.plusDays(1);

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @Autowired
    private FurnaceHistoryRepository sut;

    @Autowired
    private FurnaceStateRepository stateRepository;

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

    //two cycles of the burner: enabled from 06:00 to 06:23, burning 2 + 3 min, two starts
    @Test
    void should_sum_the_states_of_a_day_and_count_every_period_of_burning_as_a_start() {
        store(FurnaceState.IDLE, DAY.atTime(6, 0));
        store(FurnaceState.BURNING, DAY.atTime(6, 10));
        store(FurnaceState.IDLE, DAY.atTime(6, 12));
        store(FurnaceState.BURNING, DAY.atTime(6, 20));
        store(FurnaceState.OFF, DAY.atTime(6, 23));
        store(FurnaceState.UNKNOWN, DAY.atTime(20, 0));
        store(FurnaceState.OFF, DAY.atTime(20, 4, 30));

        sut.days(FurnacePeriod.ofDays(DAY, DAY), NEXT_DAY.atTime(10, 0), ZONE)
            .as(StepVerifier::create)
            .expectNext(new FurnaceDayReply(DAY, 23, 5, 5, 2))
            .verifyComplete();
    }

    //a period across midnight counts on both days; its start belongs to the day it started on
    @Test
    void should_split_a_period_across_midnight_between_its_days() {
        store(FurnaceState.BURNING, DAY.atTime(23, 50));
        store(FurnaceState.IDLE, NEXT_DAY.atTime(0, 10));
        store(FurnaceState.OFF, NEXT_DAY.atTime(0, 30));

        sut.days(FurnacePeriod.ofDays(DAY, NEXT_DAY), NEXT_DAY.atTime(10, 0), ZONE)
            .as(StepVerifier::create)
            .expectNext(new FurnaceDayReply(DAY, 10, 10, 0, 1))
            .expectNext(new FurnaceDayReply(NEXT_DAY, 30, 10, 0, 0))
            .verifyComplete();
    }

    //the last row lasts up to the time of the read, and a day after today is left out
    @Test
    void should_end_the_open_period_at_now_and_leave_out_the_days_after_today() {
        store(FurnaceState.BURNING, DAY.atTime(10, 0));

        sut.days(FurnacePeriod.ofDays(DAY, DAY.plusDays(2)), DAY.atTime(10, 30), ZONE)
            .as(StepVerifier::create)
            .expectNext(new FurnaceDayReply(DAY, 30, 30, 0, 1))
            .verifyComplete();
    }

    //a day the history does not reach is left out, never answered as zeros; a day inside a long off is answered
    @Test
    void should_leave_out_the_days_before_the_first_row() {
        store(FurnaceState.OFF, DAY.minusDays(1).atTime(12, 0));
        store(FurnaceState.IDLE, NEXT_DAY.atTime(6, 0));

        sut.days(FurnacePeriod.ofDays(DAY.minusDays(3), NEXT_DAY), NEXT_DAY.atTime(7, 0), ZONE)
            .as(StepVerifier::create)
            .expectNext(new FurnaceDayReply(DAY.minusDays(1), 0, 0, 0, 0))
            .expectNext(new FurnaceDayReply(DAY, 0, 0, 0, 0))
            .expectNext(new FurnaceDayReply(NEXT_DAY, 60, 0, 0, 0))
            .verifyComplete();
    }

    //a period of burning that began before the period asked for is not a start inside it
    @Test
    void should_not_count_a_start_before_the_period() {
        store(FurnaceState.BURNING, DAY.minusDays(1).atTime(23, 58));
        store(FurnaceState.IDLE, DAY.atTime(0, 2));

        sut.days(FurnacePeriod.ofDays(DAY, DAY), DAY.atTime(1, 2), ZONE)
            .as(StepVerifier::create)
            .expectNext(new FurnaceDayReply(DAY, 62, 2, 0, 0))
            .verifyComplete();
    }

    //the clocks skip 02:00-03:00 on 2027-03-28: burning from 01:30 to 03:30 on the wall is one hour
    @Test
    void should_count_the_hour_the_clocks_skip_as_it_passed() {
        final LocalDate summerTime = LocalDate.of(2027, 3, 28);
        store(FurnaceState.BURNING, summerTime.atTime(1, 30));
        store(FurnaceState.OFF, summerTime.atTime(3, 30));

        sut.days(FurnacePeriod.ofDays(summerTime, summerTime), summerTime.atTime(12, 0), ZONE)
            .as(StepVerifier::create)
            .expectNext(new FurnaceDayReply(summerTime, 60, 60, 0, 1))
            .verifyComplete();
    }

    //the timeline: the periods cut to the day asked for, the open one ending at now
    @Test
    void should_answer_the_periods_cut_to_the_period_with_the_open_one_ending_at_now() {
        store(FurnaceState.OFF, DAY.minusDays(1).atTime(20, 0));
        store(FurnaceState.IDLE, DAY.atTime(6, 0));
        store(FurnaceState.BURNING, DAY.atTime(6, 2));
        store(FurnaceState.IDLE, DAY.atTime(6, 4, 30));

        sut.history(FurnacePeriod.ofHistory(DAY, DAY), DAY.atTime(7, 0))
            .as(StepVerifier::create)
            .expectNext(new FurnacePeriodReply(DAY.atStartOfDay(), DAY.atTime(6, 0), "off"))
            .expectNext(new FurnacePeriodReply(DAY.atTime(6, 0), DAY.atTime(6, 2), "idle"))
            .expectNext(new FurnacePeriodReply(DAY.atTime(6, 2), DAY.atTime(6, 4, 30), "burning"))
            .expectNext(new FurnacePeriodReply(DAY.atTime(6, 4, 30), DAY.atTime(7, 0), "idle"))
            .verifyComplete();
    }

    //a period that goes on after the end of the day asked for ends at its midnight; the rows after it are not answered
    @Test
    void should_end_the_last_period_at_the_end_of_the_period_asked_for() {
        store(FurnaceState.BURNING, DAY.atTime(23, 59));
        store(FurnaceState.IDLE, NEXT_DAY.atTime(0, 1));

        sut.history(FurnacePeriod.ofHistory(DAY, DAY), NEXT_DAY.atTime(5, 0))
            .as(StepVerifier::create)
            .expectNext(new FurnacePeriodReply(DAY.atTime(23, 59), NEXT_DAY.atStartOfDay(), "burning"))
            .verifyComplete();
    }

    //the clocks go back 03:00-02:00 on 2026-10-25: a row of the second 02:10 follows one of the first 02:50
    @Test
    void should_never_answer_a_period_that_ends_before_it_starts() {
        final LocalDate winterTime = LocalDate.of(2026, 10, 25);
        store(FurnaceState.IDLE, winterTime.atTime(2, 50));
        store(FurnaceState.BURNING, winterTime.atTime(2, 10));

        sut.history(FurnacePeriod.ofHistory(winterTime, winterTime), winterTime.atTime(3, 0))
            .as(StepVerifier::create)
            .expectNext(new FurnacePeriodReply(winterTime.atTime(2, 10), winterTime.atTime(3, 0), "burning"))
            .expectNext(new FurnacePeriodReply(winterTime.atTime(2, 50), winterTime.atTime(2, 50), "idle"))
            .verifyComplete();
    }

    @Test
    void should_answer_nothing_before_the_first_row() {
        store(FurnaceState.IDLE, NEXT_DAY.atTime(6, 0));

        sut.history(FurnacePeriod.ofHistory(DAY, DAY), NEXT_DAY.atTime(7, 0)).as(StepVerifier::create).verifyComplete();
        sut.days(FurnacePeriod.ofDays(DAY, DAY), NEXT_DAY.atTime(7, 0), ZONE).as(StepVerifier::create).verifyComplete();
    }

    private void store(final FurnaceState state, final LocalDateTime at) {
        stateRepository.insert(new FurnaceStateChange(state, at)).as(StepVerifier::create).verifyComplete();
    }
}
