package cloud.cholewa.boiler.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(PowerGuardProperties.class)
public class PowerGuardConfig {
}
