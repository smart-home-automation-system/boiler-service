package cloud.cholewa.boiler.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.boot.convert.DurationUnit;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/**
 * When the power of a hung Pro 4 is cut through its power guard (HAS-559, HAS-560, epic HAS-556).<br>
 * {@code enabled} - whether the guard is switched: a due cut carried out, a guard found off switched back on.
 * {@code false} (the default) is a dry run that only reports what it would do; the manifest of the cluster
 * says {@code true}.<br>
 * {@code silentPasses} - how many passes in a row the Pro 4 has to say nothing at all to every call.<br>
 * {@code warmUp} - how long the pod runs before it may decide anything: the silence it has seen so far is
 * too short to judge.<br>
 * {@code secondAttemptAfter} / {@code thirdAttemptAfter} - the wait after the first and after the second
 * attempt of one outage.<br>
 * A bare duration is minutes: without the unit it would bind as milliseconds.
 */
@Validated
@ConfigurationProperties(prefix = "boiler.power-guard")
public record PowerGuardProperties(
    @DefaultValue("false") boolean enabled,
    @Min(3) @Max(10) @DefaultValue("3") int silentPasses,
    @NotNull @DurationMin(minutes = 5) @DurationMax(hours = 1)
    @DurationUnit(ChronoUnit.MINUTES) @DefaultValue("5m") Duration warmUp,
    @NotNull @DurationMin(minutes = 10) @DurationMax(hours = 6)
    @DurationUnit(ChronoUnit.MINUTES) @DefaultValue("10m") Duration secondAttemptAfter,
    @NotNull @DurationMin(minutes = 10) @DurationMax(hours = 6)
    @DurationUnit(ChronoUnit.MINUTES) @DefaultValue("30m") Duration thirdAttemptAfter
) {
}
