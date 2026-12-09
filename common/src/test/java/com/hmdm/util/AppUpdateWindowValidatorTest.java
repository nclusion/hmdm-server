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

package com.hmdm.util;

import com.hmdm.persistence.domain.Configuration;
import org.junit.Test;

import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * <p>Unit tests for {@link AppUpdateWindowValidator}.</p>
 */
public class AppUpdateWindowValidatorTest {

    private static Configuration config(boolean schedule, String from1, String to1, String from2, String to2) {
        Configuration c = new Configuration();
        c.setScheduleAppUpdate(schedule);
        c.setAppUpdateFrom(from1);
        c.setAppUpdateTo(to1);
        c.setAppUpdateFrom2(from2);
        c.setAppUpdateTo2(to2);
        return c;
    }

    @Test
    public void testNullConfigurationHandledSafely() {
        AppUpdateWindowValidator.normalize(null);
        assertFalse(AppUpdateWindowValidator.validate(null).isPresent());
    }

    @Test
    public void testSingleWindowLegacyConfigsPass() {
        assertFalse(AppUpdateWindowValidator.validate(config(true, "01:00", "05:59", null, null)).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(true, "02:00", "02:00", null, null)).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(true, null, null, null, null)).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(true, "01:00", "01:00", "   ", "")).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(false, "01:00", "05:59", null, null)).isPresent());
    }

    @Test
    public void testNormalizeClearsWindow2WhenScheduleDisabled() {
        Configuration c = config(false, "22:00", "05:30", "15:00", "17:00");
        AppUpdateWindowValidator.normalize(c);

        assertNull(c.getAppUpdateFrom2());
        assertNull(c.getAppUpdateTo2());
        assertEquals("22:00", c.getAppUpdateFrom());
        assertEquals("05:30", c.getAppUpdateTo());
        assertFalse(AppUpdateWindowValidator.validate(c).isPresent());
    }

    @Test
    public void testValidateRejectsWindow2WhenScheduleDisabledWithoutNormalize() {
        Configuration c = config(false, "22:00", "05:30", "15:00", "17:00");
        Optional<String> err = AppUpdateWindowValidator.validate(c);

        assertTrue(err.isPresent());
        assertEquals(AppUpdateWindowValidator.ERROR_SCHEDULE_DISABLED, err.get());
    }

    @Test
    public void testWhitespaceTrimming() {
        Configuration blankW2 = config(true, "01:00", "05:59", "   ", "\t ");
        AppUpdateWindowValidator.normalize(blankW2);
        assertNull(blankW2.getAppUpdateFrom2());
        assertNull(blankW2.getAppUpdateTo2());
        assertFalse(AppUpdateWindowValidator.validate(blankW2).isPresent());

        Configuration padded = config(true, " 22:00 ", " 05:30 ", " 15:00 ", " 17:00 ");
        AppUpdateWindowValidator.normalize(padded);
        assertEquals("22:00", padded.getAppUpdateFrom());
        assertEquals("05:30", padded.getAppUpdateTo());
        assertEquals("15:00", padded.getAppUpdateFrom2());
        assertEquals("17:00", padded.getAppUpdateTo2());
        assertFalse(AppUpdateWindowValidator.validate(padded).isPresent());
    }

    @Test
    public void testIncompletePairsRejected() {
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_INCOMPLETE),
                AppUpdateWindowValidator.validate(config(true, "22:00", "05:30", "15:00", null)));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_INCOMPLETE),
                AppUpdateWindowValidator.validate(config(true, "22:00", "05:30", "15:00", "   ")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_INCOMPLETE),
                AppUpdateWindowValidator.validate(config(true, "22:00", "05:30", null, "17:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_INCOMPLETE),
                AppUpdateWindowValidator.validate(config(true, null, "05:30", "15:00", "17:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_INCOMPLETE),
                AppUpdateWindowValidator.validate(config(true, "22:00", "", "15:00", "17:00")));
    }

    @Test
    public void testMalformedTimeFormatsRejected() {
        String[] malformed = {"24:00", "9:00", "25:00", "12:60", "abc", "15:0", "15:00:00", "-01:00", "00:99"};
        for (String bad : malformed) {
            assertEquals("Expected format error for from1=" + bad,
                    Optional.of(AppUpdateWindowValidator.ERROR_FORMAT),
                    AppUpdateWindowValidator.validate(config(true, bad, "05:30", "15:00", "17:00")));
            assertEquals("Expected format error for to1=" + bad,
                    Optional.of(AppUpdateWindowValidator.ERROR_FORMAT),
                    AppUpdateWindowValidator.validate(config(true, "22:00", bad, "15:00", "17:00")));
            assertEquals("Expected format error for from2=" + bad,
                    Optional.of(AppUpdateWindowValidator.ERROR_FORMAT),
                    AppUpdateWindowValidator.validate(config(true, "22:00", "05:30", bad, "17:00")));
            assertEquals("Expected format error for to2=" + bad,
                    Optional.of(AppUpdateWindowValidator.ERROR_FORMAT),
                    AppUpdateWindowValidator.validate(config(true, "22:00", "05:30", "15:00", bad)));
        }
    }

    @Test
    public void testSameStartAndEndTimeRejected() {
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_SAME_TIME),
                AppUpdateWindowValidator.validate(config(true, "10:00", "10:00", "15:00", "17:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_SAME_TIME),
                AppUpdateWindowValidator.validate(config(true, "22:00", "05:30", "15:00", "15:00")));
    }

    @Test
    public void testOvernightAndDaytimeNonOverlappingAcceptedInBothOrders() {
        assertFalse(AppUpdateWindowValidator.validate(config(true, "22:00", "05:30", "15:00", "17:00")).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(true, "15:00", "17:00", "22:00", "05:30")).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(true, "01:00", "05:00", "13:00", "15:00")).isPresent());
    }

    @Test
    public void testOverlapsRejected() {
        // Normal partial overlap
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "10:00", "14:00", "13:00", "16:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "13:00", "16:00", "10:00", "14:00")));

        // Overlap across midnight
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "22:00", "02:00", "01:00", "04:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "01:00", "04:00", "22:00", "02:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "22:00", "02:00", "23:00", "03:00")));

        // Full containment in both directions
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "08:00", "18:00", "10:00", "12:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "10:00", "12:00", "08:00", "18:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "20:00", "08:00", "22:00", "04:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "22:00", "04:00", "20:00", "08:00")));

        // Identical start or identical windows
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "10:00", "12:00", "10:00", "14:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "10:00", "12:00", "10:00", "12:00")));

        // Touching endpoints (gap == 0)
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "01:00", "02:00", "02:00", "03:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "02:00", "03:00", "01:00", "02:00")));
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_OVERLAP),
                AppUpdateWindowValidator.validate(config(true, "22:00", "00:00", "00:00", "02:00")));
    }

    @Test
    public void testGapLessThan30MinutesRejected() {
        // 29 min gap between end of W1 and start of W2
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_GAP),
                AppUpdateWindowValidator.validate(config(true, "01:00", "02:00", "02:29", "04:00")));
        // 29 min gap between end of W2 and start of W1
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_GAP),
                AppUpdateWindowValidator.validate(config(true, "02:29", "04:00", "01:00", "02:00")));
        // 29 min gap across midnight (23:45 -> 00:14)
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_GAP),
                AppUpdateWindowValidator.validate(config(true, "22:00", "23:45", "00:14", "02:00")));
        // 29 min wrap-around gap across midnight (23:46 -> 00:15)
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_GAP),
                AppUpdateWindowValidator.validate(config(true, "00:15", "02:00", "22:00", "23:46")));
        // 1 min gap
        assertEquals(Optional.of(AppUpdateWindowValidator.ERROR_GAP),
                AppUpdateWindowValidator.validate(config(true, "01:00", "02:00", "02:01", "03:00")));
    }

    @Test
    public void testExact30MinuteGapAccepted() {
        assertFalse(AppUpdateWindowValidator.validate(config(true, "01:00", "02:00", "02:30", "04:00")).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(true, "02:30", "04:00", "01:00", "02:00")).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(true, "00:00", "11:30", "12:00", "23:30")).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(true, "22:00", "23:45", "00:15", "02:00")).isPresent());
        assertFalse(AppUpdateWindowValidator.validate(config(true, "00:15", "02:00", "22:00", "23:45")).isPresent());
    }
}
