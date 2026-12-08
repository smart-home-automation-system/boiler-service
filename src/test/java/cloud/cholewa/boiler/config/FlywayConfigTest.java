package cloud.cholewa.boiler.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

//HAS-573: a database that is down at the start never keeps the service from controlling the furnace
@ExtendWith(MockitoExtension.class)
class FlywayConfigTest {

    @Mock
    private Flyway flyway;

    @Test
    void should_apply_the_migrations() {
        new FlywayConfig().migrationThatNeverStopsTheStart().migrate(flyway);

        verify(flyway).migrate();
    }

    @Test
    void should_let_the_service_start_when_the_migrations_fail() {
        when(flyway.migrate()).thenThrow(new FlywayException("Unable to obtain connection from database"));

        assertThatNoException().isThrownBy(() -> new FlywayConfig().migrationThatNeverStopsTheStart().migrate(flyway));
    }
}
