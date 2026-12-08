package cloud.cholewa.boiler.config;

import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

//HAS-573: the database holds the history of the furnace alone, so a database that is down when the pod starts must not
//keep the service from controlling the furnace and the pumps - with the Recreate strategy the old pod is already gone.
//A migration that fails is an ERROR and the service starts without it: once V1 was applied, the history only pauses
//until the database answers (FurnaceStateRecorder retries with every pass). The other side, accepted: a broken later
//migration shows as this ERROR and as stores that fail, not as a pod that does not start
@Slf4j
@Configuration
public class FlywayConfig {

    @Bean
    FlywayMigrationStrategy migrationThatNeverStopsTheStart() {
        return FlywayConfig::migrate;
    }

    static void migrate(final Flyway flyway) {
        try {
            flyway.migrate();
        } catch (final FlywayException exception) {
            log.error("The migrations of the database were not applied, the service starts without its history: {}",
                exception.toString());
        }
    }
}
