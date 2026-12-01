package cloud.cholewa.boiler.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.Getter;

//the power guard of the boiler room as last read (HAS-558): "output" is its relay - on while it feeds the Pro 4
@Getter
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PowerGuardReply {
    private boolean output;
    private LastMessageReply lastMessage;
}
