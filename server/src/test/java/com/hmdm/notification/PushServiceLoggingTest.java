package com.hmdm.notification;

import com.google.inject.Guice;
import com.hmdm.notification.guice.module.NotificationTaskModule;
import com.hmdm.notification.persistence.NotificationDAO;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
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
        PushSenderMqtt mqtt = new PushSenderMqtt("synthetic-broker", "", false, "", 0, null, null, null);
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
        PushSenderMqtt mqtt = new PushSenderMqtt("", "", false, "", 0, null, null, null);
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
}
