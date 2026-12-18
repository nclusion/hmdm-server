package com.hmdm.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.notification.persistence.NotificationDAO;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.notification.persistence.mapper.NotificationMapper;
import com.hmdm.notification.rest.NotificationResource;
import com.hmdm.rest.json.Response;
import org.apache.log4j.Level;
import org.junit.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class PollingLoggingTest extends PushLogCapture {
    @Test
    public void staleQueueEntriesAreLoggedAndNeverMarkedDeliveredOnEitherRead() {
        PushMessage expired = new PushMessage();
        expired.setCorrelationId(ID);
        expired.setDeadline(BigDecimal.TEN);
        PushMessage fresh = new PushMessage("broadcast", CONTENT, 987654);
        fresh.setDeadline(new BigDecimal("10.000000001"));
        fresh.setId(9);
        PushMessage admin = new PushMessage("synthetic-legacy", CONTENT, 987654);
        admin.setId(10);
        List<List<?>> marked = new java.util.ArrayList<>();
        NotificationMapper mapper = proxy(NotificationMapper.class, (self, method, args) -> {
            if ("markMessagesAsDelivered".equals(method.getName())) {
                marked.add((List<?>) args[0]);
                return null;
            }
            assertEquals(new BigDecimal("10.000000000"), args[1]);
            return Arrays.asList(expired, fresh, admin);
        });
        PushTestClock clock = new PushTestClock();
        clock.atDeadline();
        NotificationDAO queue = new NotificationDAO(mapper, new PushExpiry(clock));
        assertEquals(Arrays.asList(fresh, admin), queue.getPendingMessagesForDelivery(DEVICE));
        assertEquals(Arrays.asList(fresh, admin), queue.getPendingMessagesForDelivery(987654));
        assertEquals(Arrays.asList(Arrays.asList(9, 10), Arrays.asList(9, 10)), marked);
        expect(Level.WARN, ID + " stage=POLL transport=POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
        expect(Level.WARN, ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test
    public void reconnectOnlyReturnsWorkerMessageBeforeItsOriginalDeadline() throws Exception {
        PushTestClock clock = new PushTestClock();
        PushMessage worker = new PushMessage("broadcast", "synthetic-worker", 987654);
        worker.setDeadline(PushTestClock.DEADLINE);
        worker.setCorrelationId(ID);
        PushMessage admin = new PushMessage("admin", null, 987654);
        NotificationDAO queue = new NotificationDAO(null) {
            @Override public List<PushMessage> getPendingMessagesForDelivery(String number) {
                return Arrays.asList(worker, admin);
            }
        };
        NotificationResource polling = new NotificationResource(new Devices(), queue, new PushExpiry(clock));
        ObjectMapper json = new ObjectMapper();
        String unchanged = "{\"messageType\":\"admin\",\"payload\":null}";
        assertEquals("[{\"messageType\":\"broadcast\",\"payload\":\"synthetic-worker\"}," + unchanged + "]",
                json.writeValueAsString(polling.getPushMessages(DEVICE).getData()));
        clock.atDeadline();
        assertEquals("[" + unchanged + "]", json.writeValueAsString(polling.getPushMessages(DEVICE).getData()));
        clock.afterDeadline();
        assertEquals("[" + unchanged + "]", json.writeValueAsString(polling.getPushMessages(DEVICE).getData()));
        expect(Level.WARN, ID + " stage=POLL transport=POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test
    public void pollingRechecksEarlierMessagesAfterBuildingTheRestOfTheBatch() {
        PushTestClock clock = new PushTestClock();
        PushMessage worker = new PushMessage("broadcast", CONTENT, 987654);
        worker.setDeadline(PushTestClock.DEADLINE);
        worker.setCorrelationId(ID);
        PushMessage admin = new PushMessage("admin", null, 987654) {
            @Override public String getPayload() {
                clock.atDeadline();
                return null;
            }
        };
        NotificationDAO queue = new NotificationDAO(null) {
            @Override public List<PushMessage> getPendingMessagesForDelivery(String number) {
                return Arrays.asList(worker, admin);
            }
        };
        NotificationResource polling = new NotificationResource(new Devices(), queue, new PushExpiry(clock));
        assertEquals(1, ((List<?>) polling.getPushMessages(DEVICE).getData()).size());
        expect(Level.WARN, ID + " stage=POLL transport=POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
        expectAbsent(ID + " stage=POLL transport=POLLING targetCount=1 outcome=RETURNED");
    }

    @Test
    public void pollingKeepsEachIdIncludingLegacyRowsAndHidesLookupFailures() {
        PushMessage queued = new PushMessage("synthetic-type", CONTENT, 987654);
        queued.setCorrelationId(ID);
        PushMessage legacy = new PushMessage("synthetic-legacy", CONTENT, 987654);
        NotificationDAO queue = new NotificationDAO(null) {
            @Override public List<PushMessage> getPendingMessagesForDelivery(String number) {
                if (!DEVICE.equals(number)) {
                    throw new IllegalStateException(CONTENT);
                }
                return Arrays.asList(queued, legacy);
            }
        };
        NotificationResource polling = new NotificationResource(new Devices(), queue, new PushExpiry());
        Response result = polling.getPushMessages(DEVICE);
        assertEquals(2, ((List<?>) result.getData()).size());
        expect(Level.INFO, ID + " stage=POLL transport=POLLING targetCount=1 outcome=RETURNED");
        expect(Level.INFO, legacy.getCorrelationId() + " stage=POLL");
        assertNotEquals(Response.ResponseStatus.OK, polling.getPushMessages("synthetic-error").getStatus());
        expect(Level.ERROR, "stage=POLL transport=POLLING outcome=FAILED errorCode=LOOKUP_FAILED");
    }
}
