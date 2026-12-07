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

import org.apache.log4j.PatternLayout;
import org.apache.log4j.spi.LoggingEvent;

/** Keeps the rendered message on one line while preserving the conversion pattern. */
public class LineBreakEscapingPatternLayout extends PatternLayout {

    @Override
    public String format(LoggingEvent event) {
        String message = event.getRenderedMessage();
        if (message == null || (message.indexOf('\r') < 0 && message.indexOf('\n') < 0)) {
            return super.format(event);
        }

        String escapedMessage = message.replace("\r", "\\r").replace("\n", "\\n");
        // The reload4j 1.2.22 LoggingEvent constructor retains the supplied throwable and context.
        LoggingEvent escapedEvent = new LoggingEvent(
                event.getFQNOfLoggerClass(), event.getLogger(), event.getTimeStamp(), event.getLevel(),
                escapedMessage, event.getThreadName(), event.getThrowableInformation(), event.getNDC(),
                event.getLocationInformation(), event.getProperties());
        return super.format(escapedEvent);
    }
}
