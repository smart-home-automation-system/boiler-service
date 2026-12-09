package cloud.cholewa.boiler.history;

import cloud.cholewa.boiler.infrastructure.error.InvalidPeriodException;
import cloud.cholewa.boiler.model.FurnaceDayReply;
import cloud.cholewa.boiler.model.FurnacePeriodReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

//HAS-574: now and the zone come from the clock of the service, a refused period never reaches the database
@ExtendWith(MockitoExtension.class)
class FurnaceHistoryServiceTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 9);
    private static final LocalDateTime NOW = DAY.atTime(10, 15);
    private static final Clock CLOCK = Clock.fixed(NOW.atZone(ZONE).toInstant(), ZONE);

    @Mock
    private FurnaceHistoryRepository repository;

    @Test
    void should_read_the_days_up_to_now_in_the_zone_of_the_house() {
        final FurnaceDayReply day = new FurnaceDayReply(DAY, 10, 4, 0, 2);
        when(repository.days(new FurnacePeriod(DAY, DAY), NOW, ZONE)).thenReturn(Flux.just(day));

        new FurnaceHistoryService(repository, CLOCK).days(DAY, DAY)
            .as(StepVerifier::create)
            .expectNext(day)
            .verifyComplete();
    }

    @Test
    void should_read_the_periods_up_to_now() {
        final FurnacePeriodReply period = new FurnacePeriodReply(DAY.atStartOfDay(), NOW, "off");
        when(repository.history(new FurnacePeriod(DAY, DAY), NOW)).thenReturn(Flux.just(period));

        new FurnaceHistoryService(repository, CLOCK).history(DAY, DAY)
            .as(StepVerifier::create)
            .expectNext(period)
            .verifyComplete();
    }

    //now is read when the read is subscribed, not when it is built: the same publisher subscribed again reads it anew
    @Test
    void should_read_now_at_every_subscription() {
        final MovableClock clock = new MovableClock(NOW.atZone(ZONE).toInstant());
        final FurnaceDayReply morning = new FurnaceDayReply(DAY, 10, 4, 0, 2);
        final FurnaceDayReply noon = new FurnaceDayReply(DAY, 20, 8, 0, 4);
        when(repository.days(new FurnacePeriod(DAY, DAY), NOW, ZONE)).thenReturn(Flux.just(morning));
        when(repository.days(new FurnacePeriod(DAY, DAY), NOW.plusHours(2), ZONE)).thenReturn(Flux.just(noon));
        final Flux<FurnaceDayReply> days = new FurnaceHistoryService(repository, clock).days(DAY, DAY);

        days.as(StepVerifier::create).expectNext(morning).verifyComplete();
        clock.moveBy(Duration.ofHours(2));
        days.as(StepVerifier::create).expectNext(noon).verifyComplete();
    }

    @Test
    void should_refuse_a_period_without_reading_the_database() {
        final FurnaceHistoryService sut = new FurnaceHistoryService(repository, CLOCK);

        sut.days(DAY, DAY.minusDays(1)).as(StepVerifier::create).verifyError(InvalidPeriodException.class);
        sut.history(DAY.minusDays(7), DAY).as(StepVerifier::create).verifyError(InvalidPeriodException.class);
        verifyNoInteractions(repository);
    }

    //a clock the test moves on between two subscriptions
    private static final class MovableClock extends Clock {

        private Instant instant;

        private MovableClock(final Instant instant) {
            this.instant = instant;
        }

        void moveBy(final Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZONE;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
