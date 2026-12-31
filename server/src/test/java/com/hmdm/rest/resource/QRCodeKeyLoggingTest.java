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

package com.hmdm.rest.resource;

import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Configuration;
import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;

/**
 * The QR-code endpoints take the configuration key as a path parameter and used to write it, verbatim, into
 * the application log. That key is a bearer secret, so no log line may contain it. This test captures the log
 * output of both endpoints for a key that resolves to a configuration and one that does not, and fails if the
 * key appears in any rendered log message.
 */
public class QRCodeKeyLoggingTest {

    private static final String FOUND_KEY = "qr-key-sentinel-FOUND-9f8e7d6c5b4a3210";
    private static final String NOT_FOUND_KEY = "qr-key-sentinel-NOTFOUND-0123456789abcdef";

    private QRCodeResource resource;
    private Logger qrCodeLogger;
    private CapturingAppender appender;

    @Before
    public void setUp() throws Exception {
        String filesDirectory = "/tmp";
        resource = new QRCodeResource(
                new StubUnsecureDAO(filesDirectory, FOUND_KEY, foundConfiguration()),
                new StubCustomerDAO(filesDirectory),
                filesDirectory,
                "http://localhost:8080/");

        // The resource logs through SLF4J, which this build binds to log4j 1.2; capture from the native logger.
        qrCodeLogger = Logger.getLogger(QRCodeResource.class.getName());
        appender = new CapturingAppender();
        qrCodeLogger.addAppender(appender);
        qrCodeLogger.setLevel(Level.DEBUG);
    }

    @After
    public void tearDown() {
        qrCodeLogger.removeAppender(appender);
    }

    private static Configuration foundConfiguration() {
        Configuration configuration = new Configuration();
        configuration.setId(42);
        // mainAppId stays null so the QR endpoint reaches its "no main app" branch without deeper lookups.
        return configuration;
    }

    private static HttpServletRequest stubRequest() {
        return (HttpServletRequest) Proxy.newProxyInstance(
                QRCodeKeyLoggingTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> {
                    if ("getContextPath".equals(method.getName())) {
                        return "";
                    }
                    Class<?> returnType = method.getReturnType();
                    if (returnType == boolean.class) {
                        return false;
                    }
                    if (returnType == int.class) {
                        return 0;
                    }
                    if (returnType == long.class) {
                        return 0L;
                    }
                    return null;
                });
    }

    @Test
    public void generateJsonDoesNotLogTheConfigurationKey() {
        resource.generateJSON(FOUND_KEY, null, null, null, null, stubRequest());
        resource.generateJSON(NOT_FOUND_KEY, null, null, null, null, stubRequest());
        assertNoKeyInCapturedLogs();
    }

    @Test
    public void generateQrCodeDoesNotLogTheConfigurationKey() {
        resource.generateQRCode(FOUND_KEY, null, null, null, null, null, stubRequest());
        resource.generateQRCode(NOT_FOUND_KEY, null, null, null, null, null, stubRequest());
        assertNoKeyInCapturedLogs();
    }

    private void assertNoKeyInCapturedLogs() {
        for (String message : appender.messages) {
            assertFalse("QR code key appeared in a log message: " + message, message.contains(FOUND_KEY));
            assertFalse("QR code key appeared in a log message: " + message, message.contains(NOT_FOUND_KEY));
        }
    }

    /**
     * A log4j 1.2 appender that records each rendered message so the test can inspect what the endpoints logged.
     */
    static class CapturingAppender extends AppenderSkeleton {

        final List<String> messages = Collections.synchronizedList(new ArrayList<String>());

        @Override
        protected void append(LoggingEvent event) {
            messages.add(event.getRenderedMessage());
        }

        @Override
        public void close() {
        }

        @Override
        public boolean requiresLayout() {
            return false;
        }
    }

    static class StubUnsecureDAO extends UnsecureDAO {

        private final String foundKey;
        private final Configuration foundConfiguration;

        StubUnsecureDAO(String filesDirectory, String foundKey, Configuration foundConfiguration) {
            super(null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                    filesDirectory, 0, null);
            this.foundKey = foundKey;
            this.foundConfiguration = foundConfiguration;
        }

        @Override
        public Configuration getConfigurationByQRCodeKey(String id) {
            return foundKey.equals(id) ? foundConfiguration : null;
        }

        @Override
        public boolean isSingleCustomer() {
            return true;
        }
    }

    static class StubCustomerDAO extends CustomerDAO {

        StubCustomerDAO(String filesDirectory) {
            super(null, null, null, null, null, null, null, filesDirectory, 0, null);
        }
    }
}
