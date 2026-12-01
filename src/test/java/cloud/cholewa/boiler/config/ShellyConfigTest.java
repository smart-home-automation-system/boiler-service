package cloud.cholewa.boiler.config;

import cloud.cholewa.boiler.model.BoilerDeviceType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class ShellyConfigTest {

    private final ShellyConfig sut = new ShellyConfig();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(sut, "boilerHost", "192.168.1.10");
        ReflectionTestUtils.setField(sut, "boilerPort", 80);
        ReflectionTestUtils.setField(sut, "relayFurnace", "0");
        ReflectionTestUtils.setField(sut, "relayWaterPump", "1");
        ReflectionTestUtils.setField(sut, "relayHeating", "2");
        ReflectionTestUtils.setField(sut, "guardHost", "192.168.1.11");
        ReflectionTestUtils.setField(sut, "guardPort", 80);
    }

    @ParameterizedTest
    @EnumSource(BoilerDeviceType.class)
    void should_return_correct_control_uri(final BoilerDeviceType type) {
        UriComponentsBuilder uriBuilder = UriComponentsBuilder.newInstance();

        sut.getControlUriBuilder(uriBuilder, type);
        URI result = uriBuilder.build().toUri();

        String expectedRelay = switch (type) {
            case FURNACE -> "0";
            case HOT_WATER -> "1";
            case HEATING -> "2";
        };

        assertThat(result.getScheme()).isEqualTo("http");
        assertThat(result.getHost()).isEqualTo("192.168.1.10");
        assertThat(result.getPath()).isEqualTo("/relay/" + expectedRelay);
    }

    @ParameterizedTest
    @EnumSource(BoilerDeviceType.class)
    void should_return_correct_status_uri(final BoilerDeviceType type) {
        UriComponentsBuilder uriBuilder = UriComponentsBuilder.newInstance();

        sut.getStatusUriBuilder(uriBuilder, type);
        URI result = uriBuilder.build().toUri();

        String expectedRelay = switch (type) {
            case FURNACE -> "0";
            case HOT_WATER -> "1";
            case HEATING -> "2";
        };

        assertThat(result.getScheme()).isEqualTo("http");
        assertThat(result.getHost()).isEqualTo("192.168.1.10");
        assertThat(result.getPath()).isEqualTo("/rpc/Switch.GetStatus");
        assertThat(result.getQuery()).isEqualTo("id=" + expectedRelay);
    }

    //HAS-558: the one switch of the Plus 1PM in front of the Pro 4, read and never switched
    @Test
    void should_return_the_status_uri_of_the_power_guard() {
        UriComponentsBuilder uriBuilder = UriComponentsBuilder.newInstance();

        sut.getGuardStatusUriBuilder(uriBuilder);
        URI result = uriBuilder.build().toUri();

        assertThat(result.getScheme()).isEqualTo("http");
        assertThat(result.getHost()).isEqualTo("192.168.1.11");
        assertThat(result.getPort()).isEqualTo(80);
        assertThat(result.getPath()).isEqualTo("/rpc/Switch.GetStatus");
        assertThat(result.getQuery()).isEqualTo("id=0");
    }
}
