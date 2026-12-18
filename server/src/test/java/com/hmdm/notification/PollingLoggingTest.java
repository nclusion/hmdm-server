package com.hmdm.notification;

import com.hmdm.notification.persistence.NotificationDAO;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.notification.rest.NotificationResource;
import com.hmdm.rest.json.Response;
import org.apache.log4j.Level;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class PollingLoggingTest extends PushLogCapture {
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
        NotificationResource polling = new NotificationResource(new Devices(), queue);
        Response result = polling.getPushMessages(DEVICE);
        assertEquals(2, ((List<?>) result.getData()).size());
        expect(Level.INFO, ID + " stage=POLL transport=POLLING targetCount=1 outcome=RETURNED");
        expect(Level.INFO, legacy.getCorrelationId() + " stage=POLL");
        assertNotEquals(Response.ResponseStatus.OK, polling.getPushMessages("synthetic-error").getStatus());
        expect(Level.ERROR, "stage=POLL transport=POLLING outcome=FAILED errorCode=LOOKUP_FAILED");
    }
}
