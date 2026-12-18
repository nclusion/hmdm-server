package com.hmdm.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.notification.persistence.NotificationDAO;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.notification.persistence.mapper.NotificationMapper;
import com.hmdm.notification.rest.NotificationResource;
import com.hmdm.notification.rest.json.PlainPushMessage;
import com.hmdm.rest.json.Response;
import org.apache.log4j.Level;
import org.junit.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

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
        expectAbsent(ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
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

    private void assertOnlySecondReturned(Batch batch) {
        NotificationDAO queue = new NotificationDAO(null) {
            @Override public List<PushMessage> getPendingMessagesForDelivery(String number) {
                return Arrays.asList(batch.first, batch.second);
            }
        };
        NotificationResource polling = new NotificationResource(new Devices(), queue, new PushExpiry(batch.clock));
        List<?> result = (List<?>) polling.getPushMessages(DEVICE).getData();
        assertEquals(1, result.size());
        assertEquals("second", ((PlainPushMessage) result.get(0)).getMessageType());
        expect(Level.WARN, ID + " stage=POLL transport=POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test
    public void pollingJudgesBothDeadlinesAfterConversion() {
        Batch batch = new Batch();
        batch.advanceAfterConversion = true;
        assertOnlySecondReturned(batch);
        expectAbsent(ID + " stage=POLL transport=POLLING targetCount=1 outcome=RETURNED");
    }

    @Test
    public void pollingRechecksAfterSynchronousReturnLogging() throws Exception {
        if (!Level.INFO.isGreaterOrEqual(level)) return;
        Batch batch = new Batch();
        try (AutoCloseable ignored = onLog("outcome=RETURNED", batch.clock::atDeadline)) {
            assertOnlySecondReturned(batch);
        }
        expect(Level.INFO, ID + " stage=POLL transport=POLLING targetCount=1 outcome=RETURNED");
    }

    @Test
    public void pollingTakesOneCutoffAfterInspectingTheLastDeadline() throws Exception {
        if (!Level.INFO.isGreaterOrEqual(level)) return;
        Batch batch = new Batch();
        try (AutoCloseable ignored = onLog("outcome=RETURNED", () -> batch.advanceOnSecond = true)) {
            assertOnlySecondReturned(batch);
        }
    }

    private void checkMarking(boolean byNumber, boolean expiredOnRead) {
        Batch batch = new Batch();
        List<List<?>> marked = new java.util.ArrayList<>();
        NotificationMapper mapper = proxy(NotificationMapper.class, (self, method, args) -> {
            if ("markMessagesAsDelivered".equals(method.getName())) {
                marked.add((List<?>) args[0]);
                return null;
            }
            assertEquals(new BigDecimal("9.000000000"), args[1]);
            if (expiredOnRead) {
                batch.clock.atDeadline();
                return Collections.singletonList(batch.first);
            }
            batch.advanceOnSecond = true;
            return Arrays.asList(batch.first, batch.second);
        });
        NotificationDAO queue = new NotificationDAO(mapper, new PushExpiry(batch.clock));
        List<PushMessage> result = byNumber ? queue.getPendingMessagesForDelivery(DEVICE)
                : queue.getPendingMessagesForDelivery(987654);
        if (expiredOnRead) {
            assertTrue(marked.isEmpty());
            assertTrue(result.isEmpty());
        } else {
            assertEquals(Collections.singletonList(Collections.singletonList(2)), marked);
            assertEquals(Collections.singletonList(batch.second), result);
        }
        expect(Level.WARN, ID + " stage=" + (byNumber ? "POLL transport=POLLING" : "LONG_POLL transport=LONG_POLLING")
                + " targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test public void numberLookupRechecksAllPreparedIds() { checkMarking(true, false); }
    @Test public void idLookupRechecksAllPreparedIds() { checkMarking(false, false); }
    @Test public void numberLookupDropsFullRowExpiredDuringSelect() { checkMarking(true, true); }
    @Test public void idLookupDropsFullRowExpiredDuringSelect() { checkMarking(false, true); }

    private NotificationDAO staleQueue(PushMessage row) {
        PushTestClock clock = new PushTestClock();
        clock.atDeadline();
        NotificationMapper mapper = proxy(NotificationMapper.class, (self, method, args) -> {
            assertTrue(method.getName().startsWith("getPendingMessages"));
            return Collections.singletonList(row);
        });
        return new NotificationDAO(mapper, new PushExpiry(clock));
    }

    @Test
    public void bothLookupMethodsShareOneWarningForRepeatedReads() throws Exception {
        if (!Level.WARN.equals(level)) return;
        PushMessage row = new PushMessage();
        row.setDeadline(BigDecimal.TEN);
        row.setCorrelationId(ID);
        NotificationDAO queue = staleQueue(row);
        AtomicInteger warnings = new AtomicInteger();
        try (AutoCloseable ignored = onLog("errorCode=EXPIRED", warnings::incrementAndGet)) {
            for (int i = 0; i < 120; i++) assertTrue(queue.getPendingMessagesForDelivery(DEVICE).isEmpty());
            for (int i = 0; i < 120; i++) assertTrue(queue.getPendingMessagesForDelivery(987654).isEmpty());
        }
        assertEquals(1, warnings.get());
        expect(Level.WARN, ID + " stage=POLL transport=POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test
    public void oldestWarningIsForgottenOnlyAfter1024DistinctStoredMessages() throws Exception {
        if (!Level.WARN.equals(level)) return;
        PushMessage row = new PushMessage();
        row.setCorrelationId(ID);
        NotificationDAO queue = staleQueue(row);
        AtomicInteger warnings = new AtomicInteger();
        try (AutoCloseable ignored = onLog("errorCode=EXPIRED", warnings::incrementAndGet)) {
            for (int i = 0; i < 1024; i++) {
                row.setDeadline(BigDecimal.valueOf(-i));
                queue.getPendingMessagesForDelivery(DEVICE);
            }
            row.setDeadline(BigDecimal.ZERO);
            queue.getPendingMessagesForDelivery(987654);
            assertEquals(1024, warnings.get());
            row.setDeadline(BigDecimal.TEN);
            queue.getPendingMessagesForDelivery(DEVICE);
            row.setDeadline(BigDecimal.ZERO);
            queue.getPendingMessagesForDelivery(987654);
            assertEquals(1026, warnings.get());
        }
    }
}
