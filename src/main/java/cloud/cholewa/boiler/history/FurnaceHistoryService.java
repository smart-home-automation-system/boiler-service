package cloud.cholewa.boiler.history;

import cloud.cholewa.boiler.model.FurnaceDayReply;
import cloud.cholewa.boiler.model.FurnacePeriodReply;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;

//The reads of the history of the furnace (HAS-574, epic HAS-570) for the charts of the dashboard (HAS-575): the totals
//of the days and the periods of a timeline, both counted straight from the stored rows - every period of burning a start
//of the burner (owner, 2026-12-09: the short cycles are real, about 2 min burning and 3 min idle while the house heats).
//"Now" comes from the clock of the service, in the zone of the house
@Service
@RequiredArgsConstructor
public class FurnaceHistoryService {

    private final FurnaceHistoryRepository repository;
    private final Clock clock;

    //every day of the period the history reaches, from and to included, at most 92 days
    public Flux<FurnaceDayReply> days(final LocalDate from, final LocalDate to) {
        return Mono.fromCallable(() -> FurnacePeriod.ofDays(from, to))
            .flatMapMany(this::daysOf);
    }

    //the periods of the period, from and to included, at most 7 days
    public Flux<FurnacePeriodReply> history(final LocalDate from, final LocalDate to) {
        return Mono.fromCallable(() -> FurnacePeriod.ofHistory(from, to))
            .flatMapMany(this::historyOf);
    }

    private Flux<FurnaceDayReply> daysOf(final FurnacePeriod period) {
        return repository.days(period, LocalDateTime.now(clock), clock.getZone());
    }

    private Flux<FurnacePeriodReply> historyOf(final FurnacePeriod period) {
        return repository.history(period, LocalDateTime.now(clock));
    }
}
