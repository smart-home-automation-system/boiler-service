package cloud.cholewa.boiler.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.cholewa.commons.notification.NotificationPublishException;
import cloud.cholewa.commons.notification.NotificationPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PowerCutServiceTest {

    private static final String WOULD_CUT = "The Shelly in the boiler room has said nothing to any call for 3 passes"
        + " - would cut the power now (attempt 1). A dry run: the power guard is not switched.";

    @Mock
    private PowerCutRule powerCutRule;
    @Mock
    private NotificationPublisher notificationPublisher;

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    private PowerCutService sut;

    @BeforeEach
    void setUp() {
        sut = new PowerCutService(powerCutRule, notificationPublisher);
        logs.start();
        ((Logger) LoggerFactory.getLogger(PowerCutService.class)).addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        ((Logger) LoggerFactory.getLogger(PowerCutService.class)).detachAppender(logs);
    }

    //the dry run: logged at WARN and published as a warn - nothing is switched (the service has no client)
    @Test
    void should_report_that_it_would_cut_the_power_now() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.due(3, 1));
        when(notificationPublisher.publishReminder(anyString())).thenReturn(Mono.empty());

        sut.decide().as(StepVerifier::create).verifyComplete();

        verify(notificationPublisher).publishReminder(WOULD_CUT);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
            .containsExactly(tuple(Level.WARN, WOULD_CUT));
    }

    //what will judge the dry run against the first real hang: why a due cut was held back
    @Test
    void should_log_why_a_cut_is_held_back() {
        when(powerCutRule.closePass())
            .thenReturn(PowerCutJudgement.held(4, "the relay of the power guard is off"));

        sut.decide().as(StepVerifier::create).verifyComplete();

        verifyNoInteractions(notificationPublisher);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
            .containsExactly(tuple(Level.INFO, "The boiler room Shelly said nothing for 4 passes, its power is not cut:"
                + " the relay of the power guard is off"));
    }

    @Test
    void should_say_nothing_when_nothing_points_at_a_hung_pro_4() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.none());

        sut.decide().as(StepVerifier::create).verifyComplete();

        verifyNoInteractions(notificationPublisher);
        assertThat(logs.list).isEmpty();
    }

    //the decision must neither fail nor stall the control pass
    @Test
    void should_complete_when_the_warn_is_not_published() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.due(3, 1));
        when(notificationPublisher.publishReminder(anyString()))
            .thenReturn(Mono.error(new NotificationPublishException("Notification refused by the broker: down")));

        sut.decide().as(StepVerifier::create).verifyComplete();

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
    void should_complete_when_the_publisher_never_does() {
        when(powerCutRule.closePass()).thenReturn(PowerCutJudgement.due(3, 1));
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
}
