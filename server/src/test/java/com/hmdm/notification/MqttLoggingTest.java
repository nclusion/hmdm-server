package com.hmdm.notification;

import com.hmdm.notification.guice.module.NotificationMqttTaskModule;
import com.hmdm.notification.persistence.NotificationDAO;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.domain.Device;
import com.hmdm.util.BackgroundTaskRunnerService;
import org.apache.log4j.Level;
import org.eclipse.paho.client.mqttv3.IMqttClient;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.logging.LoggerFactory;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.Assert.*;

public class MqttLoggingTest extends PushLogCapture {
    private final PushMessage message = new PushMessage("synthetic-type", CONTENT, 987654);

    @Test
    public void directPublishRechecksAfterLookupAndKeepsAdministrativeDelivery() {
        PushTestClock clock = new PushTestClock();
        message.setCorrelationId(ID);
        message.setDeadline(PushTestClock.DEADLINE);
        List<String> published = new ArrayList<>();
        Devices devices = new Devices() {
            @Override public Device getDeviceById(Integer id) {
                if (!published.isEmpty()) clock.atDeadline();
                return device();
            }
        };
        PushSenderMqtt sender = new PushSenderMqtt("synthetic-broker", "", false, "",
                0, null, null, devices, new PushExpiry(clock)) {
            @Override IMqttClient createClient() {
                return proxy(IMqttClient.class, (self, method, args) -> {
                    if ("isConnected".equals(method.getName())) return true;
                    if ("publish".equals(method.getName())) published.add(args[1].toString());
                    return null;
                });
            }
        };
        sender.init();
        sender.send(message);
        sender.send(message);
        sender.send(new PushMessage("admin", null, 987654));
        assertEquals(java.util.Arrays.asList("{messageType: \"synthetic-type\", payload: " + CONTENT + "}",
                "{messageType: \"admin\"}"), published);
        expect(Level.WARN, ID + " stage=PUBLISH transport=MQTT targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test(timeout = 5000)
    public void delayedPublishDropsStaleEnvelopesWithoutDelayingTheNextFreshOne() {
        PushTestClock clock = new PushTestClock();
        PushExpiry expiry = new PushExpiry(clock);
        MqttThrottledSender worker = new MqttThrottledSender(60000, expiry);
        List<String> published = new ArrayList<>();
        BackgroundTaskRunnerService runner = new BackgroundTaskRunnerService() {
            @Override public void submitTask(Runnable task) { /* drain after advancing the clock */ }
        };
        PushSenderMqtt sender = new PushSenderMqtt("synthetic-broker", "", false, "",
                60000, worker, runner, new Devices(), expiry) {
            @Override IMqttClient createClient() {
                return proxy(IMqttClient.class, (self, method, args) -> {
                    if ("isConnected".equals(method.getName())) return true;
                    if ("publish".equals(method.getName())) {
                        published.add(args[1].toString());
                        Thread.currentThread().interrupt();
                    }
                    return null;
                });
            }
        };
        sender.init();
        message.setCorrelationId(ID);
        message.setDeadline(PushTestClock.DEADLINE);
        sender.send(message);
        PushMessage fresh = new PushMessage("fresh", null, 987654);
        fresh.setDeadline(java.math.BigDecimal.valueOf(11));
        sender.send(fresh);
        clock.atDeadline();
        try {
            worker.run();
        } finally {
            Thread.interrupted();
        }
        assertEquals(java.util.Collections.singletonList("{messageType: \"fresh\"}"), published);
        expect(Level.INFO, ID + " stage=DELAYED_PUBLISH transport=MQTT targetCount=1 outcome=QUEUED");
        expect(Level.WARN, ID + " stage=DELAYED_PUBLISH transport=MQTT targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
        expectAbsent(ID + " stage=DELAYED_PUBLISH transport=MQTT targetCount=1 outcome=PUBLISHED");
    }

    @Test
    public void failedInitializationAndUnavailableClientHideBrokerAndCredentials() {
        message.setCorrelationId(ID);
        PushSenderMqtt sender = new PushSenderMqtt("synthetic-broker:invalid", "synthetic-agent",
                true, "synthetic-credential", 0, null, null, new Devices(), new PushExpiry());
        new NotificationMqttTaskModule("synthetic-broker", "1", false, "", "", sender).init();
        sender.send(message);
        expect(Level.ERROR, "errorCode=CONNECT_FAILED");
        expect(Level.WARN, ID + " stage=PUBLISH transport=MQTT targetCount=1 outcome=SKIPPED errorCode=UNAVAILABLE");
    }

    @Test(timeout = 5000)
    public void immediateAndDelayedPublishKeepTopicAndContentOnlyOnTheWire() {
        message.setCorrelationId(ID);
        for (boolean delayed : new boolean[]{false, true}) {
            MqttThrottledSender worker = new MqttThrottledSender(1);
            List<String> sent = new ArrayList<>();
            IMqttClient client = proxy(IMqttClient.class, (self, method, args) -> {
                if ("isConnected".equals(method.getName())) return true;
                if ("publish".equals(method.getName())) {
                    if (delayed) Thread.currentThread().interrupt();
                    MqttMessage mqtt = (MqttMessage) args[1];
                    sent.add(args[0] + ":" + mqtt);
                    if (sent.size() > 1) throw new MqttException(new IOException(CONTENT));
                }
                return null;
            });
            BackgroundTaskRunnerService runner = new BackgroundTaskRunnerService() {
                @Override public void submitTask(Runnable task) { /* run synchronously below */ }
            };
            PushSenderMqtt sender = new PushSenderMqtt("synthetic-broker", "", false, "",
                    delayed ? 1 : 0, worker, runner, new Devices(), new PushExpiry()) {
                @Override IMqttClient createClient() { return client; }
            };
            sender.init();
            for (int i = 0; i < 2; i++) {
                sender.send(message);
                if (delayed) {
                    try {
                        worker.run();
                    } finally {
                        Thread.interrupted();
                    }
                }
            }
            assertEquals(2, sent.size());
            assertEquals(DEVICE + ":{messageType: \"synthetic-type\", payload: " + CONTENT + "}", sent.get(0));
            String event = ID + " stage=" + (delayed ? "DELAYED_PUBLISH" : "PUBLISH")
                    + " transport=MQTT targetCount=1 outcome=";
            expect(Level.INFO, event + "PUBLISHED");
            expect(Level.ERROR, event + "FAILED errorCode=PUBLISH_FAILED");
        }
    }

    @Test
    public void interruptedEnqueueKeepsOriginalInterruptHandlingAndHidesMessage() {
        Thread.currentThread().interrupt();
        try {
            new MqttThrottledSender().send(new MqttEnvelope(DEVICE, new MqttMessage(CONTENT.getBytes()), ID));
            assertFalse(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        expect(Level.ERROR, ID + " stage=DELAYED_PUBLISH transport=MQTT targetCount=1 outcome=FAILED errorCode=INTERRUPTED");
    }

    @Test
    public void pahoDiagnosticsCannotBypassTheApplicationAppender() {
        Logger sink = Logger.getLogger("org.eclipse.paho.client.mqttv3.test");
        List<LogRecord> records = new ArrayList<>();
        Handler capture = new Handler() {
            @Override public void publish(LogRecord record) { records.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        java.util.logging.Level previous = sink.getLevel();
        boolean parents = sink.getUseParentHandlers();
        sink.setLevel(java.util.logging.Level.ALL);
        sink.setUseParentHandlers(false);
        sink.addHandler(capture);
        try {
            new PushSenderMqtt("synthetic-broker:invalid", "", false, "", 0, null, null, null, new PushExpiry()).init();
            org.eclipse.paho.client.mqttv3.logging.Logger client =
                    LoggerFactory.getLogger(LoggerFactory.MQTT_CLIENT_MSG_CAT, sink.getName());
            client.fine("client", "send", "{0}", new Object[]{CONTENT});
            client.severe("client", "send", DEVICE, null, new IOException(CONTENT));
            assertTrue(records.isEmpty());
        } finally {
            sink.removeHandler(capture);
            sink.setLevel(previous);
            sink.setUseParentHandlers(parents);
        }
    }

    @Test(timeout = 5000)
    public void delayedPublishReportsAClientThatDisconnectedWhileQueued() {
        MqttThrottledSender worker = new MqttThrottledSender(1);
        worker.setClient(proxy(IMqttClient.class, (self, method, args) -> {
            Thread.currentThread().interrupt();
            assertEquals("publish", method.getName());
            throw new MqttException(new IOException(CONTENT));
        }));
        worker.send(new MqttEnvelope(DEVICE, new MqttMessage(CONTENT.getBytes()), ID));
        try {
            worker.run();
        } finally {
            Thread.interrupted();
        }
        expect(Level.ERROR, ID + " stage=DELAYED_PUBLISH transport=MQTT targetCount=1 outcome=FAILED errorCode=PUBLISH_FAILED");
    }

    @Test
    public void lookupFailureAbortsSubmissionBeforePolling() {
        message.setCorrelationId(ID);
        Devices devices = new Devices() {
            @Override public Device getDeviceById(Integer id) { throw new IllegalStateException(CONTENT); }
        };
        PushSenderMqtt mqtt = new PushSenderMqtt("synthetic-broker", "", false, "", 0, null, null, devices, new PushExpiry()) {
            @Override IMqttClient createClient() {
                return proxy(IMqttClient.class, (self, method, args) -> "isConnected".equals(method.getName()));
            }
        };
        mqtt.init();
        PushSenderPolling polling = new PushSenderPolling(new NotificationDAO(null) {
            @Override public int send(PushMessage m) { fail("Must not enqueue after lookup failure"); return 0; }
        });
        PushService service = new PushService(mqtt, polling, null, null);
        RuntimeException failure = assertThrows(RuntimeException.class, () -> service.send(message));
        assertFalse(failure.toString().contains("synthetic"));
        assertNull(failure.getCause());
        expect(Level.ERROR, ID + " stage=PUBLISH transport=MQTT targetCount=1 outcome=FAILED errorCode=LOOKUP_FAILED");
    }
}
