package cloud.cholewa.boiler.api;

import cloud.cholewa.boiler.history.FurnaceHistoryService;
import cloud.cholewa.boiler.model.FurnaceDayReply;
import cloud.cholewa.boiler.model.FurnacePeriodReply;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.time.LocalDate;

//The history of the furnace (HAS-574) for the charts of the dashboard (HAS-575): the totals of the days and the periods
//of a timeline. The days are dates of the house (yyyy-MM-dd), from and to both included - at most 92 days for the days,
//7 for the history; 400 INVALID_PERIOD otherwise. Routed by the gateway as /home/boiler/**
@RestController
@RequestMapping("/furnace")
@RequiredArgsConstructor
public class FurnaceHistoryController {

    private final FurnaceHistoryService historyService;

    @GetMapping("/days")
    public Flux<FurnaceDayReply> days(
        @RequestParam @DateTimeFormat(iso = ISO.DATE) final LocalDate from,
        @RequestParam @DateTimeFormat(iso = ISO.DATE) final LocalDate to
    ) {
        return historyService.days(from, to);
    }

    @GetMapping("/history")
    public Flux<FurnacePeriodReply> history(
        @RequestParam @DateTimeFormat(iso = ISO.DATE) final LocalDate from,
        @RequestParam @DateTimeFormat(iso = ISO.DATE) final LocalDate to
    ) {
        return historyService.history(from, to);
    }
}
