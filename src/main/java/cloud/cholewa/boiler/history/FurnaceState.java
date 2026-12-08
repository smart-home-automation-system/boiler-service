package cloud.cholewa.boiler.history;

import cloud.cholewa.boiler.model.DeviceStatus;

import java.util.Arrays;

//The state of the furnace as it is stored (HAS-573): the value is the text of the column state of furnace_state, pinned
//by the check of the migration V1 and by FurnaceStateTest - a renamed value needs a migration of the stored rows
public enum FurnaceState {
    //the enable output of the Pro 4 off
    OFF("off"),
    //enabled, the burner off - the furnace decides itself whether to fire
    IDLE("idle"),
    //enabled, the burner on (the power of the output at or above boiler.furnace.burning-from)
    BURNING("burning"),
    //the Pro 4 did not answer the read, or answered without the power of the output: never counted as idle or burning
    UNKNOWN("unknown");

    private final String value;

    FurnaceState(final String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static FurnaceState fromValue(final String value) {
        return Arrays.stream(values())
            .filter(state -> state.value.equals(value))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown state of the furnace: " + value));
    }

    //from the furnace as a status read of the Pro 4 left it in BoilerConfig (HAS-571)
    public static FurnaceState of(final DeviceStatus furnace) {
        if (!furnace.isWorking()) {
            return OFF;
        }
        if (furnace.getBurning() == null) {
            return UNKNOWN;
        }
        return Boolean.TRUE.equals(furnace.getBurning()) ? BURNING : IDLE;
    }
}
