package cloud.cholewa.boiler.config;

import cloud.cholewa.boiler.model.DeviceStatus;
import lombok.Data;
import org.springframework.context.annotation.Configuration;

@Data
@Configuration
public class BoilerConfig {
    private final DeviceStatus furnace = DeviceStatus.builder().build();
    private final DeviceStatus water = DeviceStatus.builder().build();
    private final DeviceStatus heating = DeviceStatus.builder().build();
    //the power guard in front of the Pro 4 (HAS-558): "working" is its relay - on while it feeds the Pro 4
    private final DeviceStatus powerGuard = DeviceStatus.builder().build();
}
