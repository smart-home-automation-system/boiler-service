package cloud.cholewa.boiler.infrastructure.error;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

//The names of the causes are the codes of the answers to a read of the history of the furnace (HAS-574) - wire contract
//for the dashboard (HAS-575): renaming one is a breaking change, made together with the dashboard
class FurnaceErrorTest {

    @Test
    void should_keep_the_names_of_the_codes() {
        assertThat(Arrays.stream(FurnaceError.values()).map(Enum::name))
            .containsExactly("INVALID_PERIOD");
    }
}
