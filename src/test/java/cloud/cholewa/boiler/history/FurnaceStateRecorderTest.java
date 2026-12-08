package cloud.cholewa.boiler.history;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

//HAS-573: a row on a change only, unknown for a silent Pro 4, and a database that never fails nor stalls the pass
@ExtendWith(MockitoExtension.class)
class FurnaceStateRecorderTest {

    private static final Instant START = Instant.parse("2026-12-08T17:00:00Z");
    private static final LocalDateTime START_LOCAL = LocalDateTime.of(2026, 12, 8, 18, 0);
    private static final Duration PASS = Duration.ofMinutes(1);

    @Mock
    private FurnaceStateRepository repository;

    private MovableClock clock;
    private FurnaceStateRecorder sut;

    @BeforeEach
    void setUp() {
        clock = new MovableClock(START);
        sut = new FurnaceStateRecorder(repository, clock);
    }

    //a new pod before its first read of the Pro 4 has nothing to store
    @Test
    void should_store_nothing_before_the_first_read() {
        sut.store().as(StepVerifier::create).verifyComplete();

        verifyNoInteractions(repository);
    }

    @Test
    void should_insert_the_first_state_into_an_empty_table() {
        when(repository.lastState()).thenReturn(Mono.empty());
        when(repository.insert(any())).thenReturn(Mono.empty());

        sut.observe(FurnaceState.IDLE);
        sut.store().as(StepVerifier::create).verifyComplete();

        verify(repository).insert(new FurnaceStateChange(FurnaceState.IDLE, START_LOCAL));
    }

    //the first read of a new pod writes a row only when the state differs from the last stored one
    @Test
    void should_not_insert_the_state_the_table_ends_with() {
        when(repository.lastState()).thenReturn(Mono.just(FurnaceState.BURNING));

        sut.observe(FurnaceState.BURNING);
        sut.store().as(StepVerifier::create).verifyComplete();

        verify(repository, never()).insert(any());
    }

    //one heating cycle: idle, burning, idle, off - a row each, and none for the passes in between
    @Test
    void should_insert_a_row_on_a_change_only() {
        when(repository.lastState()).thenReturn(Mono.just(FurnaceState.OFF));
        when(repository.insert(any())).thenReturn(Mono.empty());

        pass(FurnaceState.IDLE);
        pass(FurnaceState.IDLE);
        pass(FurnaceState.BURNING);
        pass(FurnaceState.BURNING);
        pass(FurnaceState.BURNING);
        pass(FurnaceState.IDLE);
        pass(FurnaceState.OFF);
        pass(FurnaceState.OFF);

        verify(repository).insert(new FurnaceStateChange(FurnaceState.IDLE, START_LOCAL));
        verify(repository).insert(new FurnaceStateChange(FurnaceState.BURNING, START_LOCAL.plusMinutes(2)));
        verify(repository).insert(new FurnaceStateChange(FurnaceState.IDLE, START_LOCAL.plusMinutes(5)));
        verify(repository).insert(new FurnaceStateChange(FurnaceState.OFF, START_LOCAL.plusMinutes(6)));
        verify(repository, times(4)).insert(any());
        //the last row is read once a pod: then this pod knows what it stored
        verify(repository, times(1)).lastState();
    }

    //a hang is never counted as burning or as idle
    @Test
    void should_insert_unknown_when_the_pro_4_is_silent() {
        when(repository.lastState()).thenReturn(Mono.just(FurnaceState.BURNING));
        when(repository.insert(any())).thenReturn(Mono.empty());

        pass(FurnaceState.UNKNOWN);
        pass(FurnaceState.UNKNOWN);
        pass(FurnaceState.IDLE);

        verify(repository).insert(new FurnaceStateChange(FurnaceState.UNKNOWN, START_LOCAL));
        verify(repository).insert(new FurnaceStateChange(FurnaceState.IDLE, START_LOCAL.plusMinutes(2)));
        verify(repository, times(2)).insert(any());
    }

    //a failed insert is tried again with the next pass, with the time of the read that first saw the state, after a new
    //read of the last row - and the pass completes
    @Test
    void should_complete_and_try_again_with_the_first_time_when_the_insert_fails() {
        when(repository.lastState()).thenReturn(Mono.just(FurnaceState.IDLE));
        when(repository.insert(any()))
            .thenReturn(Mono.error(new IllegalStateException("database down")))
            .thenReturn(Mono.empty());

        pass(FurnaceState.BURNING);
        pass(FurnaceState.BURNING);

        verify(repository, times(2)).insert(new FurnaceStateChange(FurnaceState.BURNING, START_LOCAL));
        verify(repository, times(2)).lastState();
    }

    @Test
    void should_complete_without_an_insert_when_the_last_row_cannot_be_read() {
        when(repository.lastState()).thenReturn(Mono.error(new IllegalStateException("database down")));

        pass(FurnaceState.IDLE);

        verify(repository, never()).insert(any());
    }

    //a database that hangs holds the pass for the bound alone
    @Test
    void should_give_up_a_hanging_insert_after_its_bound() {
        when(repository.lastState()).thenReturn(Mono.empty());
        when(repository.insert(any())).thenReturn(Mono.never());

        sut.observe(FurnaceState.IDLE);
        StepVerifier.withVirtualTime(sut::store)
            .thenAwait(FurnaceStateRecorder.LIMIT)
            .verifyComplete();
    }

    //the bound of the pass may cancel an insert that was carried out: the next pass reads the last row again instead of
    //inserting the same state a second time
    @Test
    void should_read_the_last_row_again_after_a_cancelled_store() {
        when(repository.lastState()).thenReturn(Mono.just(FurnaceState.IDLE), Mono.just(FurnaceState.BURNING));
        when(repository.insert(any())).thenReturn(Mono.never());

        sut.observe(FurnaceState.BURNING);
        //as the bound of the pass does: the insert is in flight when the pass is cancelled
        sut.store().subscribe().dispose();
        sut.store().as(StepVerifier::create).verifyComplete();

        verify(repository, times(1)).insert(any());
        verify(repository, times(2)).lastState();
    }

    //the pass is built once and subscribed again for every run: what is stored is read at subscription
    @Test
    void should_read_the_observed_state_at_subscription() {
        when(repository.lastState()).thenReturn(Mono.empty());
        when(repository.insert(any())).thenReturn(Mono.empty());
        final Mono<Void> store = sut.store();

        sut.observe(FurnaceState.IDLE);
        store.as(StepVerifier::create).verifyComplete();
        clock.advance(PASS);
        sut.observe(FurnaceState.BURNING);
        store.as(StepVerifier::create).verifyComplete();

        verify(repository).insert(new FurnaceStateChange(FurnaceState.IDLE, START_LOCAL));
        verify(repository).insert(new FurnaceStateChange(FurnaceState.BURNING, START_LOCAL.plusMinutes(1)));
    }

    private void pass(final FurnaceState state) {
        sut.observe(state);
        sut.store().as(StepVerifier::create).verifyComplete();
        clock.advance(PASS);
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
