package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.client.ShellyClient;
import cloud.cholewa.boiler.config.BoilerConfig;
import cloud.cholewa.boiler.model.LastMessage;
import cloud.cholewa.shelly.model.SwitchStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Reads the power guard of the boiler room in every control pass (HAS-558) - a read only, the guard is never
 * switched here. The state is written from the answer of the guard alone; a failed read leaves the last one,
 * with its time, and the monitor of the guard hears of it from the client.
 */
@Service
@RequiredArgsConstructor
public class PowerGuardService {

    private final BoilerConfig boilerConfig;
    private final ShellyClient shellyClient;

    public Mono<Void> readPowerGuard() {
        return shellyClient.getPowerGuardStatus()
            .doOnNext(this::updatePowerGuard)
            .then();
    }

    private void updatePowerGuard(final SwitchStatus status) {
        boilerConfig.getPowerGuard().setWorking(Boolean.TRUE.equals(status.getOutput()));
        boilerConfig.getPowerGuard().setLastMessage(new LastMessage("Power guard status read"));
    }
}
