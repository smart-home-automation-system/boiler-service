package cloud.cholewa.boiler.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.cholewa.boiler.client.ShellyClient;
import cloud.cholewa.boiler.client.SwitchSetReply;
import cloud.cholewa.boiler.config.PowerGuardProperties;
import cloud.cholewa.boiler.infrastructure.error.BoilerException;
import cloud.cholewa.commons.notification.NotificationPublishException;
import cloud.cholewa.commons.notification.NotificationPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.test.publisher.PublisherProbe;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PowerCutServiceTest {

    private static final String CUT = "The Shelly in the boiler room has said nothing to any call for 3 passes"
        + " - its power is cut for 15 s now (attempt 1 of 3). It starts with every output off;"
        + " the next pass turns on what is needed.";
    private static final String CUT_NOT_CONFIRMED = "The Shelly in the boiler room has said nothing to any call"
        + " for 3 passes - the power cut was sent, but the power guard did not confirm it (attempt 1 of 3)."
        + " It may have been carried out.";
    private static final String WOULD_CUT = "The Shelly in the boiler room has said nothing to any call for 3 passes"
        + " - would cut the power now (attempt 1). A dry run: the power guard is not switched.";
    private static final String RESTORED = "The power guard of the boiler room was off with no power cut of this"
        + " service behind it, so the Shelly of the furnace had no power - switched it on.";
    private static final String RESTORE_NOT_CONFIRMED = "The power guard of the boiler room was off with no power"
        + " cut of this service behind it, so the Shelly of the furnace had no power - switching it on was not"
        + " confirmed.";
    private static final String WOULD_RESTORE = "The power guard of the boiler room is off with no power cut of"
        + " this service behind it - would switch it on now. A dry run: the power guard is not switched.";
    private static final SwitchSetReply WAS_ON = new SwitchSetReply(true);
    //10:00 in Warsaw
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T09:00:00Z"), ZoneId.of("Europe/Warsaw"));

    @Mock
    private PowerCutRule powerCutRule;
    @Mock
    private ShellyClient shellyClient;
    @Mock
    private NotificationPublisher notificationPublisher;

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    private PowerCutService sut;

    @BeforeEach
    void setUp() {
        sut = service(true);
        logs.start();
        ((Logger) LoggerFactory.getLogger(PowerCutService.class)).addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        ((Logger) LoggerFactory.getLogger(PowerCutService.class)).detachAppender(logs);
    }

    //HAS-560: one command, the rule told of it as it goes out, a warn with the number of the attempt
    @Test
    void should_cut_the_power_once_and_say_so() {
        final PublisherProbe<SwitchSetReply> command = PublisherProbe.of(Mono.just(WAS_ON));
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.due(3, 1));
        when(shellyClient.cutPowerGuard()).thenReturn(command.mono());
        when(notificationPublisher.publishReminder(anyString())).thenReturn(Mono.empty());

        sut.decide().as(StepVerifier::create).verifyComplete();

        assertThat(command.subscribeCount()).isOne();
        final InOrder order = inOrder(powerCutRule, notificationPublisher);
        order.verify(powerCutRule).recordCut(1);
        order.verify(notificationPublisher).publishReminder(CUT);
        verify(shellyClient, never()).switchPowerGuardOn();
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
            .containsExactly(tuple(Level.WARN, CUT));
    }

    //never retried: a call that failed may have been carried out - the rule awaits the Pro 4 back all the same
    @Test
    void should_not_retry_a_cut_the_guard_did_not_confirm() {
        final PublisherProbe<SwitchSetReply> command =
            PublisherProbe.of(Mono.error(new BoilerException("Error cutting the power of the boiler room Shelly")));
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.due(3, 1));
        when(shellyClient.cutPowerGuard()).thenReturn(command.mono());
        when(notificationPublisher.publishReminder(anyString())).thenReturn(Mono.empty());

        sut.decide().as(StepVerifier::create).verifyComplete();

        assertThat(command.subscribeCount()).isOne();
        verify(shellyClient, times(1)).cutPowerGuard();
        verify(powerCutRule).recordCut(1);
        verify(notificationPublisher).publishReminder(CUT_NOT_CONFIRMED);
    }

    //the dry run: logged at WARN and published as a warn - nothing is switched, no cut is awaited back
    @Test
    void should_report_that_it_would_cut_the_power_now_in_a_dry_run() {
        sut = service(false);
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.due(3, 1));
        when(notificationPublisher.publishReminder(anyString())).thenReturn(Mono.empty());

        sut.decide().as(StepVerifier::create).verifyComplete();

        verify(notificationPublisher).publishReminder(WOULD_CUT);
        verifyNoInteractions(shellyClient);
        verify(powerCutRule, never()).recordCut(anyInt());
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
            .containsExactly(tuple(Level.WARN, WOULD_CUT));
    }

    //HAS-560: an info with the time the Pro 4 said nothing for - the 5 min alert of its monitor may never have
    //been due. 10:05 to 10:08 in Warsaw
    @Test
    void should_tell_that_the_pro_4_answers_again_after_a_cut() {
        final String returned = "The Shelly in the boiler room answers again after the power cut (attempt 1):"
            + " it said nothing to any call from 10:05 to 10:08 (3 min).";
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.returned(
            1, Instant.parse("2026-12-01T09:05:10Z"), Instant.parse("2026-12-01T09:08:40Z")));
        when(notificationPublisher.publishInfo(anyString())).thenReturn(Mono.empty());

        sut.decide().as(StepVerifier::create).verifyComplete();

        verify(notificationPublisher).publishInfo(returned);
        verifyNoInteractions(shellyClient);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
            .containsExactly(tuple(Level.INFO, returned));
    }

    //HAS-560: the guard found off with no cut behind it is switched on, once, with a warn
    @Test
    void should_switch_the_guard_found_off_back_on() {
        final PublisherProbe<SwitchSetReply> command = PublisherProbe.of(Mono.just(new SwitchSetReply(false)));
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.restore(0));
        when(shellyClient.switchPowerGuardOn()).thenReturn(command.mono());
        when(notificationPublisher.publishReminder(anyString())).thenReturn(Mono.empty());

        sut.decide().as(StepVerifier::create).verifyComplete();

        assertThat(command.subscribeCount()).isOne();
        verify(shellyClient, never()).cutPowerGuard();
        verify(notificationPublisher).publishReminder(RESTORED);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
            .containsExactly(tuple(Level.WARN, RESTORED));
    }

    @Test
    void should_say_so_when_switching_the_guard_on_is_not_confirmed() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.restore(0));
        when(shellyClient.switchPowerGuardOn())
            .thenReturn(Mono.error(new BoilerException("Error switching the power guard on")));
        when(notificationPublisher.publishReminder(anyString())).thenReturn(Mono.empty());

        sut.decide().as(StepVerifier::create).verifyComplete();

        verify(shellyClient, times(1)).switchPowerGuardOn();
        verify(notificationPublisher).publishReminder(RESTORE_NOT_CONFIRMED);
    }

    @Test
    void should_report_that_it_would_switch_the_guard_on_in_a_dry_run() {
        sut = service(false);
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.restore(0));
        when(notificationPublisher.publishReminder(anyString())).thenReturn(Mono.empty());

        sut.decide().as(StepVerifier::create).verifyComplete();

        verify(notificationPublisher).publishReminder(WOULD_RESTORE);
        verifyNoInteractions(shellyClient);
    }

    //what will judge the rule against a real hang: why a due cut was held back
    @Test
    void should_log_why_a_cut_is_held_back() {
        when(powerCutRule.closePass())
            .thenReturn(PowerCutJudgement.held(4, "the relay of the power guard is off"));

        sut.decide().as(StepVerifier::create).verifyComplete();

        verifyNoInteractions(notificationPublisher, shellyClient);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
            .containsExactly(tuple(Level.INFO, "The boiler room Shelly said nothing for 4 passes, its power is not cut:"
                + " the relay of the power guard is off"));
    }

    @Test
    void should_say_nothing_when_nothing_points_at_a_hung_pro_4() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.none());

        sut.decide().as(StepVerifier::create).verifyComplete();

        verifyNoInteractions(notificationPublisher, shellyClient);
        assertThat(logs.list).isEmpty();
    }

    //the decision must neither fail nor stall the control pass; the cut went out, the warn is not repeated
    @Test
    void should_complete_when_the_warn_is_not_published() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.due(3, 1));
        when(shellyClient.cutPowerGuard()).thenReturn(Mono.just(WAS_ON));
        when(notificationPublisher.publishReminder(anyString()))
            .thenReturn(Mono.error(new NotificationPublishException("Notification refused by the broker: down")));

        sut.decide().as(StepVerifier::create).verifyComplete();

        verify(shellyClient, times(1)).cutPowerGuard();
        assertThat(logs.list)
            .filteredOn(event -> event.getLevel() == Level.ERROR)
            .extracting(ILoggingEvent::getFormattedMessage)
            .containsExactly("Decision on the power of the boiler room Shelly not completed:"
                + " NotificationPublishException: Notification refused by the broker: down");
    }

    @Test
    void should_complete_when_the_rule_throws() {
        when(powerCutRule.closePass()).thenThrow(new IllegalStateException("broken"));

        sut.decide().as(StepVerifier::create).verifyComplete();
    }

    @Test
    void should_complete_when_the_guard_never_answers() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.due(3, 1));
        when(shellyClient.cutPowerGuard()).thenReturn(Mono.never());

        StepVerifier.withVirtualTime(() -> sut.decide())
            .expectSubscription()
            .expectNoEvent(PowerCutService.LIMIT.minusSeconds(1))
            .thenAwait(Duration.ofSeconds(1))
            .verifyComplete();

        verify(powerCutRule).recordCut(1);
    }

    @Test
    void should_complete_when_the_publisher_never_does() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.due(3, 1));
        when(shellyClient.cutPowerGuard()).thenReturn(Mono.just(WAS_ON));
        when(notificationPublisher.publishReminder(anyString())).thenReturn(Mono.never());

        StepVerifier.withVirtualTime(() -> sut.decide())
            .expectSubscription()
            .expectNoEvent(PowerCutService.LIMIT.minusSeconds(1))
            .thenAwait(Duration.ofSeconds(1))
            .verifyComplete();
    }

    //Spring calls the scheduled method once and subscribes to the same Mono for every run: each run closes a pass
    @Test
    void should_close_a_pass_of_the_rule_for_every_subscription() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.none());

        final Mono<Void> decision = sut.decide();
        decision.as(StepVerifier::create).verifyComplete();
        decision.as(StepVerifier::create).verifyComplete();

        verify(powerCutRule, times(2)).closePass();
    }

    private PowerCutService service(final boolean enabled) {
        final PowerGuardProperties properties = new PowerGuardProperties(
            enabled, 3, Duration.ofMinutes(5), Duration.ofMinutes(10), Duration.ofMinutes(30));
        return new PowerCutService(powerCutRule, shellyClient, properties, notificationPublisher, CLOCK);
    }
}
