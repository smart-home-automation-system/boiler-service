package cloud.cholewa.boiler.config;

import cloud.cholewa.commons.startup.RequiredPropertiesAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

//The password of the broker has no default in the shared document, and the list of
//cholewa.required-properties makes a pod without it refuse to start before the first bean (HAS-306, the
//library's check in place of the own BrokerPasswordCheck of HAS-217); the binder alone would take the
//placeholder for the password. The password of the database (HAS-573) follows the same rule. This ties the list to the placeholder of application.yaml, profile by profile.
//The active profiles are given here, above the system property surefire sets
class RequiredPropertiesTest {

    //without the variables of the machine: a developer who exported the password for a local run would
    //otherwise see the test of a missing one fail
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withInitializer(context -> context.getEnvironment().getPropertySources()
            .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME))
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withConfiguration(AutoConfigurations.of(RequiredPropertiesAutoConfiguration.class));

    @Test
    void should_not_start_in_the_cluster_without_the_password_of_the_broker() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home", "database-password=databaseSecret")
            .run(context -> assertThat(context.getStartupFailure())
                .hasMessage("A required property has no value: spring.rabbitmq.password (set rabbitmq-password)"));
    }

    //an empty value is no password either: a manifest that kept the entry and lost the secret key
    @Test
    void should_not_start_in_the_cluster_with_an_empty_password() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home", "rabbitmq-password=", "database-password=databaseSecret")
            .run(context -> assertThat(context.getStartupFailure())
                .hasMessage("A required property has no value: spring.rabbitmq.password (set rabbitmq-password)"));
    }

    @Test
    void should_start_in_the_cluster_with_the_password_of_the_broker() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home", "rabbitmq-password=publisherSecret",
                "database-password=databaseSecret")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getEnvironment().getProperty("spring.rabbitmq.password")).isEqualTo("publisherSecret");
            });
    }

    //HAS-573: the password of the database has no default either - before Flyway or the pool try one that is not
    @Test
    void should_not_start_in_the_cluster_without_the_password_of_the_database() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home", "rabbitmq-password=publisherSecret")
            .run(context -> assertThat(context.getStartupFailure())
                .hasMessage("A required property has no value: database.password (set database-password)"));
    }

    @Test
    void should_not_start_in_the_cluster_with_an_empty_password_of_the_database() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home", "rabbitmq-password=publisherSecret", "database-password=")
            .run(context -> assertThat(context.getStartupFailure())
                .hasMessage("A required property has no value: database.password (set database-password)"));
    }

    //a run on a workstation publishes nothing unless it is given the real password of the broker; the database it needs
    //(HAS-573) - the owner's env file gives the password
    @Test
    void should_start_on_a_workstation_without_the_password_of_the_broker() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home,local", "database-password=databaseSecret")
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void should_not_start_on_a_workstation_without_the_password_of_the_database() {
        contextRunner
            .withPropertyValues("spring.profiles.active=home,local")
            .run(context -> assertThat(context.getStartupFailure())
                .hasMessage("A required property has no value: database.password (set database-password)"));
    }

    @Test
    void should_start_under_the_test_profile() {
        contextRunner
            .withPropertyValues("spring.profiles.active=test")
            .run(context -> assertThat(context).hasNotFailed());
    }
}
