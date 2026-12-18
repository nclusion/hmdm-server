package com.hmdm.notification;

import com.google.inject.Guice;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.domain.Device;
import com.hmdm.plugins.messaging.persistence.MessagingDAO;
import com.hmdm.plugins.messaging.persistence.domain.Message;
import com.hmdm.plugins.messaging.rest.MessagingResource;
import com.hmdm.plugins.messaging.rest.json.SendRequest;
import com.hmdm.plugins.push.guice.module.PushScheduleTaskModule;
import com.hmdm.plugins.push.persistence.PushDAO;
import com.hmdm.plugins.push.persistence.PushScheduleDAO;
import com.hmdm.plugins.push.persistence.domain.PluginPushMessage;
import com.hmdm.plugins.push.persistence.domain.PluginPushSchedule;
import com.hmdm.plugins.push.rest.PushResource;
import com.hmdm.plugins.push.rest.json.PushMessageFilter;
import com.hmdm.plugins.push.rest.json.PushSendRequest;
import org.apache.log4j.Level;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class AdminPushLoggingTest extends PushLogCapture {
    private boolean fail;
    private final List<PushMessage> sent = new ArrayList<>();
    private final PushService service = new PushService(null, null, null, null) {
        @Override public int send(PushMessage message) {
            sent.add(message);
            if (fail) throw new IllegalStateException(CONTENT);
            return 0;
        }
    };
    private final DeviceDAO devices = new DeviceDAO(null, null, Guice.createInjector(), null, 0) {
        @Override public Device getDeviceByNumber(String number) {
            return DEVICE.equals(number) ? device() : null;
        }
    };
    private final PushDAO history = new PushDAO(null) {
        @Override public void insertMessage(PluginPushMessage message) {}
        @Override public void insertRawMessage(PluginPushMessage message) {}
        @Override public List<PluginPushMessage> findAll(PushMessageFilter filter) {
            throw new IllegalStateException(CONTENT);
        }
    };
    private final PushResource api = new PushResource(history, new PushScheduleDAO(null), null, devices, service, null);

    @Test
    public void immediateScheduledAndTextSendsCorrelateSuccessAndFailure() {
        asAdmin();
        PushSendRequest push = new PushSendRequest();
        push.setMessageType("synthetic-type");
        push.setPayload(CONTENT);
        push.setScope("device");
        push.setDeviceNumber(DEVICE);
        PluginPushSchedule task = new PluginPushSchedule();
        task.setMessageType("synthetic-type");
        task.setCustomerId(123456);
        task.setDeviceId(987654);
        task.setDeviceNumber(DEVICE);
        task.setPayload(CONTENT);
        task.setScope("device");
        PushScheduleTaskModule scheduler = new PushScheduleTaskModule(history, null, null, service, null);
        MessagingDAO messages = new MessagingDAO(null) {
            @Override public void insertMessage(Message message) {}
        };
        MessagingResource textApi = new MessagingResource(messages, null, devices, service, null);
        SendRequest text = new SendRequest();
        text.setMessage("synthetic-body");
        text.setScope("device");
        text.setDeviceNumber(DEVICE);
        for (boolean failing : new boolean[]{false, true}) {
            fail = failing;
            sent.clear();
            api.sendMessage(push);
            scheduler.sendScheduledMessage(task);
            textApi.sendMessage(text);
            assertEquals(3, sent.size());
            assertEquals(CONTENT, sent.get(0).getPayload());
            assertEquals(CONTENT, sent.get(1).getPayload());
            assertTrue(sent.get(2).getPayload().contains("synthetic-body"));
            for (PushMessage message : sent) {
                expect(fail ? Level.ERROR : Level.INFO, message.getCorrelationId() + " stage=");
            }
        }
        push.setDeviceNumber("synthetic-unknown");
        text.setDeviceNumber("synthetic-unknown");
        assertEquals("Attempt to send Push message to wrong device number synthetic-unknown",
                api.sendMessage(push).getMessage());
        assertEquals("Attempt to send message to wrong device number synthetic-unknown",
                textApi.sendMessage(text).getMessage());
        expect(Level.ERROR, "errorCode=INVALID_TARGET");
        task.setMin("synthetic-mask");
        api.saveTask(task);
        expect(Level.ERROR, "errorCode=SCHEDULE_FAILED");
        PushMessageFilter filter = new PushMessageFilter();
        filter.setMessageFilter("synthetic-filter");
        api.getMessages(filter);
        expect(Level.ERROR, "errorCode=HISTORY_FAILED");
    }

    @Test
    public void formattingAdministrativeRecordsDoesNotDiscloseContent() {
        PluginPushSchedule task = new PluginPushSchedule();
        task.setPayload(CONTENT);
        task.setDeviceNumber(DEVICE);
        PluginPushMessage push = new PluginPushMessage();
        push.setPayload(CONTENT);
        Message text = new Message();
        text.setMessage(CONTENT);
        assertFalse((task.toString() + push + text).contains("synthetic"));
    }

    @Test
    public void historyDeletesStillPropagateFailures() {
        asAdmin();
        PushDAO pushes = new PushDAO(null) {
            @Override public void deleteMessage(int id) { throw new IllegalStateException(CONTENT); }
        };
        MessagingDAO texts = new MessagingDAO(null) {
            @Override public void deleteMessage(int id) { throw new IllegalStateException(CONTENT); }
        };
        PushResource push = new PushResource(pushes, null, null, null, null, null);
        MessagingResource text = new MessagingResource(texts, null, null, null, null);
        RuntimeException first = assertThrows(RuntimeException.class, () -> push.removeMessage(1));
        RuntimeException second = assertThrows(RuntimeException.class, () -> text.removeDevice(1));
        for (RuntimeException failure : new RuntimeException[]{first, second}) {
            assertFalse(failure.toString().contains("synthetic"));
            assertNull(failure.getCause());
        }
    }

    @Test
    public void failedTaskLookupStopsTheSchedulingPass() {
        PluginPushSchedule next = new PluginPushSchedule();
        next.setScope("device");
        PushScheduleDAO schedules = new PushScheduleDAO(null) {
            @Override public List<PluginPushSchedule> findMatchingTime() {
                return java.util.Arrays.asList(new PluginPushSchedule(), next);
            }
        };
        new PushScheduleTaskModule(history, null, schedules, service, null).sendScheduledMessages();
        assertTrue(sent.isEmpty());
        expect(Level.ERROR, "errorCode=SCHEDULE_FAILED");
    }

    @Test
    public void throwingGroupLookupKeepsTheTaskIdAndStopsThePass() {
        PluginPushSchedule group = new PluginPushSchedule();
        group.setScope("group");
        group.setCustomerId(123456);
        group.setGroupId(987654);
        PluginPushSchedule next = new PluginPushSchedule();
        next.setScope("device");
        PushScheduleDAO schedules = new PushScheduleDAO(null) {
            @Override public List<PluginPushSchedule> findMatchingTime() {
                return java.util.Arrays.asList(group, next);
            }
        };
        Devices lookup = new Devices() {
            @Override public List<Device> getAllGroupDevices(int groupId, int customerId) {
                throw new IllegalStateException(CONTENT);
            }
        };
        PushScheduleTaskModule scheduler = new PushScheduleTaskModule(history, lookup, schedules, service, null) {
            @Override protected String newCorrelationId() { return ID; }
        };
        scheduler.sendScheduledMessages();
        assertTrue(sent.isEmpty());
        String event = "correlationId=" + ID + " stage=SCHEDULE transport=INTERNAL outcome=FAILED errorCode=SCHEDULE_FAILED";
        expect(Level.ERROR, event);
        PushLog.Failure failure = assertThrows(PushLog.Failure.class, () -> scheduler.sendScheduledMessage(group));
        assertNull(failure.getCause());
        assertEquals(event, failure.getMessage());
    }
}
