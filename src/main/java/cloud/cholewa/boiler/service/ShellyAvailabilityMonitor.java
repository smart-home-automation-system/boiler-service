package cloud.cholewa.boiler.service;

import cloud.cholewa.boiler.config.ShellyMonitorProperties;
import cloud.cholewa.commons.notification.NotificationPublisher;
import org.springframework.stereotype.Service;

import java.time.Clock;

/**
 * The monitor of the Shelly Pro 4 that drives the furnace and both pumps (HAS-109): the household is
 * told when its calls keep failing, because then the furnace and the pumps stay as they were left.
 */
@Service
public class ShellyAvailabilityMonitor extends DeviceAvailabilityMonitor {

    private static final MonitoredDevice DEVICE = new MonitoredDevice(
        "The Shelly in the boiler room",
        "the boiler room Shelly",
        " The furnace and the pumps may not be controlled."
    );

    public ShellyAvailabilityMonitor(
        final NotificationPublisher notificationPublisher,
        final ShellyMonitorProperties properties,
        final Clock clock
    ) {
        super(notificationPublisher, properties, clock, DEVICE);
    }
}
