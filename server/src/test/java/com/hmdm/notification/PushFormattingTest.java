package com.hmdm.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.notification.persistence.domain.PendingPush;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.notification.rest.json.PlainPushMessage;
import com.hmdm.plugins.messaging.rest.json.MessageFilter;
import com.hmdm.plugins.push.rest.json.PushMessageFilter;
import com.hmdm.plugins.push.rest.json.PushScheduleFilter;
import org.apache.log4j.Logger;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PushFormattingTest extends PushLogCapture {
    @Test
    public void formattingHidesContentWithoutChangingEitherDeliveryFormat() throws Exception {
        PushMessage message = new PushMessage("synthetic-type", CONTENT, 987654);
        message.setCorrelationId(ID);
        PlainPushMessage plain = new PlainPushMessage(message);
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode json = mapper.createObjectNode().put("messageType", "synthetic-type").put("payload", CONTENT);
        assertEquals(json, mapper.readTree(message.toJsonString()));
        assertEquals(json, mapper.valueToTree(plain));

        Logger logger = Logger.getLogger(PushFormattingTest.class);
        logger.log(level, message + " stage=FORMAT transport=LONG_POLLING outcome=RETURNED");
        logger.log(level, plain + " stage=FORMAT transport=POLLING outcome=RETURNED");
        expect(level, "correlationId=" + ID + " stage=FORMAT transport=LONG_POLLING");
        expect(level, "correlationId=" + ID + " stage=FORMAT transport=POLLING");
    }

    @Test
    public void filtersAndPendingRecordsOmitIdentifiersAndSearchTerms() {
        MessageFilter text = new MessageFilter();
        text.setDeviceFilter(DEVICE);
        text.setMessageFilter(CONTENT);
        PushMessageFilter push = new PushMessageFilter();
        push.setDeviceFilter(DEVICE);
        push.setMessageFilter(CONTENT);
        PushScheduleFilter schedule = new PushScheduleFilter();
        schedule.setMessageFilter("synthetic-type");
        schedule.setPayloadFilter(CONTENT);
        PendingPush pending = new PendingPush();
        pending.setId(987654);
        pending.setMessageId(123456);
        for (Object record : new Object[]{text, push, schedule, pending}) {
            assertEquals(record.getClass().getSimpleName(), record.toString());
        }
    }
}
