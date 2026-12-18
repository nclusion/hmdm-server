package com.hmdm.notification;

import com.google.inject.Guice;
import com.hmdm.notification.guice.module.NotificationTaskModule;
import com.hmdm.notification.persistence.NotificationDAO;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.rest.json.DeviceLookupItem;
import com.hmdm.rest.resource.ConfigurationResource;
import com.hmdm.rest.resource.DeviceResource;
import org.apache.log4j.Level;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class PushServiceLoggingTest extends PushLogCapture {
    private final ConfigurationDAO configurations = new ConfigurationDAO(null, null, null, null, "", null) {
        @Override public Configuration getConfigurationById(Integer id) { return new Configuration(); }
    };

    @Test
    public void timeSpentPublishingDoesNotStartANewLifetimeInTheOfflineQueue() {
        PushTestClock clock = new PushTestClock();
        List<PushMessage> stored = new ArrayList<>();
        NotificationDAO queue = new NotificationDAO(null) {
            @Override public int send(PushMessage message) {
                stored.add(message);
                return 1;
            }
        };
        PushSender mqtt = new PushSender() {
            @Override public void init() {}
            @Override public int send(PushMessage message) {
                clock.atDeadline();
                return 0;
            }
        };
        PushService service = new PushService(mqtt, new PushSenderPolling(queue, new PushExpiry(clock)), null, null);
        PushMessage message = new PushMessage("broadcast", CONTENT, 987654);
        message.setDeadline(PushTestClock.DEADLINE);
        message.setCorrelationId(ID);
        assertEquals(0, service.send(message));
        assertTrue(stored.isEmpty());
        expect(Level.WARN, ID + " stage=QUEUE transport=POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
        PushMessage admin = new PushMessage("admin", null, 987654);
        assertEquals(1, service.send(admin));
        assertEquals(java.util.Collections.singletonList(admin), stored);
    }

    @Test
    public void configurationFanOutSharesOneIdAcrossBothTransports() {
        DeviceDAO devices = new DeviceDAO(null, null, Guice.createInjector(), null, 0) {
            @Override public List<Device> getDeviceIdsByConfigurationId(int id) {
                return Arrays.asList(device(), device());
            }
            @Override public Device getDeviceById(Integer id) { return device(); }
        };
        List<String> stored = new ArrayList<>();
        PushSenderPolling polling = new PushSenderPolling(new NotificationDAO(null) {
            @Override public int send(PushMessage message) {
                stored.add(message.getCorrelationId());
                return 1;
            }
        });
        PushSenderMqtt mqtt = new PushSenderMqtt("synthetic-broker", "", false, "", 0, null, null, null, new PushExpiry());
        PushService service = new PushService(mqtt, polling, configurations, devices);
        service.notifyDevicesOnUpdate(123456);
        service.notifyDeviceOnApplicationSettingUpdate(987654);
        assertEquals(3, stored.size());
        assertEquals(stored.get(0), stored.get(1));
        assertNotEquals(stored.get(0), stored.get(2));
        for (String id : stored) {
            expect(Level.WARN, id + " stage=PUBLISH");
            expect(Level.INFO, id + " stage=QUEUE transport=POLLING targetCount=1 outcome=QUEUED");
        }
    }

    @Test
    public void queueAndRetentionFailuresDoNotPropagateRawDiagnostics() {
        NotificationDAO queue = new NotificationDAO(null) {
            @Override public int send(PushMessage message) { throw new IllegalStateException(CONTENT); }
            @Override public void purgeMessages(int pending, int delivered) { throw new IllegalStateException(CONTENT); }
        };
        PushSenderMqtt mqtt = new PushSenderMqtt("", "", false, "", 0, null, null, null, new PushExpiry());
        PushService service = new PushService(mqtt, new PushSenderPolling(queue), null, null);
        PushMessage message = new PushMessage("synthetic-type", CONTENT, 987654);
        message.setCorrelationId(ID);
        RuntimeException failure = assertThrows(RuntimeException.class, () -> service.send(message));
        assertFalse(failure.toString().contains("synthetic"));
        assertNull(failure.getCause());
        expect(Level.ERROR, ID + " stage=QUEUE");
        new NotificationTaskModule.MessagePurgeWorker(queue).run();
        expect(Level.ERROR, "errorCode=PURGE_FAILED");
    }

    @Test
    public void deviceResourceKeepsAccessAndQueueFailuresPrivate() {
        asAdmin();
        Device target = device();
        target.setCustomerId(654321);
        DeviceMapper mapper = proxy(DeviceMapper.class, (self, method, args) -> target);
        DeviceDAO devices = new DeviceDAO(mapper, null, Guice.createInjector(), null, 0);
        List<String> attempts = new ArrayList<>();
        NotificationDAO queue = new NotificationDAO(null) {
            @Override public int send(PushMessage message) {
                attempts.add(message.getCorrelationId());
                throw new IllegalStateException(CONTENT);
            }
        };
        PushSenderMqtt mqtt = new PushSenderMqtt("", "", false, "", 0, null, null, null, new PushExpiry());
        PushService service = new PushService(mqtt, new PushSenderPolling(queue), null, devices);
        DeviceResource resource = new DeviceResource(devices, null, service, null, null, null);

        assertEquals("error.internal.server", resource.notifyDevicesOnUpdate(target.getId()).getMessage());
        assertTrue(attempts.isEmpty());
        expect(Level.ERROR, "stage=SETTINGS transport=INTERNAL targetCount=1 outcome=FAILED errorCode=FORBIDDEN");

        target.setCustomerId(123456);
        assertEquals("error.internal.server", resource.notifyDevicesOnUpdate(target.getId()).getMessage());
        assertEquals(1, attempts.size());
        expect(Level.ERROR, attempts.get(0) + " stage=QUEUE");
    }

    private final ConfigurationDAO failingLookup = new ConfigurationDAO(null, null, null, null, "", null) {
        @Override public Configuration getConfigurationByName(String name) { return null; }
        @Override public void updateConfiguration(Configuration configuration) {}
        @Override public Configuration getConfigurationById(Integer id) { throw new IllegalStateException(CONTENT); }
    };

    @Test
    public void configurationResourceKeepsNotificationLookupFailurePrivate() {
        asAdmin();
        Configuration configuration = new Configuration();
        configuration.setId(987654);
        configuration.setName("synthetic-configuration");
        PushService service = new PushService(null, null, failingLookup, null);
        ConfigurationResource resource = new ConfigurationResource(failingLookup, null, service, null, null, "");
        assertEquals("error.internal.server", resource.updateConfiguration(configuration).getMessage());
        expect(Level.ERROR, "stage=SETTINGS transport=INTERNAL outcome=FAILED errorCode=LOOKUP_FAILED");
    }

    @Test
    public void autocompleteFailureOmitsTheTypedDeviceNumber() {
        DeviceDAO devices = new DeviceDAO(null, null, Guice.createInjector(), null, 0) {
            @Override public List<DeviceLookupItem> findDevices(String filter, int limit) {
                throw new IllegalStateException(CONTENT);
            }
        };
        DeviceResource resource = new DeviceResource(devices, null, null, null, null, null);
        assertEquals("error.internal.server", resource.getDevicesForAutocomplete(DEVICE).getMessage());
        expect(Level.ERROR, "stage=ADMIN transport=HTTP outcome=FAILED errorCode=LOOKUP_FAILED");
    }
}
