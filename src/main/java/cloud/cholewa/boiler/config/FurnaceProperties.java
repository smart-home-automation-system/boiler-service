package cloud.cholewa.boiler.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How a burning furnace is told from one that is only enabled (HAS-571).<br>
 * {@code burningFrom} - the power in watts at and above which output 0 of the Pro 4 - the enable input of the
 * furnace - means the burner is on. Enabled and idle the output draws about 1.5 W, burning about 12 W (the logs of
 * 2026-11-18 - 2026-12-02), so the bounds keep the threshold between the two.
 */
@Validated
@ConfigurationProperties(prefix = "boiler.furnace")
public record FurnaceProperties(
    @Min(3) @Max(11) @DefaultValue("8") int burningFrom
) {
}
