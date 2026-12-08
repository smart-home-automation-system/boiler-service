package cloud.cholewa.boiler.api;

import cloud.cholewa.boiler.model.BoilerStatusReply;
import cloud.cholewa.boiler.model.DeviceStatusReply;
import cloud.cholewa.boiler.service.BoilerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.util.Map;

import static org.mockito.Mockito.when;

@WebFluxTest(BoilerController.class)
class BoilerControllerTest {

    @Autowired
    private WebTestClient webTestClient;

    @MockitoBean
    private BoilerService boilerService;

    @Test
    void should_return_200_when_status_found() {
        when(boilerService.getBoilerStatus()).thenReturn(Mono.just(BoilerStatusReply.builder().build()));

        webTestClient.get()
            .uri("/status")
            .exchange()
            .expectStatus().isOk();
    }

    //HAS-571: the contract of the dashboard - furnace.burning is a boolean, left out while not known and for the pumps
    @Test
    void should_show_burning_of_the_furnace_and_leave_it_out_for_the_pumps() {
        when(boilerService.getBoilerStatus()).thenReturn(Mono.just(BoilerStatusReply.builder()
            .furnace(DeviceStatusReply.builder().isWorking(true).burning(true).build())
            .pumps(Map.of("heating", DeviceStatusReply.builder().isWorking(true).build()))
            .build()));

        webTestClient.get()
            .uri("/status")
            .exchange()
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.furnace.burning").isEqualTo(true)
            .jsonPath("$.pumps.heating.burning").doesNotExist();
    }

    @Test
    void should_leave_burning_out_while_not_known() {
        when(boilerService.getBoilerStatus()).thenReturn(Mono.just(BoilerStatusReply.builder()
            .furnace(DeviceStatusReply.builder().isWorking(true).build())
            .build()));

        webTestClient.get()
            .uri("/status")
            .exchange()
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.furnace.burning").doesNotExist();
    }
}
