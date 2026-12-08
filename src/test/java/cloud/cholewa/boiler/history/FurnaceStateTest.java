package cloud.cholewa.boiler.history;

import cloud.cholewa.boiler.model.DeviceStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FurnaceStateTest {

    //the text of the column state: a renamed value needs a migration of the stored rows (HAS-573)
    @Test
    void should_keep_the_stored_values() {
        assertThat(Arrays.stream(FurnaceState.values()).map(FurnaceState::value))
            .containsExactly("off", "idle", "burning", "unknown");
    }

    @Test
    void should_read_a_stored_value() {
        assertThat(FurnaceState.fromValue("burning")).isEqualTo(FurnaceState.BURNING);
    }

    @Test
    void should_refuse_a_value_it_does_not_know() {
        assertThatThrownBy(() -> FurnaceState.fromValue("on"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Unknown state of the furnace: on");
    }

    //from the furnace a read of the Pro 4 left (HAS-571): output off is off whatever its power said
    @ParameterizedTest(name = "working {0}, burning {1} is {2}")
    @CsvSource(nullValues = "null", value = {
        "false, null, OFF",
        "false, false, OFF",
        "true, true, BURNING",
        "true, false, IDLE",
        "true, null, UNKNOWN"
    })
    void should_tell_the_state_of_the_furnace(final boolean working, final Boolean burning, final FurnaceState state) {
        final DeviceStatus furnace = DeviceStatus.builder().isWorking(working).burning(burning).build();

        assertThat(FurnaceState.of(furnace)).isEqualTo(state);
    }
}
