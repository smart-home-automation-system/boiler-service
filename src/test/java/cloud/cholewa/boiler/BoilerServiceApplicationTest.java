package cloud.cholewa.boiler;

import cloud.cholewa.boiler.client.ShellyClient;
import cloud.cholewa.boiler.config.PowerGuardProperties;
import cloud.cholewa.boiler.config.ShellyMonitorProperties;
import cloud.cholewa.boiler.service.PowerCutRule;
import cloud.cholewa.boiler.service.PowerGuardAvailabilityMonitor;
import cloud.cholewa.boiler.service.ShellyAvailabilityMonitor;
import cloud.cholewa.commons.database.DatabaseProperties;
import cloud.cholewa.commons.notification.NotificationProperties;
import cloud.cholewa.commons.notification.NotificationPublisher;
import cloud.cholewa.shelly.http.ShellyGen1Client;
import cloud.cholewa.shelly.http.ShellyRpcClient;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionNameStrategy;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

//the profile is set here as well as in surefire: started from an IDE the class would otherwise
//come up with the home profile and the real device address.
//HOSTNAME is set above the environment of the machine, to what Kubernetes puts there for a pod of
//this service, so the name of the connection reads the same on a workstation and in CI
@SpringBootTest(properties = "HOSTNAME=" + BoilerServiceApplicationTest.POD)
@ActiveProfiles("test")
class BoilerServiceApplicationTest {

    static final String POD = "boiler-service-5968757896-bghz5";

    @Autowired
    private ApplicationContext applicationContext;
    @Autowired
    private RabbitTemplate rabbitTemplate;
    @Autowired
    private CachingConnectionFactory connectionFactory;
    @Autowired
    private ShellyMonitorProperties shellyMonitorProperties;
    @Autowired
    private NotificationProperties notificationProperties;
    @Autowired
    private ShellyAvailabilityMonitor shellyAvailabilityMonitor;
    @Autowired
    private PowerGuardAvailabilityMonitor powerGuardAvailabilityMonitor;
    @Autowired
    private ShellyClient shellyClient;
    @Autowired
    private PowerCutRule powerCutRule;
    @Autowired
    private PowerGuardProperties powerGuardProperties;
    @Autowired
    private DatabaseProperties databaseProperties;

    @Test
    void contextLoads() {
    }

    //RequiredPropertiesTest shows what the check does; this, that the application is given the list (HAS-306)
    @Test
    void should_check_the_password_of_the_broker_at_the_start() {
        assertThat(applicationContext.getEnvironment().getProperty("cholewa.required-properties[0].property"))
            .isEqualTo("spring.rabbitmq.password");
    }

    //the pool is this service's share of the 47 connections of the managed database (HAS-573); a lost or mistyped key
    //falls back to the library default without a sound
    @Test
    void should_keep_the_connection_pool_at_its_share_of_the_database_budget() {
        assertThat(databaseProperties.pool().maxSize()).isEqualTo(2);
    }

    //the password of the database has no default: the start is refused without it (HAS-573); Flyway is off in a context
    //test, and the pool opens nothing eagerly
    @Test
    void should_require_the_password_of_the_database() {
        assertThat(applicationContext.getEnvironment().getProperty("cholewa.required-properties[1].property"))
            .isEqualTo("database.password");
        assertThat(applicationContext.getEnvironment().getProperty("cholewa.required-properties[1].variable"))
            .isEqualTo("database-password");
        assertThat(applicationContext.getEnvironment().getProperty("spring.flyway.enabled", Boolean.class)).isFalse();
    }

    //the one scheduled pass on a pool of its own, should another task come: with one thread a hung pass
    //stopped every task of blinds-service on 2026-10-22 (cholewa-commons >= 1.11.0, HAS-306)
    @Test
    void should_give_the_scheduled_tasks_a_pool() {
        assertThat(applicationContext.getEnvironment().getProperty("spring.task.scheduling.pool.size", Integer.class))
            .isEqualTo(10);
    }

    //shelly-client >= 2.0.0 brings clients of its own; this service drives the device through ShellyClient
    @Test
    void should_leave_the_clients_of_shelly_client_out() {
        assertThat(applicationContext.getBeanNamesForType(ShellyRpcClient.class)).isEmpty();
        assertThat(applicationContext.getBeanNamesForType(ShellyGen1Client.class)).isEmpty();
    }

    @Test
    void should_not_schedule_the_control_pass_in_tests() {
        assertThat(applicationContext.getBeanNamesForType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
    }

    //the limits the service runs with are those of application.yaml, not the defaults of the
    //record - and they are the owner's numbers
    @Test
    void should_report_the_shelly_after_five_minutes_and_remind_every_hour() {
        assertThat(shellyMonitorProperties.offlineAfter()).isEqualTo(Duration.ofMinutes(5));
        assertThat(shellyMonitorProperties.reminderInterval()).isEqualTo(Duration.ofHours(1));
    }

    //what the notification publisher relies on and only application.yaml provides: without
    //confirms, returns and the mandatory flag a message matching no queue counts as sent, and
    //without the observation the trace of the pass ends at the queue. The publisher of
    //cholewa-commons refuses to start without the first three; the observation and the callback
    //that logs a returned message are checked nowhere else. No getters, hence the reflection
    @Test
    void should_publish_notifications_with_confirms_returns_and_tracing() {
        assertThat(connectionFactory.isPublisherConfirms()).isTrue();
        assertThat(connectionFactory.isPublisherReturns()).isTrue();
        assertThat(connectionFactory.getVirtualHost()).isEqualTo("/notification");
        assertThat(rabbitTemplate.isMandatoryFor(new Message(new byte[0]))).isTrue();
        assertThat(ReflectionTestUtils.getField(rabbitTemplate, "observationEnabled")).isEqualTo(true);
        assertThat(ReflectionTestUtils.getField(rabbitTemplate, "returnsCallback")).isNotNull();
    }

    //the publisher is the one of cholewa-commons, switched on in application.yaml - there is no
    //copy of it in this service any more - and it publishes over the auto-configured template,
    //the only RabbitOperations of the context
    @Test
    void should_publish_notifications_with_the_publisher_of_the_library() {
        final NotificationPublisher publisher =
            applicationContext.getBean("cholewaNotificationPublisher", NotificationPublisher.class);

        assertThat(applicationContext.getBeansOfType(NotificationPublisher.class)).containsOnlyKeys(
            "cholewaNotificationPublisher");
        assertThat(ReflectionTestUtils.getField(shellyAvailabilityMonitor, "notificationPublisher"))
            .isSameAs(publisher);
        assertThat(applicationContext.getBeansOfType(RabbitOperations.class).values())
            .containsExactly(rabbitTemplate);
        assertThat(ReflectionTestUtils.getField(publisher, "rabbitOperations")).isSameAs(rabbitTemplate);
    }

    //HAS-558: two monitors, one per device, each publishing with the library - and the client tells each the
    //calls of its own device: the calls of the guard never count against the Pro 4, nor the other way round
    @Test
    void should_hear_the_calls_of_the_pro_4_and_of_its_power_guard_apart() {
        final NotificationPublisher publisher =
            applicationContext.getBean("cholewaNotificationPublisher", NotificationPublisher.class);

        assertThat(ReflectionTestUtils.getField(shellyClient, "callListener")).isSameAs(shellyAvailabilityMonitor);
        assertThat(ReflectionTestUtils.getField(shellyClient, "guardListener")).isSameAs(powerGuardAvailabilityMonitor);
        assertThat(ReflectionTestUtils.getField(powerGuardAvailabilityMonitor, "notificationPublisher"))
            .isSameAs(publisher);
    }

    //HAS-559: the rule of the power cut hears every call of the Pro 4, and the reminder of the Pro 4 asks it
    @Test
    void should_tell_the_rule_of_the_power_cut_about_the_calls_of_the_pro_4() {
        assertThat(ReflectionTestUtils.getField(shellyClient, "cutListener")).isSameAs(powerCutRule);
        assertThat(ReflectionTestUtils.getField(shellyAvailabilityMonitor, "powerCutRule")).isSameAs(powerCutRule);
    }

    //the limits of application.yaml, and a dry run outside the cluster: only its manifest switches the guard
    @Test
    void should_decide_the_power_cut_in_a_dry_run_with_the_limits_of_the_task() {
        assertThat(powerGuardProperties.enabled()).isFalse();
        assertThat(powerGuardProperties.silentPasses()).isEqualTo(3);
        assertThat(powerGuardProperties.warmUp()).isEqualTo(Duration.ofMinutes(5));
        assertThat(powerGuardProperties.secondAttemptAfter()).isEqualTo(Duration.ofMinutes(10));
        assertThat(powerGuardProperties.thirdAttemptAfter()).isEqualTo(Duration.ofMinutes(30));
    }

    //the guard is read like the Pro 4 is driven: never the real device from a test
    @Test
    void should_point_the_power_guard_at_a_dead_address_in_tests() {
        assertThat(applicationContext.getEnvironment().getProperty("shelly.actor.plus.guard.host"))
            .isEqualTo("localhost");
        assertThat(applicationContext.getEnvironment().getProperty("shelly.actor.plus.guard.port")).isEqualTo("1");
    }

    //where the notifications go and how long the broker is given: the exchange and the 10 s are
    //also the defaults of the library, pinned here because the monitor was built around them - a
    //confirm later than that is a failed publish, repeated with the next pass. "prod" is what the
    //pod runs with: the home profile has no document of its own, and the manifest sets nothing
    @Test
    void should_publish_notifications_of_production_to_the_notification_exchange() {
        assertThat(notificationProperties.enabled()).isTrue();
        assertThat(notificationProperties.exchange()).isEqualTo("notification");
        assertThat(notificationProperties.env()).isEqualTo("prod");
        assertThat(notificationProperties.confirmTimeout()).isEqualTo(Duration.ofSeconds(10));
    }

    //the strategy is the one of cholewa-commons and the connection factory uses it: the broker
    //shows the connection under the name of the pod
    @Test
    void should_name_the_connection_after_the_pod_with_the_strategy_of_the_library() {
        final ConnectionNameStrategy strategy =
            applicationContext.getBean("cholewaPodConnectionNameStrategy", ConnectionNameStrategy.class);

        assertThat(applicationContext.getBeansOfType(ConnectionNameStrategy.class)).containsOnlyKeys(
            "cholewaPodConnectionNameStrategy");
        assertThat(ReflectionTestUtils.getField(connectionFactory, "connectionNameStrategy")).isSameAs(strategy);
        assertThat(strategy.obtainNewConnectionName(connectionFactory)).isEqualTo(POD);
    }
}
