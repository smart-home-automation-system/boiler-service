package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.client.ShellyClient;
import cloud.cholewa.boiler.config.BoilerConfig;
import cloud.cholewa.boiler.config.FurnaceProperties;
import cloud.cholewa.boiler.history.FurnaceState;
import cloud.cholewa.boiler.history.FurnaceStateRecorder;
import cloud.cholewa.boiler.model.LastMessage;
import cloud.cholewa.shelly.model.Relay;
import cloud.cholewa.shelly.model.SwitchStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.LocalDateTime;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FurnaceServiceTest {

    @Spy
    private BoilerConfig boilerConfig;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private ShellyClient shellyClient;
    @Mock
    private FurnaceStateRecorder furnaceStateRecorder;

    private FurnaceService sut;

    @BeforeEach
    void setUp() {
        sut = new FurnaceService(boilerConfig, shellyClient, new FurnaceProperties(8), furnaceStateRecorder);
    }

    @Test
    void should_control_furnace_when_last_message_is_null() {
        boilerConfig.getFurnace().setLastMessage(null);

        when(shellyClient.getFurnaceStatus())
            .thenReturn(Mono.just(SwitchStatus.builder().output(true).build()));

        when(shellyClient.controlFurnace(anyBoolean()))
            .thenReturn(Mono.just(Relay.builder().ison(true).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, times(1)).getFurnaceStatus();
        verify(shellyClient, times(1)).controlFurnace(false);

        verifyNoMoreInteractions(shellyClient);
    }

    @Test
    void should_not_fetch_status_and_enable_furnace_when_heating_pum_working() {
        boilerConfig.getHeating().setWorking(true);
        boilerConfig.getFurnace().setLastMessage(newMessage());
        boilerConfig.getFurnace().setWorking(false);

        when(shellyClient.controlFurnace(true))
            .thenReturn(Mono.just(Relay.builder().ison(true).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, never()).getFurnaceStatus();
        verify(shellyClient, times(1)).controlFurnace(true);

        verifyNoMoreInteractions(shellyClient);

        assertThat(boilerConfig.getFurnace().isWorking()).isTrue();
    }

    @Test
    void should_not_fetch_status_and_enable_furnace_when_water_pum_working() {
        boilerConfig.getFurnace().setLastMessage(newMessage());
        boilerConfig.getFurnace().setWorking(false);
        boilerConfig.getWater().setWorking(true);

        when(shellyClient.controlFurnace(true))
            .thenReturn(Mono.just(Relay.builder().ison(true).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, never()).getFurnaceStatus();
        verify(shellyClient, times(1)).controlFurnace(true);

        verifyNoMoreInteractions(shellyClient);

        assertThat(boilerConfig.getFurnace().isWorking()).isTrue();
    }

    @Test
    void should_fetch_status_and_enable_furnace_when_heating_pum_working() {
        boilerConfig.getFurnace().setLastMessage(oldMessage());
        boilerConfig.getFurnace().setWorking(false);
        boilerConfig.getHeating().setWorking(true);

        when(shellyClient.getFurnaceStatus())
            .thenReturn(Mono.just(SwitchStatus.builder().output(false).build()));

        when(shellyClient.controlFurnace(true))
            .thenReturn(Mono.just(Relay.builder().ison(true).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, times(1)).getFurnaceStatus();
        verify(shellyClient, times(1)).controlFurnace(true);

        verifyNoMoreInteractions(shellyClient);

        assertThat(boilerConfig.getFurnace().isWorking()).isTrue();
    }

    @Test
    void should_fetch_status_and_enable_furnace_when_water_pum_working() {
        boilerConfig.getFurnace().setLastMessage(oldMessage());
        boilerConfig.getFurnace().setWorking(false);
        boilerConfig.getWater().setWorking(true);

        when(shellyClient.getFurnaceStatus())
            .thenReturn(Mono.just(SwitchStatus.builder().output(false).build()));

        when(shellyClient.controlFurnace(true))
            .thenReturn(Mono.just(Relay.builder().ison(true).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, times(1)).getFurnaceStatus();
        verify(shellyClient, times(1)).controlFurnace(true);

        verifyNoMoreInteractions(shellyClient);

        assertThat(boilerConfig.getFurnace().isWorking()).isTrue();
    }

    @Test
    void should_not_fetch_status_and_disable_furnace_when_no_pum_working() {
        boilerConfig.getFurnace().setLastMessage(newMessage());
        boilerConfig.getFurnace().setWorking(true);

        when(shellyClient.controlFurnace(false))
            .thenReturn(Mono.just(Relay.builder().ison(false).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, never()).getFurnaceStatus();
        verify(shellyClient, times(1)).controlFurnace(false);

        verifyNoMoreInteractions(shellyClient);

        assertThat(boilerConfig.getFurnace().isWorking()).isFalse();
    }

    @Test
    void should_fetch_status_and_disable_furnace_when_no_pum_working() {
        boilerConfig.getFurnace().setLastMessage(oldMessage());
        boilerConfig.getFurnace().setWorking(true);

        when(shellyClient.getFurnaceStatus())
            .thenReturn(Mono.just(SwitchStatus.builder().output(true).build()));

        when(shellyClient.controlFurnace(false))
            .thenReturn(Mono.just(Relay.builder().ison(false).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, times(1)).getFurnaceStatus();
        verify(shellyClient, times(1)).controlFurnace(false);

        verifyNoMoreInteractions(shellyClient);

        assertThat(boilerConfig.getFurnace().isWorking()).isFalse();
    }

    @Test
    void should_not_fetch_status_and_not_control_furnace_when_any_pum_working_and_furnace_is_active() {
        boilerConfig.getFurnace().setLastMessage(newMessage());
        boilerConfig.getFurnace().setWorking(true);
        boilerConfig.getHeating().setWorking(true);

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, never()).getFurnaceStatus();
        verify(shellyClient, never()).controlFurnace(anyBoolean());

        verifyNoMoreInteractions(shellyClient);

        assertThat(boilerConfig.getFurnace().isWorking()).isTrue();
    }

    @Test
    void should_fetch_status_and_not_control_furnace_when_no_pum_working_and_furnace_is_inactive() {
        boilerConfig.getFurnace().setLastMessage(oldMessage());

        when(shellyClient.getFurnaceStatus())
            .thenReturn(Mono.just(SwitchStatus.builder().output(false).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, times(1)).getFurnaceStatus();
        verify(shellyClient, never()).controlFurnace(anyBoolean());

        verifyNoMoreInteractions(shellyClient);

        assertThat(boilerConfig.getFurnace().isWorking()).isFalse();
    }

    @Test
    void should_throw_exception_when_fetch_status_fail() {
        boilerConfig.getFurnace().setLastMessage(oldMessage());
        boilerConfig.getFurnace().setWorking(true);

        when(shellyClient.getFurnaceStatus())
            .thenReturn(Mono.error(new RuntimeException("Test exception")));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyError();

        verify(shellyClient, times(1)).getFurnaceStatus();
        verify(shellyClient, never()).controlFurnace(anyBoolean());
        //HAS-573: a silent Pro 4 is never counted as burning or as idle
        verify(furnaceStateRecorder).observe(FurnaceState.UNKNOWN);

        verifyNoMoreInteractions(shellyClient);

        assertThat(boilerConfig.getFurnace().isWorking()).isTrue();
    }

    @Test
    void should_throw_exception_when_control_furnace_fail() {
        boilerConfig.getFurnace().setLastMessage(newMessage());
        boilerConfig.getFurnace().setWorking(true);

        when(shellyClient.controlFurnace(false))
            .thenReturn(Mono.error(new RuntimeException("Test exception")));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyError();

        verify(shellyClient, never()).getFurnaceStatus();
        verify(shellyClient, times(1)).controlFurnace(anyBoolean());

        verifyNoMoreInteractions(shellyClient);
        verify(furnaceStateRecorder, never()).observe(any());

        assertThat(boilerConfig.getFurnace().isWorking()).isTrue();
    }

    //HAS-571: about 12 W is the burner on, about 1.5 W the furnace enabled and idle; the threshold is 8 W
    //HAS-573: the history is told the state of the read
    @ParameterizedTest(name = "{0} W is burning: {1}")
    @CsvSource({
        "12.3, true, BURNING",
        "8.0, true, BURNING",
        "7.9, false, IDLE",
        "1.5, false, IDLE",
        "0.0, false, IDLE"
    })
    void should_tell_burning_from_the_power_of_the_enabled_output(
        final double power,
        final boolean burning,
        final FurnaceState state
    ) {
        boilerConfig.getFurnace().setLastMessage(oldMessage());
        boilerConfig.getHeating().setWorking(true);

        when(shellyClient.getFurnaceStatus())
            .thenReturn(Mono.just(SwitchStatus.builder().output(true).apower(power).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, never()).controlFurnace(anyBoolean());
        assertThat(boilerConfig.getFurnace().isWorking()).isTrue();
        assertThat(boilerConfig.getFurnace().getBurning()).isEqualTo(burning);
        verify(furnaceStateRecorder).observe(state);
    }

    @Test
    void should_read_not_burning_when_the_output_is_off() {
        boilerConfig.getFurnace().setLastMessage(oldMessage());
        boilerConfig.getFurnace().setBurning(true);

        when(shellyClient.getFurnaceStatus())
            .thenReturn(Mono.just(SwitchStatus.builder().output(false).apower(0.0).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        assertThat(boilerConfig.getFurnace().getBurning()).isFalse();
        verify(furnaceStateRecorder).observe(FurnaceState.OFF);
    }

    @Test
    void should_not_know_burning_when_the_enabled_output_sends_no_power() {
        boilerConfig.getFurnace().setLastMessage(oldMessage());
        boilerConfig.getFurnace().setBurning(true);
        boilerConfig.getHeating().setWorking(true);

        when(shellyClient.getFurnaceStatus())
            .thenReturn(Mono.just(SwitchStatus.builder().output(true).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        assertThat(boilerConfig.getFurnace().getBurning()).isNull();
        verify(furnaceStateRecorder).observe(FurnaceState.UNKNOWN);
    }

    @Test
    void should_not_know_burning_before_the_first_read() {
        assertThat(new BoilerConfig().getFurnace().getBurning()).isNull();
    }

    @Test
    void should_not_know_burning_after_a_switch_on_until_the_next_read() {
        boilerConfig.getFurnace().setLastMessage(newMessage());
        boilerConfig.getFurnace().setWorking(false);
        boilerConfig.getFurnace().setBurning(false);
        boilerConfig.getHeating().setWorking(true);

        when(shellyClient.controlFurnace(true))
            .thenReturn(Mono.just(Relay.builder().ison(true).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, never()).getFurnaceStatus();
        assertThat(boilerConfig.getFurnace().getBurning()).isNull();
        //HAS-573: the history is told what a read saw, never what a command asked for
        verify(furnaceStateRecorder, never()).observe(any());
    }

    @Test
    void should_read_not_burning_after_a_switch_off() {
        boilerConfig.getFurnace().setLastMessage(newMessage());
        boilerConfig.getFurnace().setWorking(true);
        boilerConfig.getFurnace().setBurning(true);

        when(shellyClient.controlFurnace(false))
            .thenReturn(Mono.just(Relay.builder().ison(false).build()));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(shellyClient, never()).getFurnaceStatus();
        assertThat(boilerConfig.getFurnace().getBurning()).isFalse();
        verify(furnaceStateRecorder, never()).observe(any());
    }

    //a failed command leaves the last state with it: written from an answer of the device alone
    @Test
    void should_keep_burning_when_the_command_fails() {
        boilerConfig.getFurnace().setLastMessage(newMessage());
        boilerConfig.getFurnace().setWorking(true);
        boilerConfig.getFurnace().setBurning(true);

        when(shellyClient.controlFurnace(false))
            .thenReturn(Mono.error(new RuntimeException("Test exception")));

        sut.controlFurnace()
            .as(StepVerifier::create)
            .verifyError();

        assertThat(boilerConfig.getFurnace().getBurning()).isTrue();
    }

    private LastMessage oldMessage() {
        LastMessage lastMessage = new LastMessage("test message");
        lastMessage.setTimestamp(LocalDateTime.now().minusMinutes(3));
        return lastMessage;
    }

    private LastMessage newMessage() {
        LastMessage lastMessage = new LastMessage("test message");
        lastMessage.setTimestamp(LocalDateTime.now().minusSeconds(40));
        return lastMessage;
    }
}
