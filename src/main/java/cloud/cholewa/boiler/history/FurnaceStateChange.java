package cloud.cholewa.boiler.history;

import java.time.LocalDateTime;

//A row of furnace_state (HAS-573): the state and the local time of the read that first saw it
public record FurnaceStateChange(FurnaceState state, LocalDateTime changedAt) {
}
