/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.rest.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.domain.Configuration;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * <p>Tests JSON serialization of the optional second application update window on {@link SyncResponse} and
 * field copying in {@link Configuration#newCopy()}.</p>
 */
public class SyncResponseAppUpdateWindowTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void testNullSecondWindowKeysAreOmittedFromJson() throws Exception {
        SyncResponse response = new SyncResponse();
        response.setScheduleAppUpdate(true);
        response.setAppUpdateFrom("22:00");
        response.setAppUpdateTo("05:30");

        JsonNode json = mapper.readTree(mapper.writeValueAsString(response));

        assertTrue(json.path("scheduleAppUpdate").asBoolean());
        assertEquals("22:00", json.path("appUpdateFrom").asText());
        assertEquals("05:30", json.path("appUpdateTo").asText());
        assertFalse("appUpdateFrom2 must be omitted when null", json.has("appUpdateFrom2"));
        assertFalse("appUpdateTo2 must be omitted when null", json.has("appUpdateTo2"));
    }

    @Test
    public void testSecondWindowKeysAreSerializedWithExactCamelCaseNames() throws Exception {
        SyncResponse response = new SyncResponse();
        response.setScheduleAppUpdate(true);
        response.setAppUpdateFrom("22:00");
        response.setAppUpdateTo("05:30");
        response.setAppUpdateFrom2("15:00");
        response.setAppUpdateTo2("17:00");

        JsonNode json = mapper.readTree(mapper.writeValueAsString(response));

        assertTrue(json.has("appUpdateFrom2"));
        assertTrue(json.has("appUpdateTo2"));
        assertEquals("15:00", json.path("appUpdateFrom2").asText());
        assertEquals("17:00", json.path("appUpdateTo2").asText());
    }

    @Test
    public void testConfigurationNewCopyCopiesSecondWindowFields() {
        Configuration original = new Configuration();
        original.setScheduleAppUpdate(true);
        original.setAppUpdateFrom("22:00");
        original.setAppUpdateTo("05:30");
        original.setAppUpdateFrom2("15:00");
        original.setAppUpdateTo2("17:00");

        Configuration copy = original.newCopy();

        assertTrue(copy.isScheduleAppUpdate());
        assertEquals("22:00", copy.getAppUpdateFrom());
        assertEquals("05:30", copy.getAppUpdateTo());
        assertEquals("15:00", copy.getAppUpdateFrom2());
        assertEquals("17:00", copy.getAppUpdateTo2());

        Configuration singleWindow = new Configuration();
        singleWindow.setScheduleAppUpdate(true);
        singleWindow.setAppUpdateFrom("01:00");
        singleWindow.setAppUpdateTo("05:59");

        Configuration singleWindowCopy = singleWindow.newCopy();
        assertNull(singleWindowCopy.getAppUpdateFrom2());
        assertNull(singleWindowCopy.getAppUpdateTo2());
    }
}
