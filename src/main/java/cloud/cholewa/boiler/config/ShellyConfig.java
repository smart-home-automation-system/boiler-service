package cloud.cholewa.boiler.config;

import cloud.cholewa.boiler.model.BoilerDeviceType;
import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.util.UriBuilder;

@Getter
@Configuration
public class ShellyConfig {

    private static final String RELAY_PATH = "relay/";
    private static final String SWITCH_STATUS_PATH = "rpc/Switch.GetStatus";
    private static final String SWITCH_SET_PATH = "rpc/Switch.Set";

    @Value("${shelly.actor.pro.boiler.host}")
    private String boilerHost;
    @Value("${shelly.actor.pro.boiler.port}")
    private int boilerPort;
    @Value("${shelly.actor.pro.boiler.relay.furnace}")
    private String relayFurnace;
    @Value("${shelly.actor.pro.boiler.relay.hot-water}")
    private String relayWaterPump;
    @Value("${shelly.actor.pro.boiler.relay.heating}")
    private String relayHeating;
    //the power guard of the Pro 4 (HAS-558): a Plus 1PM, one switch, reached by its address like the Pro 4 -
    //no MQTT and no registry entry, on purpose
    @Value("${shelly.actor.plus.guard.host}")
    private String guardHost;
    @Value("${shelly.actor.plus.guard.port}")
    private int guardPort;

    public UriBuilder getGuardStatusUriBuilder(final UriBuilder uriBuilder) {
        return uriBuilder.scheme("http").host(guardHost).port(guardPort).path(SWITCH_STATUS_PATH).queryParam("id", 0);
    }

    //HAS-560: the relay of the guard is switched by the decision on the power of the Pro 4 alone
    public UriBuilder getGuardSetUriBuilder(final UriBuilder uriBuilder) {
        return uriBuilder.scheme("http").host(guardHost).port(guardPort).path(SWITCH_SET_PATH).queryParam("id", 0);
    }

    public UriBuilder getControlUriBuilder(final UriBuilder uriBuilder, BoilerDeviceType boilerDeviceType) {
        return switch (boilerDeviceType) {
            case HOT_WATER -> uriBuilder.scheme("http").host(boilerHost).port(boilerPort).path(RELAY_PATH + relayWaterPump);
            case HEATING -> uriBuilder.scheme("http").host(boilerHost).port(boilerPort).path(RELAY_PATH + relayHeating);
            case FURNACE -> uriBuilder.scheme("http").host(boilerHost).port(boilerPort).path(RELAY_PATH + relayFurnace);
        };
    }

    public UriBuilder getStatusUriBuilder(final UriBuilder uriBuilder, final BoilerDeviceType boilerDeviceType) {
        return switch (boilerDeviceType) {
            case HOT_WATER ->
                uriBuilder.scheme("http").host(boilerHost).port(boilerPort).path(SWITCH_STATUS_PATH).queryParam("id", relayWaterPump);
            case HEATING ->
                uriBuilder.scheme("http").host(boilerHost).port(boilerPort).path(SWITCH_STATUS_PATH).queryParam("id", relayHeating);
            case FURNACE ->
                uriBuilder.scheme("http").host(boilerHost).port(boilerPort).path(SWITCH_STATUS_PATH).queryParam("id", relayFurnace);
        };
    }
}
