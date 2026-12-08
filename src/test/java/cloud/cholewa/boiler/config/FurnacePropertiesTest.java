package cloud.cholewa.boiler.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;

import static org.assertj.core.api.Assertions.assertThat;

class FurnacePropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
        .withUserConfiguration(FurnaceConfig.class);

    //HAS-571: about 1.5 W enabled and idle, about 12 W burning - 8 W lies between the two
    @Test
    void should_default_to_eight_watts() {
        contextRunner.run(context ->
            assertThat(context.getBean(FurnaceProperties.class).burningFrom()).isEqualTo(8));
    }

    //below 3 W an idle furnace would read as burning, above 11 W a burning one as idle
    @ParameterizedTest(name = "burning-from={0} is refused")
    @ValueSource(ints = {2, 12})
    void should_refuse_a_value_outside_the_bounds(final int value) {
        contextRunner
            .withPropertyValues("boiler.furnace.burning-from=" + value)
            .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest(name = "burning-from={0} is accepted")
    @ValueSource(ints = {3, 11})
    void should_accept_the_bounds_themselves(final int value) {
        contextRunner
            .withPropertyValues("boiler.furnace.burning-from=" + value)
            .run(context -> assertThat(context.getBean(FurnaceProperties.class).burningFrom()).isEqualTo(value));
    }
}
