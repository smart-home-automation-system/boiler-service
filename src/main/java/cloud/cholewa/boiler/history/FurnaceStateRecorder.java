package cloud.cholewa.boiler.history;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicReference;

//The history of the furnace (HAS-573, epic HAS-570): FurnaceService tells it the state every status read of the Pro 4
//saw - unknown for a read that failed - and the control pass stores it as its last step. A row is inserted only when
//the state differs from the last stored one, so a new pod writes nothing while the furnace is as the table left it.
//The database never fails nor stalls the pass: the store is bounded and swallows every error, and a state that could
//not be stored is tried again with the next pass, with the time of the read that first saw it. Only the latest state
//is kept: a change seen and changed back while the database is down is lost (accepted - the history is for charts)
@Slf4j
@Service
@RequiredArgsConstructor
public class FurnaceStateRecorder {

    //a read of the last row and one insert, each a round trip; well below the bound of the pass (StatusCron.LIMIT)
    static final Duration LIMIT = Duration.ofSeconds(10);

    private final FurnaceStateRepository repository;
    private final Clock clock;

    //the latest state a read saw, with the time it was first seen
    private final AtomicReference<FurnaceStateChange> observed = new AtomicReference<>();
    //the state of the last row as this pod knows it; null - not known, read from the table
    private final AtomicReference<FurnaceState> stored = new AtomicReference<>();

    //the same state seen again keeps the time it was first seen
    public void observe(final FurnaceState state) {
        observed.updateAndGet(current -> current != null && current.state() == state
            ? current
            : new FurnaceStateChange(state, LocalDateTime.now(clock)));
    }

    //deferred: the reactive pass is built once and subscribed again for every run
    public Mono<Void> store() {
        return Mono.fromSupplier(observed::get)
            .filterWhen(this::changed)
            .flatMap(this::insert)
            .timeout(LIMIT)
            .onErrorResume(this::notStored)
            //the bound of the pass may cancel an insert that was carried out: the next pass reads the last row again
            .doOnCancel(this::forgetStored);
    }

    private void forgetStored() {
        stored.set(null);
    }

    private Mono<Boolean> changed(final FurnaceStateChange change) {
        return lastStored()
            .map(last -> last != change.state())
            .defaultIfEmpty(true);
    }

    private Mono<FurnaceState> lastStored() {
        return Mono.fromSupplier(stored::get)
            //deferred: the last row is read only while this pod does not know it
            .switchIfEmpty(Mono.defer(this::readLastStored));
    }

    private Mono<FurnaceState> readLastStored() {
        return repository.lastState()
            .doOnNext(stored::set);
    }

    private Mono<Void> insert(final FurnaceStateChange change) {
        return repository.insert(change)
            .doOnSuccess(done -> stored(change));
    }

    private void stored(final FurnaceStateChange change) {
        stored.set(change.state());
        log.info("Stored the state of the furnace: {} since {}", change.state().value(), change.changedAt());
    }

    //an insert cut by the bound may have been carried out: the next pass reads the last row again before it compares
    private Mono<Void> notStored(final Throwable throwable) {
        forgetStored();
        log.warn("The state of the furnace was not stored in this pass: {}", throwable.toString());
        return Mono.empty();
    }
}
