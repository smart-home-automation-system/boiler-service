package cloud.cholewa.boiler.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class PowerGuardPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
        .withUserConfiguration(PowerGuardConfig.class);

    @Test
    void should_default_to_a_dry_run_with_the_limits_of_the_task() {
        contextRunner.run(context -> {
            final PowerGuardProperties properties = context.getBean(PowerGuardProperties.class);

            assertThat(properties.enabled()).isFalse();
            assertThat(properties.silentPasses()).isEqualTo(3);
            assertThat(properties.warmUp()).isEqualTo(Duration.ofMinutes(5));
            assertThat(properties.secondAttemptAfter()).isEqualTo(Duration.ofMinutes(10));
            assertThat(properties.thirdAttemptAfter()).isEqualTo(Duration.ofMinutes(30));
        });
    }

    //without @DurationUnit a bare number is milliseconds: "10" would allow a second cut at once
    @Test
    void should_read_a_bare_number_as_minutes() {
        contextRunner
            .withPropertyValues(
                "boiler.power-guard.warm-up=7",
                "boiler.power-guard.second-attempt-after=15",
                "boiler.power-guard.third-attempt-after=45"
            )
            .run(context -> {
                final PowerGuardProperties properties = context.getBean(PowerGuardProperties.class);

                assertThat(properties.warmUp()).isEqualTo(Duration.ofMinutes(7));
                assertThat(properties.secondAttemptAfter()).isEqualTo(Duration.ofMinutes(15));
                assertThat(properties.thirdAttemptAfter()).isEqualTo(Duration.ofMinutes(45));
            });
    }

    //HAS-560: the cut is built - the manifest of the cluster switches it on
    @Test
    void should_carry_out_the_cut_when_enabled() {
        contextRunner
            .withPropertyValues("boiler.power-guard.enabled=true")
            .run(context -> assertThat(context.getBean(PowerGuardProperties.class).enabled()).isTrue());
    }

    @ParameterizedTest(name = "{0}={1} is refused")
    @CsvSource({
        //two silent passes are a restart of the Pro 4, not a hang
        "silent-passes, 2",
        "silent-passes, 11",
        "warm-up, 4m",
        "warm-up, 2h",
        "second-attempt-after, 9m",
        "second-attempt-after, 7h",
        "third-attempt-after, 9m",
        "third-attempt-after, 7h"
    })
    void should_refuse_a_value_outside_the_bounds(final String property, final String value) {
        contextRunner
            .withPropertyValues("boiler.power-guard." + property + "=" + value)
            .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest(name = "{0}={1} is accepted")
    @CsvSource({
        "silent-passes, 3",
        "silent-passes, 10",
        "warm-up, 5m",
        "warm-up, 1h",
        "second-attempt-after, 10m",
        "second-attempt-after, 6h",
        "third-attempt-after, 10m",
        "third-attempt-after, 6h"
    })
    void should_accept_the_bounds_themselves(final String property, final String value) {
        contextRunner
            .withPropertyValues("boiler.power-guard." + property + "=" + value)
            .run(context -> assertThat(context).hasNotFailed());
    }
}
