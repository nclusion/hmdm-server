package com.hmdm.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.notification.rest.json.PlainPushMessage;
import org.junit.Test;

import static org.junit.Assert.*;

public class PushFormattingTest {
    @Test
    public void formattingHidesContentWithoutChangingEitherDeliveryFormat() throws Exception {
        PushMessage message = new PushMessage("synthetic-type", "synthetic-body", 987654);
        PlainPushMessage plain = new PlainPushMessage(message);
        String json = "{\"messageType\":\"synthetic-type\",\"payload\":\"synthetic-body\"}";
        assertEquals(json, message.toJsonString());
        ObjectMapper mapper = new ObjectMapper();
        assertEquals(mapper.readTree(json), mapper.valueToTree(plain));
        assertFalse(message.toString().contains("synthetic"));
        assertFalse(plain.toString().contains("synthetic"));
        assertFalse(message.toString().contains("987654"));
        assertTrue(message.toString().matches("correlationId=[a-f0-9-]{36}"));
        assertEquals(message.toString(), plain.toString());
    }
}
