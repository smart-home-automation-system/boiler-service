package cloud.cholewa.boiler.model;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class DeviceStatus {
    private boolean isWorking;
    //HAS-571, the furnace alone: whether it fires, from the power of its output - null while not known
    private Boolean burning;
    private LastMessage lastMessage;
}
