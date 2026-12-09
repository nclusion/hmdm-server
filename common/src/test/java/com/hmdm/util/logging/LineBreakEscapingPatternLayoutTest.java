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

package com.hmdm.util.logging;

import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.WriterAppender;
import org.apache.log4j.spi.LoggingEvent;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import java.io.StringWriter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LineBreakEscapingPatternLayoutTest {

    private static final String NEWLINE = System.lineSeparator();

    private final LineBreakEscapingPatternLayout layout = new LineBreakEscapingPatternLayout();

    public LineBreakEscapingPatternLayoutTest() {
        layout.setConversionPattern("%m%n");
    }

    @Test
    public void escapesLineFeed() {
        assertEquals("first\\nsecond" + NEWLINE, layout.format(event("first\nsecond", null)));
    }

    @Test
    public void escapesCarriageReturnFollowedByLineFeed() {
        assertEquals("first\\r\\nsecond" + NEWLINE, layout.format(event("first\r\nsecond", null)));
    }

    @Test
    public void escapesCarriageReturn() {
        assertEquals("first\\rsecond" + NEWLINE, layout.format(event("first\rsecond", null)));
    }

    @Test
    public void leavesOrdinaryMessagesUnchanged() {
        assertEquals("first second" + NEWLINE, layout.format(event("first second", null)));
    }

    @Test
    public void preservesNullMessageFormatting() {
        assertEquals(NEWLINE, layout.format(event(null, null)));
    }

    @Test
    public void letsAppenderWriteTheOriginalThrowable() {
        LoggingEvent event = event("first\nsecond", new IllegalStateException("original exception"));
        String messageLine = "first\\nsecond" + NEWLINE;
        assertTrue(layout.ignoresThrowable());
        assertEquals(messageLine, layout.format(event));

        StringWriter output = new StringWriter();
        WriterAppender appender = new WriterAppender(layout, output);
        try {
            appender.doAppend(event);
        } finally {
            appender.close();
        }
        assertEquals(messageLine + String.join(NEWLINE, event.getThrowableStrRep()) + NEWLINE, output.toString());
    }

    @Test
    public void escapesLineFeedInSlf4jParameterizedMessage() {
        String loggerName = getClass().getName() + ".slf4j";
        Logger logger = Logger.getLogger(loggerName);
        Level previousLevel = logger.getLevel();
        boolean previousAdditivity = logger.getAdditivity();
        StringWriter output = new StringWriter();
        WriterAppender appender = new WriterAppender(layout, output);
        logger.setLevel(Level.INFO);
        logger.setAdditivity(false);
        logger.addAppender(appender);
        try {
            LoggerFactory.getLogger(loggerName).info("Value: {}", "first\nsecond");
            assertEquals("Value: first\\nsecond" + NEWLINE, output.toString());
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(previousLevel);
            logger.setAdditivity(previousAdditivity);
            appender.close();
        }
    }

    private LoggingEvent event(String message, Throwable throwable) {
        return new LoggingEvent(Logger.class.getName(), Logger.getLogger(getClass()), Level.INFO, message, throwable);
    }
}
