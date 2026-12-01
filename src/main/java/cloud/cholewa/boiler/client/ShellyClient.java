package cloud.cholewa.boiler.client;

import cloud.cholewa.boiler.config.ShellyConfig;
import cloud.cholewa.boiler.infrastructure.error.BoilerException;
import cloud.cholewa.shelly.model.Relay;
import cloud.cholewa.shelly.model.ShellyPro4StatusResponse;
import cloud.cholewa.shelly.model.SwitchStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.function.Predicate;

import static cloud.cholewa.boiler.model.BoilerDeviceType.FURNACE;
import static cloud.cholewa.boiler.model.BoilerDeviceType.HEATING;
import static cloud.cholewa.boiler.model.BoilerDeviceType.HOT_WATER;

@Slf4j
@Component
public class ShellyClient {

    //the one field each answer is read for. JSON of any other shape decodes all the same, into
    //an object of nulls - "{}" from a portal or another device on the address - and would pass
    //for a relay that is off
    private static final Predicate<ShellyPro4StatusResponse> HAS_OUTPUT = status -> status.getOutput() != null;
    private static final Predicate<Relay> HAS_STATE = relay -> relay.getIson() != null;
    private static final Predicate<SwitchStatus> GUARD_HAS_OUTPUT = status -> status.getOutput() != null;

    private final ShellyConfig shellyConfig;
    private final WebClient shellyWebClient;
    //the calls of the Pro 4 and those of its power guard are heard apart: two devices, two monitors
    private final ShellyCallListener callListener;
    private final ShellyCallListener guardListener;
    //HAS-559: the rule that decides a cut of the power of the Pro 4 hears every call of the Pro 4 as well
    private final ShellyCallListener cutListener;

    public ShellyClient(
        final ShellyConfig shellyConfig,
        final WebClient shellyWebClient,
        @Qualifier("shellyAvailabilityMonitor") final ShellyCallListener callListener,
        @Qualifier("powerGuardAvailabilityMonitor") final ShellyCallListener guardListener,
        @Qualifier("powerCutRule") final ShellyCallListener cutListener
    ) {
        this.shellyConfig = shellyConfig;
        this.shellyWebClient = shellyWebClient;
        this.callListener = callListener;
        this.guardListener = guardListener;
        this.cutListener = cutListener;
    }

    //HAS-558: only ever a read - the guard is never switched here. The same WebClient and timeouts as the Pro 4
    public Mono<SwitchStatus> getPowerGuardStatus() {
        return shellyWebClient
            .get()
            .uri(uriBuilder -> shellyConfig.getGuardStatusUriBuilder(uriBuilder).build())
            .retrieve()
            .bodyToMono(SwitchStatus.class)
            .transform(call -> watched(
                call,
                List.of(guardListener),
                ShellyCall.STATUS,
                GUARD_HAS_OUTPUT,
                "Error fetching power guard status"
            ));
    }

    public Mono<ShellyPro4StatusResponse> getWaterPumpStatus() {
        return shellyWebClient
            .get()
            .uri(uriBuilder -> shellyConfig.getStatusUriBuilder(uriBuilder, HOT_WATER).build())
            .retrieve()
            .bodyToMono(ShellyPro4StatusResponse.class)
            .transform(call -> watched(call, ShellyCall.STATUS, HAS_OUTPUT, "Error fetching water pump status"));
    }

    public Mono<Relay> controlWaterPump(final boolean enable) {
        return shellyWebClient
            .get()
            .uri(uriBuilder -> shellyConfig.getControlUriBuilder(uriBuilder, HOT_WATER)
                .queryParam("turn", enable ? "on" : "off")
                .build())
            .retrieve()
            .bodyToMono(Relay.class)
            .transform(call -> watched(call, ShellyCall.COMMAND, HAS_STATE, "Error controlling water pump"));
    }

    public Mono<ShellyPro4StatusResponse> getHeatingPumpStatus() {
        return shellyWebClient
            .get()
            .uri(uriBuilder -> shellyConfig.getStatusUriBuilder(uriBuilder, HEATING).build())
            .retrieve()
            .bodyToMono(ShellyPro4StatusResponse.class)
            .transform(call -> watched(call, ShellyCall.STATUS, HAS_OUTPUT, "Error fetching heating pump status"));
    }

    public Mono<Relay> controlHeatingPump(final boolean enable) {
        return shellyWebClient
            .get()
            .uri(uriBuilder -> shellyConfig.getControlUriBuilder(uriBuilder, HEATING)
                .queryParam("turn", enable ? "on" : "off")
                .build())
            .retrieve()
            .bodyToMono(Relay.class)
            .transform(call -> watched(call, ShellyCall.COMMAND, HAS_STATE, "Error controlling heating pump"));
    }

    public Mono<ShellyPro4StatusResponse> getFurnaceStatus() {
        return shellyWebClient
            .get()
            .uri(uriBuilder -> shellyConfig.getStatusUriBuilder(uriBuilder, FURNACE).build())
            .retrieve()
            .bodyToMono(ShellyPro4StatusResponse.class)
            .transform(call -> watched(call, ShellyCall.STATUS, HAS_OUTPUT, "Error fetching furnace status"));
    }

    public Mono<Relay> controlFurnace(final boolean enable) {
        return shellyWebClient
            .get()
            .uri(uriBuilder -> shellyConfig.getControlUriBuilder(uriBuilder, FURNACE)
                .queryParam("turn", enable ? "on" : "off")
                .build())
            .retrieve()
            .bodyToMono(Relay.class)
            .transform(call -> watched(call, ShellyCall.COMMAND, HAS_STATE, "Error controlling furnace"));
    }

    //what every call to the device has in common: its listeners hear how it ended - silent or answered
    //(HAS-559) - and which kind of call it was, and a failure leaves as a BoilerException with a fixed
    //text, the cause staying in the log
    private <T> Mono<T> watched(
        final Mono<T> call,
        final ShellyCall kind,
        final Predicate<T> isAnswer,
        final String failure
    ) {
        return watched(call, List.of(callListener, cutListener), kind, isAnswer, failure);
    }

    private <T> Mono<T> watched(
        final Mono<T> call,
        final List<ShellyCallListener> listeners,
        final ShellyCall kind,
        final Predicate<T> isAnswer,
        final String failure
    ) {
        return call
            .filter(isAnswer)
            //a 2xx without a body completes without a value, and so does one filtered out above:
            //neither an answer nor an error, so nobody would ever hear that the device stopped
            //saying anything of use
            .switchIfEmpty(Mono.error(() -> new IllegalStateException("Not the answer of a Shelly")))
            .doOnNext(answer -> listeners.forEach(listener -> listener.recordAnswer(kind)))
            .doOnError(throwable -> {
                log.error(failure, throwable);
                final CallFailure callFailure = CallFailure.of(throwable);
                listeners.forEach(listener -> listener.recordFailure(kind, callFailure));
            })
            .onErrorMap(throwable -> new BoilerException(failure));
    }
}
