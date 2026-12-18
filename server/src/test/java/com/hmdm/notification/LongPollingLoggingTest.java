package com.hmdm.notification;

import com.hmdm.notification.persistence.NotificationDAO;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.notification.rest.LongPollingServlet;
import com.hmdm.rest.filter.PublicIPFilter;
import org.apache.log4j.Level;
import org.junit.Test;

import javax.servlet.AsyncContext;
import javax.servlet.AsyncEvent;
import javax.servlet.AsyncListener;
import javax.servlet.ServletOutputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class LongPollingLoggingTest extends PushLogCapture {
    private final Batch batch = new Batch();
    private final PushTestClock clock = batch.clock;
    private boolean advanceDuringWriteCheck;
    private boolean advanceDuringRetryCheck;
    private boolean expireOnOpen;
    private boolean expireOnFailure;
    private AsyncListener listener;
    private int status;
    private String path = LongPollingServlet.BASE_PATH + DEVICE;
    private boolean lookupFails;
    private List<PushMessage> offline = Collections.emptyList();
    private boolean deferred;
    private boolean completionFails;
    private boolean disconnected;
    private int requeueAttempts;
    private boolean requeueFails;
    private final List<PushMessage> requeued = new ArrayList<>();
    private final ByteArrayOutputStream body = new ByteArrayOutputStream();
    private final NotificationDAO queue = new NotificationDAO(null) {
        @Override public List<PushMessage> getPendingMessagesForDelivery(int id) {
            if (lookupFails) throw new IllegalStateException(CONTENT);
            return offline;
        }
        @Override public int send(PushMessage message) {
            requeueAttempts++;
            if (requeueFails) throw new IllegalStateException(CONTENT);
            requeued.add(message);
            return 1;
        }
    };
    private int drains;
    private final PushSenderPolling sender = new PushSenderPolling(queue, new PushExpiry(clock)) {
        @Override public List<PushMessage> getPendingMessages(AsyncContext context) {
            drains++;
            return super.getPendingMessages(context);
        }
    };
    private final AsyncContext context = proxy(AsyncContext.class, (self, method, args) -> {
        switch (method.getName()) {
            case "hashCode": return 42;
            case "addListener": listener = (AsyncListener) args[0]; break;
            case "complete":
                if (completionFails) throw new IllegalStateException(CONTENT, new IOException(DEVICE));
                if (!deferred) listener.onComplete(new AsyncEvent((AsyncContext) self));
                break;
        }
        return null;
    });

    private void poll(boolean secure, String signature) throws Exception {
        LongPollingServlet servlet = new LongPollingServlet(new Devices(), queue, sender,
                new PublicIPFilter(), 5, secure, "synthetic-credential", new PushExpiry(clock));
        HttpServletRequest request = proxy(HttpServletRequest.class, (self, method, args) -> {
            switch (method.getName()) {
                case "getMethod": return "GET";
                case "getRequestURI": return path;
                case "getHeader": return signature;
                case "startAsync": return context;
                default: return null;
            }
        });
        HttpServletResponse response = proxy(HttpServletResponse.class, (self, method, args) -> {
            switch (method.getName()) {
                case "sendError":
                case "setStatus": status = (int) args[0]; break;
                case "getStatus": return status;
                case "getOutputStream":
                    if (expireOnOpen) clock.atDeadline();
                    if (advanceDuringWriteCheck) batch.advanceOnSecond = true;
                    return new ServletOutputStream() {
                        @Override public void write(int b) throws IOException {
                            if (disconnected) {
                                if (expireOnFailure) clock.atDeadline();
                                if (advanceDuringRetryCheck) batch.advanceOnSecond = true;
                                throw new IOException(CONTENT);
                            }
                            body.write(b);
                        }
                    };
            }
            return null;
        });
        servlet.service(request, response);
    }

    private PushMessage worker() {
        PushMessage message = new PushMessage("broadcast", "synthetic-worker", 987654);
        message.setDeadline(PushTestClock.DEADLINE);
        message.setCorrelationId(ID);
        return message;
    }

    @Test
    public void delayedCompletionFiltersBothStoredAndLiveMessagesWithoutChangingTheWire() throws Exception {
        deferred = true;
        poll(false, null);
        offline = java.util.Arrays.asList(worker(), new PushMessage("admin", null, 987654));
        PushMessage live = worker();
        String liveId = "dc2508f0-f47c-4f44-93d8-cf8cb16fe006";
        live.setCorrelationId(liveId);
        sender.send(live);
        clock.atDeadline();
        listener.onComplete(new AsyncEvent(context));
        assertEquals("{\"status\":\"OK\",\"message\":null,\"data\":[{\"messageType\":\"admin\",\"payload\":null}]}",
                body.toString("UTF-8"));
        for (String id : java.util.Arrays.asList(ID, liveId)) {
            expect(Level.WARN, id + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
            expectAbsent(id + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=WRITTEN");
        }
    }

    @Test
    public void rechecksAfterOpeningTheOutputStreamAndWritesAnEmptyBatch() throws Exception {
        offline = Collections.singletonList(worker());
        expireOnOpen = true;
        poll(false, null);
        assertEquals("{\"status\":\"OK\",\"message\":null,\"data\":[]}", body.toString("UTF-8"));
        assertEquals(0, requeueAttempts);
        expect(Level.WARN, ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test
    public void failedWriteKeepsTheOriginalDeadlineAcrossReconnects() throws Exception {
        disconnected = true;
        poll(false, null);
        sender.send(worker());
        assertEquals(1, requeued.size());
        assertEquals(PushTestClock.DEADLINE, requeued.get(0).getDeadline());
        assertEquals(ID, requeued.get(0).getCorrelationId());
        offline = requeued;
        disconnected = false;
        poll(false, null);
        assertEquals("{\"status\":\"OK\",\"message\":null,\"data\":[{\"messageType\":\"broadcast\","
                + "\"payload\":\"synthetic-worker\"}]}", body.toString("UTF-8"));
        body.reset();
        clock.atDeadline();
        poll(false, null);
        assertEquals("{\"status\":\"OK\",\"message\":null,\"data\":[]}", body.toString("UTF-8"));
        body.reset();
        clock.afterDeadline();
        poll(false, null);
        assertEquals("{\"status\":\"OK\",\"message\":null,\"data\":[]}", body.toString("UTF-8"));
    }

    @Test
    public void expiredDuringWriteIsNotRequeuedButTheAdministrativeMessageStillIs() throws Exception {
        disconnected = expireOnFailure = true;
        PushMessage admin = new PushMessage("admin", null, 987654);
        offline = java.util.Arrays.asList(worker(), admin);
        poll(false, null);
        assertEquals(Collections.singletonList(admin), requeued);
        expect(Level.WARN, ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test
    public void liveDeliveryAndWriteFailuresKeepTheOriginalCorrelation() throws Exception {
        PushMessage message = new PushMessage("synthetic-type", CONTENT, 987654);
        message.setCorrelationId(ID);
        poll(false, null);
        sender.send(message);
        assertEquals(200, status);
        assertTrue(body.toString("UTF-8").contains(message.toJsonString()));
        assertFalse(body.toString("UTF-8").contains(ID));
        expect(Level.INFO, ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=WRITTEN");
        disconnected = true;
        poll(false, null);
        sender.send(message);
        assertEquals(ID, requeued.get(0).getCorrelationId());
        expect(Level.ERROR, ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=FAILED errorCode=WRITE_FAILED");
        expect(Level.INFO, "outcome=REQUEUED");
    }

    @Test
    public void rejectsSignaturesAndHandlesAsyncErrorsWithoutRequestDetails() throws Exception {
        poll(true, "synthetic-token");
        assertEquals(403, status);
        expect(Level.WARN, "errorCode=INVALID_SIGNATURE");
        poll(true, null);
        expect(Level.WARN, "errorCode=MISSING_SIGNATURE");
        poll(false, null);
        AsyncEvent event = new AsyncEvent(context, new IOException(CONTENT));
        listener.onStartAsync(event);
        listener.onTimeout(event);
        listener.onError(event);
        expect(Level.ERROR, "errorCode=ASYNC_FAILED");
    }

    @Test
    public void offlineCompletionAndFailedLookupsKeepPathsOutOfErrors() throws Exception {
        PushMessage message = new PushMessage("synthetic-type", CONTENT, 987654);
        message.setCorrelationId(ID);
        offline = Collections.singletonList(message);
        poll(false, null);
        assertTrue(body.toString("UTF-8").contains(message.toJsonString()));
        expect(Level.INFO, ID + " stage=LONG_POLL");
        lookupFails = true;
        assertThrows(RuntimeException.class, () -> poll(false, null));
        expect(Level.ERROR, "errorCode=LOOKUP_FAILED");
        path += "%XX";
        assertThrows(RuntimeException.class, () -> poll(false, null));
        expect(Level.ERROR, "errorCode=INVALID_PATH");
    }

    private AsyncEvent pendingBatch() throws Exception {
        deferred = true;
        PushMessage first = new PushMessage("synthetic-first", CONTENT, 987654);
        first.setCorrelationId(ID);
        offline = java.util.Arrays.asList(first, new PushMessage("synthetic-second", CONTENT, 987654));
        poll(false, null);
        status = 500;
        return new AsyncEvent(context, new IOException(CONTENT));
    }

    @Test
    public void completionStillWritesBothPendingMessagesAfterAnErrorStatus() throws Exception {
        AsyncEvent event = pendingBatch();
        listener.onComplete(event);
        assertEquals(200, status);
        for (PushMessage message : offline) {
            assertTrue(body.toString("UTF-8").contains(message.toJsonString()));
            expect(Level.INFO, message.getCorrelationId() + " stage=LONG_POLL");
        }
    }

    @Test
    public void asyncErrorFollowedByCompletionReportsEachIdWithoutRedelivery() throws Exception {
        AsyncEvent event = pendingBatch();
        listener.onError(event);
        assertEquals(0, drains);
        listener.onComplete(event);
        for (PushMessage message : offline) {
            expect(Level.ERROR, message.getCorrelationId() + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=FAILED errorCode=ASYNC_FAILED");
        }
        assertTrue(body.toString("UTF-8").contains("\"data\":[]"));
        assertEquals(0, requeueAttempts);
    }

    @Test
    public void firstRequeueFailurePropagatesAfterBothWriteFailuresAreRecorded() throws Exception {
        AsyncEvent event = pendingBatch();
        disconnected = requeueFails = true;
        RuntimeException failure = assertThrows(RuntimeException.class, () -> listener.onComplete(event));
        assertNull(failure.getCause());
        assertEquals(1, requeueAttempts);
        for (PushMessage message : offline) {
            expect(Level.ERROR, message.getCorrelationId() + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=FAILED errorCode=WRITE_FAILED");
        }
        expect(Level.ERROR, "errorCode=REQUEUE_FAILED");
    }

    @Test
    public void failedCompletionReportsEveryIdWithoutConsumingTheBatch() throws Exception {
        completionFails = true;
        for (boolean live : new boolean[]{false, true}) {
            PushMessage first = new PushMessage("synthetic-first", CONTENT, 987654);
            PushMessage second = new PushMessage("synthetic-second", CONTENT, 987654);
            offline = Collections.emptyList();
            if (live) poll(false, null);
            offline = live ? Collections.singletonList(first) : java.util.Arrays.asList(first, second);
            IllegalStateException error = assertThrows(IllegalStateException.class, () -> {
                if (live) sender.send(second);
                else poll(false, null);
            });
            assertNull(error.getCause());
            assertFalse(error.toString().contains("synthetic"));
            assertEquals(0, drains);
            assertEquals(0, body.size());
            assertEquals(0, requeueAttempts);
            for (PushMessage message : java.util.Arrays.asList(first, second)) {
                expect(Level.ERROR, message.getCorrelationId() + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=FAILED errorCode=ASYNC_FAILED");
            }
            listener.onComplete(new AsyncEvent(context));
            assertTrue(body.toString("UTF-8").contains(first.toJsonString() + "," + second.toJsonString()));
            body.reset();
            drains = 0;
        }
    }

    private void assertSecondWritten() throws Exception {
        assertEquals("{\"status\":\"OK\",\"message\":null,\"data\":[{\"messageType\":\"second\",\"payload\":null}]}",
                body.toString("UTF-8"));
        expect(Level.WARN, ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
        expectAbsent(ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=WRITTEN");
    }

    @Test
    public void storedAndLiveItemsShareOneCutoffBeforeSerialization() throws Exception {
        deferred = true;
        poll(false, null);
        offline = Collections.singletonList(batch.first);
        sender.send(batch.second);
        batch.advanceOnSecond = true;
        listener.onComplete(new AsyncEvent(context));
        assertFalse(batch.serialized);
        assertSecondWritten();
    }

    @Test
    public void finalWriteCheckJudgesTheWholeBatchAfterOpeningTheStream() throws Exception {
        offline = java.util.Arrays.asList(batch.first, batch.second);
        advanceDuringWriteCheck = true;
        poll(false, null);
        assertTrue(batch.serialized);
        assertSecondWritten();
    }

    @Test
    public void synchronousSkipLoggingCanExpireAnotherItemBeforeWrite() throws Exception {
        if (!Level.WARN.isGreaterOrEqual(level)) return;
        PushMessage stale = worker();
        stale.setDeadline(java.math.BigDecimal.ONE);
        stale.setCorrelationId("03694484-3097-43a8-a902-135ea1548141");
        offline = java.util.Arrays.asList(batch.first, batch.second, stale);
        try (AutoCloseable ignored = onLog("errorCode=EXPIRED", clock::atDeadline)) {
            poll(false, null);
        }
        assertFalse(batch.serialized);
        assertSecondWritten();
    }

    @Test
    public void failedWriteRechecksTheWholeBatchBeforeRetry() throws Exception {
        disconnected = advanceDuringRetryCheck = true;
        offline = java.util.Arrays.asList(batch.first, batch.second);
        poll(false, null);
        assertEquals(Collections.singletonList(batch.second), requeued);
        expect(Level.WARN, ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
        expectAbsent(ID + " stage=LONG_POLL transport=LONG_POLLING targetCount=1 outcome=REQUEUED");
    }

    @Test
    public void failedWriteLogDelayPrecedesTheRetryCutoff() throws Exception {
        disconnected = true;
        offline = java.util.Arrays.asList(batch.first, batch.second);
        try (AutoCloseable ignored = onLog("errorCode=WRITE_FAILED", clock::atDeadline)) {
            poll(false, null);
        }
        assertEquals(Collections.singletonList(batch.second), requeued);
    }
}
