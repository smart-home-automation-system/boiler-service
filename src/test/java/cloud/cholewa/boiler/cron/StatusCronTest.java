package cloud.cholewa.boiler.cron;

import cloud.cholewa.boiler.client.HeatingClient;
import cloud.cholewa.boiler.client.WaterClient;
import cloud.cholewa.boiler.service.BoilerService;
import cloud.cholewa.boiler.service.PowerCutService;
import cloud.cholewa.boiler.service.PowerGuardAvailabilityMonitor;
import cloud.cholewa.boiler.service.ShellyAvailabilityMonitor;
import cloud.cholewa.home.model.SystemActiveReply;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.test.publisher.PublisherProbe;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StatusCronTest {

    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private HeatingClient heatingClient;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private WaterClient waterClient;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private BoilerService boilerService;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private ShellyAvailabilityMonitor shellyAvailabilityMonitor;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private PowerGuardAvailabilityMonitor powerGuardAvailabilityMonitor;
    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private PowerCutService powerCutService;

    @InjectMocks
    private StatusCron sut;

    private final PublisherProbe<Void> decision = PublisherProbe.empty();

    @BeforeEach
    void setUp() {
        when(powerCutService.decide()).thenReturn(decision.mono());
    }

    @Test
    void should_update_status() {
        when(waterClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(true).build()));
        when(heatingClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(false).build()));
        when(boilerService.controlBoilerDevices(any(), any())).thenReturn(Mono.empty());
        when(shellyAvailabilityMonitor.report()).thenReturn(Mono.empty());
        when(powerGuardAvailabilityMonitor.report()).thenReturn(Mono.empty());

        sut.updateStatus()
            .as(StepVerifier::create)
            .verifyComplete();

        verify(waterClient, times(1)).querySystemActive();
        verify(heatingClient, times(1)).querySystemActive();
        verify(boilerService, times(1)).controlBoilerDevices(any(), any());
    }

    @Test
    void should_report_the_availability_of_the_devices_when_the_pass_itself_failed() {
        final PublisherProbe<Void> report = PublisherProbe.empty();
        final PublisherProbe<Void> guardReport = PublisherProbe.empty();
        when(waterClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(true).build()));
        when(heatingClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(false).build()));
        when(boilerService.controlBoilerDevices(any(), any())).thenReturn(Mono.error(new IllegalStateException("broken")));
        when(shellyAvailabilityMonitor.report()).thenReturn(report.mono());
        when(powerGuardAvailabilityMonitor.report()).thenReturn(guardReport.mono());

        sut.updateStatus()
            .as(StepVerifier::create)
            .verifyComplete();

        report.assertWasSubscribed();
        guardReport.assertWasSubscribed();
        decision.assertWasSubscribed();
    }

    //HAS-559: the decision on the power of the Pro 4 comes after the reports - an alert about the Pro 4 is
    //never held up by it, and by then the rule has heard every call of the pass
    @Test
    void should_decide_on_the_power_of_the_pro_4_after_the_reports() {
        final PublisherProbe<Void> report = PublisherProbe.empty();
        final PublisherProbe<Void> guardReport = PublisherProbe.empty();
        final PublisherProbe<Void> lateDecision = PublisherProbe.empty();
        when(waterClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(true).build()));
        when(heatingClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(false).build()));
        when(boilerService.controlBoilerDevices(any(), any())).thenReturn(Mono.empty());
        when(shellyAvailabilityMonitor.report()).thenReturn(report.mono());
        when(powerGuardAvailabilityMonitor.report()).thenReturn(guardReport.mono());
        when(powerCutService.decide()).thenReturn(lateDecision.mono().doOnSubscribe(subscription -> {
            report.assertWasSubscribed();
            guardReport.assertWasSubscribed();
        }));

        sut.updateStatus()
            .as(StepVerifier::create)
            .verifyComplete();

        lateDecision.assertWasSubscribed();
    }

    //the monitors are asked once the devices were driven: only then have they heard how the calls of
    //this pass ended, and an alert about a device must not hold up the control
    @Test
    void should_report_the_availability_of_the_devices_after_the_devices_were_controlled() {
        final PublisherProbe<Void> control = PublisherProbe.empty();
        final PublisherProbe<Void> report = PublisherProbe.empty();
        final PublisherProbe<Void> guardReport = PublisherProbe.empty();
        when(waterClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(true).build()));
        when(heatingClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(false).build()));
        when(boilerService.controlBoilerDevices(any(), any()))
            .thenReturn(control.mono().doOnSubscribe(subscription -> {
                report.assertWasNotSubscribed();
                guardReport.assertWasNotSubscribed();
            }));
        when(shellyAvailabilityMonitor.report())
            .thenReturn(report.mono().doOnSubscribe(subscription -> control.assertWasSubscribed()));
        when(powerGuardAvailabilityMonitor.report())
            .thenReturn(guardReport.mono().doOnSubscribe(subscription -> control.assertWasSubscribed()));

        sut.updateStatus()
            .as(StepVerifier::create)
            .verifyComplete();

        control.assertWasSubscribed();
        report.assertWasSubscribed();
        guardReport.assertWasSubscribed();
    }

    //HAS-558: the two reports run together - a broker that hangs holds the end of the pass for the 30 s of
    //one report, not of both one after the other
    @Test
    void should_run_the_two_reports_together() {
        when(waterClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(true).build()));
        when(heatingClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(false).build()));
        when(boilerService.controlBoilerDevices(any(), any())).thenReturn(Mono.empty());
        //deferred: the delay takes its scheduler at subscription, inside the virtual time below
        when(shellyAvailabilityMonitor.report())
            .thenReturn(Mono.defer(() -> Mono.delay(Duration.ofSeconds(30)).then()));
        when(powerGuardAvailabilityMonitor.report())
            .thenReturn(Mono.defer(() -> Mono.delay(Duration.ofSeconds(30)).then()));

        StepVerifier.withVirtualTime(sut::updateStatus)
            .expectSubscription()
            .expectNoEvent(Duration.ofSeconds(29))
            .thenAwait(Duration.ofSeconds(1))
            //one after the other they would end at 60 s: not complete here, and the bound of the verification fails it
            .expectComplete()
            .verify(Duration.ofSeconds(5));
    }

    //HAS-306: a pass that never ends - a call hung on a dead connection - ends at its bound, and the next
    //one runs: the scheduler is not held for good. The monitors still close their pass
    @Test
    void should_end_a_pass_that_never_completes_at_its_bound() {
        when(waterClient.querySystemActive()).thenReturn(Mono.never());
        when(heatingClient.querySystemActive()).thenReturn(Mono.never());
        final PublisherProbe<Void> report = PublisherProbe.empty();
        final PublisherProbe<Void> guardReport = PublisherProbe.empty();
        when(shellyAvailabilityMonitor.report()).thenReturn(report.mono());
        when(powerGuardAvailabilityMonitor.report()).thenReturn(guardReport.mono());

        StepVerifier.withVirtualTime(sut::updateStatus)
            .expectSubscription()
            .expectNoEvent(StatusCron.LIMIT.minusSeconds(1))
            .thenAwait(Duration.ofSeconds(1))
            .verifyComplete();

        report.assertWasSubscribed();
        guardReport.assertWasSubscribed();
        //the rule closes its pass as well, or the calls of the cut pass were counted into the next one
        decision.assertWasSubscribed();
    }

    //Spring calls the method once and subscribes to the same Mono for every run: the pass is built anew
    @Test
    void should_build_the_pass_anew_for_every_run() {
        when(waterClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(true).build()));
        when(heatingClient.querySystemActive()).thenReturn(Mono.just(SystemActiveReply.builder().active(false).build()));
        when(boilerService.controlBoilerDevices(any(), any())).thenReturn(Mono.empty());
        final PublisherProbe<Void> report = PublisherProbe.empty();
        final PublisherProbe<Void> guardReport = PublisherProbe.empty();
        when(shellyAvailabilityMonitor.report()).thenReturn(report.mono());
        when(powerGuardAvailabilityMonitor.report()).thenReturn(guardReport.mono());

        final Mono<Void> scheduled = sut.updateStatus();
        scheduled.as(StepVerifier::create).verifyComplete();
        scheduled.as(StepVerifier::create).verifyComplete();

        verify(waterClient, times(2)).querySystemActive();
        //the reports are deferred in the monitors: one Mono each, subscribed by every run
        assertThat(report.subscribeCount()).isEqualTo(2);
        assertThat(guardReport.subscribeCount()).isEqualTo(2);
        assertThat(decision.subscribeCount()).isEqualTo(2);
    }
}
