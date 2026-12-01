package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.client.ShellyClient;
import cloud.cholewa.boiler.config.BoilerConfig;
import cloud.cholewa.boiler.infrastructure.error.BoilerException;
import cloud.cholewa.boiler.model.LastMessage;
import cloud.cholewa.shelly.model.SwitchStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PowerGuardServiceTest {

    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private ShellyClient shellyClient;

    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private PowerCutRule powerCutRule;

    private final BoilerConfig boilerConfig = new BoilerConfig();

    private PowerGuardService sut;

    @BeforeEach
    void setUp() {
        sut = new PowerGuardService(boilerConfig, shellyClient, powerCutRule);
    }

    @Test
    void should_keep_what_the_guard_answered() {
        when(shellyClient.getPowerGuardStatus()).thenReturn(Mono.just(new SwitchStatus().output(true)));

        sut.readPowerGuard().as(StepVerifier::create).verifyComplete();

        assertThat(boilerConfig.getPowerGuard().isWorking()).isTrue();
        assertThat(boilerConfig.getPowerGuard().getLastMessage().getMessage()).isEqualTo("Power guard status read");
    }

    //HAS-559: the rule of the power cut hears the relay the guard answered - a cut is judged on a guard that is on
    @Test
    void should_tell_the_rule_of_the_power_cut_the_relay_of_the_guard() {
        when(shellyClient.getPowerGuardStatus()).thenReturn(Mono.just(new SwitchStatus().output(false)));

        sut.readPowerGuard().as(StepVerifier::create).verifyComplete();

        verify(powerCutRule).recordGuardOutput(false);
    }

    //a read only: the guard is never switched by this task
    @Test
    void should_only_read_the_guard() {
        when(shellyClient.getPowerGuardStatus()).thenReturn(Mono.just(new SwitchStatus().output(false)));

        sut.readPowerGuard().as(StepVerifier::create).verifyComplete();

        assertThat(boilerConfig.getPowerGuard().isWorking()).isFalse();
        verify(shellyClient).getPowerGuardStatus();
        verifyNoMoreInteractions(shellyClient);
    }

    //the state is written from an answer alone: a failed read leaves the last one, with its time
    @Test
    void should_leave_the_last_state_when_the_read_fails() {
        final LastMessage lastRead = new LastMessage("Power guard status read");
        boilerConfig.getPowerGuard().setWorking(true);
        boilerConfig.getPowerGuard().setLastMessage(lastRead);
        when(shellyClient.getPowerGuardStatus())
            .thenReturn(Mono.error(new BoilerException("Error fetching power guard status")));

        sut.readPowerGuard().as(StepVerifier::create).verifyError(BoilerException.class);

        assertThat(boilerConfig.getPowerGuard().isWorking()).isTrue();
        assertThat(boilerConfig.getPowerGuard().getLastMessage()).isSameAs(lastRead);
        verifyNoInteractions(powerCutRule);
    }
}
