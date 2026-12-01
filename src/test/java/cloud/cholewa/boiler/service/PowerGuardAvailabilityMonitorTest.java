package cloud.cholewa.boiler.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.cholewa.boiler.client.CallFailure;
import cloud.cholewa.boiler.client.ShellyCall;
import cloud.cholewa.boiler.config.ShellyMonitorProperties;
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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * The monitor of the power guard (HAS-558) has the rules of the monitor of the Pro 4 - those are pinned in
 * {@link ShellyAvailabilityMonitorTest} - and words of its own: these tests pin the alert, the reminder and
 * the return of the guard, and that its messages never speak of the Pro 4.
 */
@ExtendWith(MockitoExtension.class)
class PowerGuardAvailabilityMonitorTest {

    private static final String CONSEQUENCE = " The Shelly of the furnace cannot be restarted automatically.";

    @Mock
    private NotificationPublisher notificationPublisher;

    //22:00 in Warsaw
    private final MovableClock clock = new MovableClock(Instant.parse("2026-12-01T21:00:00Z"));
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    private PowerGuardAvailabilityMonitor sut;

    @BeforeEach
    void setUp() {
        sut = new PowerGuardAvailabilityMonitor(
            notificationPublisher,
            new ShellyMonitorProperties(Duration.ofMinutes(5), Duration.ofHours(1)),
            clock
        );
        logs.start();
        ((Logger) LoggerFactory.getLogger(PowerGuardAvailabilityMonitor.class)).addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        ((Logger) LoggerFactory.getLogger(PowerGuardAvailabilityMonitor.class)).detachAppender(logs);
    }

    @Test
    void should_alert_when_the_reads_of_the_guard_have_been_failing_for_five_minutes() {
        when(notificationPublisher.publishAlert(anyString())).thenReturn(Mono.empty());

        failedPass();
        after(Duration.ofMinutes(4));
        failedPass();

        verifyNoInteractions(notificationPublisher);

        after(Duration.ofMinutes(1));
        failedPass();

        verify(notificationPublisher).publishAlert("The power guard of the boiler room has been failing calls since"
            + " 2026-12-01 22:00 (5 min)." + CONSEQUENCE);
        verifyNoMoreInteractions(notificationPublisher);
    }

    @Test
    void should_remind_every_hour_while_the_reads_of_the_guard_keep_failing() {
        when(notificationPublisher.publishAlert(anyString())).thenReturn(Mono.empty());
        when(notificationPublisher.publishReminder(anyString())).thenReturn(Mono.empty());

        failedPass();
        after(Duration.ofMinutes(5));
        failedPass();
        after(Duration.ofHours(1));
        failedPass();

        verify(notificationPublisher).publishReminder("The power guard of the boiler room is still failing calls -"
            + " since 2026-12-01 22:00 (1 h 5 min)." + CONSEQUENCE);
    }

    @Test
    void should_tell_once_when_the_guard_answers_again() {
        when(notificationPublisher.publishAlert(anyString())).thenReturn(Mono.empty());
        when(notificationPublisher.publishInfo(anyString())).thenReturn(Mono.empty());

        failedPass();
        after(Duration.ofMinutes(5));
        failedPass();
        after(Duration.ofMinutes(10));
        cleanPass();
        after(Duration.ofMinutes(1));
        cleanPass();

        verify(notificationPublisher).publishInfo("The power guard of the boiler room works again."
            + " Its calls failed from 2026-12-01 22:00 to 2026-12-01 22:15 (15 min).");
    }

    //a pass cut before the read of the guard - or a pass that never reached it - says nothing about it
    @Test
    void should_not_alert_at_the_end_of_a_pass_that_did_not_read_the_guard() {
        failedPass();
        after(Duration.ofMinutes(6));
        sut.report().as(StepVerifier::create).verifyComplete();

        verifyNoInteractions(notificationPublisher);
    }

    //the ERROR line names the guard, and comes from the logger of its own monitor
    @Test
    void should_name_the_guard_when_its_alert_cannot_be_published() {
        when(notificationPublisher.publishAlert(anyString()))
            .thenReturn(Mono.error(new NotificationPublishException("Notification refused by the broker: down")));

        failedPass();
        after(Duration.ofMinutes(5));
        failedPass();

        assertThat(logs.list)
            .filteredOn(event -> event.getLevel() == Level.ERROR)
            .extracting(ILoggingEvent::getFormattedMessage)
            .containsExactly("Notification about the power guard of the boiler room not published, it is tried again"
                + " with the next pass: NotificationPublishException: Notification refused by the broker: down");
    }

    private void failedPass() {
        sut.recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
        sut.report().as(StepVerifier::create).verifyComplete();
    }

    private void cleanPass() {
        sut.recordAnswer(ShellyCall.STATUS);
        sut.report().as(StepVerifier::create).verifyComplete();
    }

    private void after(final Duration duration) {
        clock.advance(duration);
    }

    private static final class MovableClock extends Clock {

        private static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");

        private Instant now;

        private MovableClock(final Instant now) {
            this.now = now;
        }

        void advance(final Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZONE;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
