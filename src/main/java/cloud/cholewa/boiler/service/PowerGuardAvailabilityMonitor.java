package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.config.ShellyMonitorProperties;
import cloud.cholewa.commons.notification.NotificationPublisher;
import org.springframework.stereotype.Service;

import java.time.Clock;

/**
 * The monitor of the power guard of the boiler room (HAS-558): the Shelly Plus 1PM in front of the Pro 4,
 * whose relay can cut the power of a hung Pro 4. The guard drives nothing in the house by itself - while it
 * fails calls the furnace is still controlled, but a hung Pro 4 can no longer be restarted by the service.
 * The rules and the limits are those of the Pro 4 ({@code boiler.shelly-monitor.*}).
 */
@Service
public class PowerGuardAvailabilityMonitor extends DeviceAvailabilityMonitor {

    private static final MonitoredDevice DEVICE = new MonitoredDevice(
        "The power guard of the boiler room",
        "the power guard of the boiler room",
        " The Shelly of the furnace cannot be restarted automatically."
    );

    public PowerGuardAvailabilityMonitor(
        final NotificationPublisher notificationPublisher,
        final ShellyMonitorProperties properties,
        final Clock clock
    ) {
        super(notificationPublisher, properties, clock, DEVICE);
    }
}
