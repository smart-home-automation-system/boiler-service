package cloud.cholewa.boiler.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DeviceStatusReply {
    private boolean isWorking;
    //HAS-571: the furnace alone, left out while not known and for the pumps - unknown is never "not burning"
    private Boolean burning;
    private LastMessageReply lastMessageReply;
}
