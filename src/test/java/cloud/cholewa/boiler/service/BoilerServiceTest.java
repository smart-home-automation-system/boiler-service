package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.history.FurnaceStateRecorder;
import cloud.cholewa.boiler.infrastructure.error.BoilerException;
import cloud.cholewa.boiler.mapper.BoilerStatusMapper;
import cloud.cholewa.boiler.model.BoilerStatusReply;
import cloud.cholewa.home.model.SystemActiveReply;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.test.publisher.PublisherProbe;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BoilerServiceTest {

    private static final SystemActiveReply ACTIVE = SystemActiveReply.builder().active(true).build();

    @Mock
    private BoilerStatusMapper boilerStatusMapper;
    @Mock
    private WaterPumpService waterPumpService;
    @Mock
    private HeatingPumpService heatingPumpService;
    @Mock
    private FurnaceService furnaceService;
    @Mock
    private PowerGuardService powerGuardService;
    @Mock
    private FurnaceStateRecorder furnaceStateRecorder;

    @InjectMocks
    private BoilerService sut;

    //the history of the furnace is stored in every pass (HAS-573); the read of the status needs none
    @BeforeEach
    void storeNothing() {
        lenient().when(furnaceStateRecorder.store()).thenReturn(Mono.empty());
    }

    @Test
    void should_return_boiler_status() {
        when(boilerStatusMapper.toBoilerStatusReply(any())).thenReturn(BoilerStatusReply.builder().build());

        sut.getBoilerStatus()
            .as(StepVerifier::create)
            .assertNext(reply ->
                assertThat(reply).isInstanceOf(BoilerStatusReply.class))
            .verifyComplete();
    }

    //the power guard is read after the three devices (HAS-558) and the state of the furnace stored last (HAS-573): neither
    //can delay nor cancel the devices
    @Test
    void should_control_devices_in_order_and_read_the_power_guard_and_store_the_furnace_state_last() {
        List<String> controlled = new ArrayList<>();
        when(waterPumpService.controlPump(any())).thenReturn(Mono.fromRunnable(() -> controlled.add("water")));
        when(heatingPumpService.controlPump(any())).thenReturn(Mono.fromRunnable(() -> controlled.add("heating")));
        when(furnaceService.controlFurnace()).thenReturn(Mono.fromRunnable(() -> controlled.add("furnace")));
        when(powerGuardService.readPowerGuard()).thenReturn(Mono.fromRunnable(() -> controlled.add("guard")));
        when(furnaceStateRecorder.store()).thenReturn(Mono.fromRunnable(() -> controlled.add("history")));

        sut.controlBoilerDevices(ACTIVE, ACTIVE)
            .as(StepVerifier::create)
            .verifyComplete();

        assertThat(controlled).containsExactly("water", "heating", "furnace", "guard", "history");
    }

    //HAS-573: the state of the furnace is stored also when the furnace failed - the read that failed is the unknown
    @Test
    void should_store_the_furnace_state_when_the_furnace_fails() {
        final PublisherProbe<Void> history = PublisherProbe.empty();
        when(waterPumpService.controlPump(any())).thenReturn(Mono.empty());
        when(heatingPumpService.controlPump(any())).thenReturn(Mono.empty());
        when(furnaceService.controlFurnace()).thenReturn(Mono.error(new BoilerException("furnace down")));
        when(powerGuardService.readPowerGuard()).thenReturn(Mono.empty());
        when(furnaceStateRecorder.store()).thenReturn(history.mono());

        sut.controlBoilerDevices(ACTIVE, ACTIVE)
            .as(StepVerifier::create)
            .verifyComplete();

        history.assertWasSubscribed();
    }

    //HAS-573: should the store ever signal an error, the pass completes all the same
    @Test
    void should_complete_when_storing_the_furnace_state_fails() {
        List<String> controlled = new ArrayList<>();
        when(waterPumpService.controlPump(any())).thenReturn(Mono.fromRunnable(() -> controlled.add("water")));
        when(heatingPumpService.controlPump(any())).thenReturn(Mono.fromRunnable(() -> controlled.add("heating")));
        when(furnaceService.controlFurnace()).thenReturn(Mono.fromRunnable(() -> controlled.add("furnace")));
        when(powerGuardService.readPowerGuard()).thenReturn(Mono.fromRunnable(() -> controlled.add("guard")));
        when(furnaceStateRecorder.store()).thenReturn(Mono.error(new IllegalStateException("database down")));

        sut.controlBoilerDevices(ACTIVE, ACTIVE)
            .as(StepVerifier::create)
            .verifyComplete();

        assertThat(controlled).containsExactly("water", "heating", "furnace", "guard");
    }

    @Test
    void should_control_furnace_when_water_pump_fails() {
        List<String> controlled = new ArrayList<>();
        when(waterPumpService.controlPump(any())).thenReturn(Mono.error(new BoilerException("water pump down")));
        when(heatingPumpService.controlPump(any())).thenReturn(Mono.fromRunnable(() -> controlled.add("heating")));
        when(furnaceService.controlFurnace()).thenReturn(Mono.fromRunnable(() -> controlled.add("furnace")));
        when(powerGuardService.readPowerGuard()).thenReturn(Mono.empty());

        sut.controlBoilerDevices(ACTIVE, ACTIVE)
            .as(StepVerifier::create)
            .verifyComplete();

        assertThat(controlled).containsExactly("heating", "furnace");
    }

    @Test
    void should_control_furnace_when_heating_pump_fails() {
        List<String> controlled = new ArrayList<>();
        when(waterPumpService.controlPump(any())).thenReturn(Mono.fromRunnable(() -> controlled.add("water")));
        when(heatingPumpService.controlPump(any())).thenReturn(Mono.error(new BoilerException("heating pump down")));
        when(furnaceService.controlFurnace()).thenReturn(Mono.fromRunnable(() -> controlled.add("furnace")));
        when(powerGuardService.readPowerGuard()).thenReturn(Mono.empty());

        sut.controlBoilerDevices(ACTIVE, ACTIVE)
            .as(StepVerifier::create)
            .verifyComplete();

        assertThat(controlled).containsExactly("water", "furnace");
    }

    @Test
    void should_complete_when_furnace_fails() {
        final PublisherProbe<Void> guard = PublisherProbe.empty();
        when(waterPumpService.controlPump(any())).thenReturn(Mono.empty());
        when(heatingPumpService.controlPump(any())).thenReturn(Mono.empty());
        when(furnaceService.controlFurnace()).thenReturn(Mono.error(new BoilerException("furnace down")));
        when(powerGuardService.readPowerGuard()).thenReturn(guard.mono());

        sut.controlBoilerDevices(ACTIVE, ACTIVE)
            .as(StepVerifier::create)
            .verifyComplete();

        //the guard is read in every pass, also when the furnace failed
        guard.assertWasSubscribed();
    }

    //HAS-558: a failing guard read never skips the furnace or the pumps, and never fails the pass
    @Test
    void should_control_the_pumps_and_the_furnace_and_complete_when_the_power_guard_fails() {
        List<String> controlled = new ArrayList<>();
        when(waterPumpService.controlPump(any())).thenReturn(Mono.fromRunnable(() -> controlled.add("water")));
        when(heatingPumpService.controlPump(any())).thenReturn(Mono.fromRunnable(() -> controlled.add("heating")));
        when(furnaceService.controlFurnace()).thenReturn(Mono.fromRunnable(() -> controlled.add("furnace")));
        when(powerGuardService.readPowerGuard())
            .thenReturn(Mono.error(new BoilerException("Error fetching power guard status")));

        sut.controlBoilerDevices(ACTIVE, ACTIVE)
            .as(StepVerifier::create)
            .verifyComplete();

        assertThat(controlled).containsExactly("water", "heating", "furnace");
    }
}
