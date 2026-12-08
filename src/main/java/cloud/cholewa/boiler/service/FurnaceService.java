package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.client.ShellyClient;
import cloud.cholewa.boiler.config.BoilerConfig;
import cloud.cholewa.boiler.config.FurnaceProperties;
import cloud.cholewa.boiler.history.FurnaceState;
import cloud.cholewa.boiler.history.FurnaceStateRecorder;
import cloud.cholewa.boiler.model.DeviceStatus;
import cloud.cholewa.boiler.model.LastMessage;
import cloud.cholewa.shelly.model.Relay;
import cloud.cholewa.shelly.model.SwitchStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Slf4j
@Service
@RequiredArgsConstructor
public class FurnaceService {

    private final BoilerConfig boilerConfig;
    private final ShellyClient shellyClient;
    private final FurnaceProperties furnaceProperties;
    private final FurnaceStateRecorder furnaceStateRecorder;

    public Mono<Void> controlFurnace() {
        return updateFurnaceStatus()
            .then(setFurnaceState());
    }

    private Mono<Void> updateFurnaceStatus() {
        return Mono.fromCallable(this::getLastMessage)
            .filter(this::notUpdatedWithinLastMinute)
            .doOnNext(lastMessage -> log.info("Querying furnace status"))
            .flatMap(lastMessage -> shellyClient.getFurnaceStatus())
            //HAS-573: a read that failed is a furnace whose state is not known - a hang is never counted as burning
            //or as idle; the error goes on to the skip of the pass
            .doOnError(throwable -> furnaceStateRecorder.observe(FurnaceState.UNKNOWN))
            .doOnNext(this::updateFurnaceConfig)
            .then();
    }

    private LastMessage getLastMessage() {
        LastMessage lastMessage = new LastMessage("No status update available");
        lastMessage.setTimestamp(LocalDateTime.MIN);

        return boilerConfig.getFurnace().getLastMessage() == null
            ? lastMessage
            : boilerConfig.getFurnace().getLastMessage();
    }

    private boolean notUpdatedWithinLastMinute(final LastMessage lastMessage) {
        return lastMessage.getTimestamp().isBefore(LocalDateTime.now(ZoneId.systemDefault()).minusMinutes(1));
    }

    private void updateFurnaceConfig(final SwitchStatus response) {
        boilerConfig.getFurnace().setWorking(Boolean.TRUE.equals(response.getOutput()));
        updateBurning(response);
        boilerConfig.getFurnace().setLastMessage(new LastMessage("Furnace status updated"));
        //HAS-573: the history is told what a read saw, never what a command asked for
        furnaceStateRecorder.observe(FurnaceState.of(boilerConfig.getFurnace()));
    }

    //HAS-571: output 0 is the enable input of the furnace, not its supply - on asks it to work and the furnace
    //decides itself whether to fire; about 12 W is the burner on, about 1.5 W the furnace enabled and idle
    private void updateBurning(final SwitchStatus response) {
        final DeviceStatus furnace = boilerConfig.getFurnace();
        if (!Boolean.TRUE.equals(response.getOutput())) {
            furnace.setBurning(false);
        } else if (response.getApower() == null) {
            furnace.setBurning(null);
        } else {
            furnace.setBurning(response.getApower() >= furnaceProperties.burningFrom());
        }
    }

    //after a command the power is not read yet: an output switched off cannot burn, one switched on is not known
    //until the next status read
    private void updateBurningAfterCommand(final Relay relay) {
        boilerConfig.getFurnace().setBurning(Boolean.TRUE.equals(relay.getIson()) ? null : Boolean.FALSE);
    }

    private Mono<Void> setFurnaceState() {
        return Mono.defer(() ->
            boilerConfig.getHeating().isWorking() || boilerConfig.getWater().isWorking()
                ? enableFurnace()
                : disableFurnace()
        );
    }

    private Mono<Void> enableFurnace() {
        return Mono.just(boilerConfig.getFurnace().isWorking())
            .filter(working -> !working)
            .flatMap(working -> shellyClient.controlFurnace(true))
            .doOnNext(relay -> {
                log.info("Enabling furnace");
                boilerConfig.getFurnace().setWorking(Boolean.TRUE.equals(relay.getIson()));
                updateBurningAfterCommand(relay);
                boilerConfig.getFurnace().setLastMessage(new LastMessage("Furnace state changed to: " + relay.getIson()));
            })
            .switchIfEmpty(Mono.fromRunnable(() -> log.info("Furnace is already enabled")))
            .then();
    }

    private Mono<Void> disableFurnace() {
        return Mono.just(boilerConfig.getFurnace().isWorking())
            .filter(working -> working)
            .flatMap(working -> shellyClient.controlFurnace(false))
            .doOnNext(relay -> {
                log.info("Disabling furnace");
                boilerConfig.getFurnace().setWorking(Boolean.TRUE.equals(relay.getIson()));
                updateBurningAfterCommand(relay);
                boilerConfig.getFurnace().setLastMessage(new LastMessage("Furnace state changed to: " + relay.getIson()));
            })
            .switchIfEmpty(Mono.fromRunnable(() -> log.info("Furnace is already disabled")))
            .then();
    }
}
