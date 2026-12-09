package cloud.cholewa.boiler.api;

import cloud.cholewa.boiler.history.FurnaceHistoryService;
import cloud.cholewa.boiler.infrastructure.error.ExceptionHandlerConfig;
import cloud.cholewa.boiler.infrastructure.error.InvalidPeriodException;
import cloud.cholewa.boiler.model.FurnaceDayReply;
import cloud.cholewa.boiler.model.FurnacePeriodReply;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;

import java.time.LocalDate;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

//HAS-574: GET /furnace/days and /furnace/history - the shape the dashboard reads (HAS-575) and a refused period with
//its code
@WebFluxTest(FurnaceHistoryController.class)
@Import(ExceptionHandlerConfig.class)
@ActiveProfiles("test")
class FurnaceHistoryControllerTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 9);

    @Autowired
    private WebTestClient webTestClient;

    @MockitoBean
    private FurnaceHistoryService historyService;

    @Test
    void should_answer_the_totals_of_the_days() {
        when(historyService.days(DAY.minusDays(1), DAY)).thenReturn(Flux.just(
            new FurnaceDayReply(DAY.minusDays(1), 412, 160, 3, 74),
            new FurnaceDayReply(DAY, 206, 81, 0, 38)));

        webTestClient.get().uri("/furnace/days?from=2026-12-08&to=2026-12-09")
            .exchange()
            .expectStatus().isOk()
            .expectBody().json("""
                [{"date": "2026-12-08", "enabledMinutes": 412, "burningMinutes": 160, "unknownMinutes": 3,
                  "burnerStarts": 74},
                 {"date": "2026-12-09", "enabledMinutes": 206, "burningMinutes": 81, "unknownMinutes": 0,
                  "burnerStarts": 38}]""", true);
    }

    @Test
    void should_answer_the_periods_of_the_timeline() {
        when(historyService.history(DAY, DAY)).thenReturn(Flux.just(
            new FurnacePeriodReply(DAY.atStartOfDay(), DAY.atTime(6, 33, 48), "idle"),
            new FurnacePeriodReply(DAY.atTime(6, 33, 48), DAY.atTime(6, 35, 49), "burning")));

        webTestClient.get().uri("/furnace/history?from=2026-12-09&to=2026-12-09")
            .exchange()
            .expectStatus().isOk()
            .expectBody().json("""
                [{"start": "2026-12-09T00:00:00", "end": "2026-12-09T06:33:48", "state": "idle"},
                 {"start": "2026-12-09T06:33:48", "end": "2026-12-09T06:35:49", "state": "burning"}]""", true);
    }

    @Test
    void should_answer_400_for_an_invalid_period() {
        when(historyService.history(DAY.minusDays(7), DAY))
            .thenReturn(Flux.error(new InvalidPeriodException("A period has at most 7 days")));

        webTestClient.get().uri("/furnace/history?from=2026-12-02&to=2026-12-09")
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody().jsonPath("$.errors[0].code").isEqualTo("INVALID_PERIOD");
    }

    //a date that is not a date, or no date, never reaches the service
    @Test
    void should_refuse_a_period_that_is_not_dates() {
        webTestClient.get().uri("/furnace/days?from=yesterday&to=2026-12-09")
            .exchange()
            .expectStatus().isBadRequest();
        webTestClient.get().uri("/furnace/history?from=2026-12-09")
            .exchange()
            .expectStatus().isBadRequest();
        verifyNoInteractions(historyService);
    }
}
