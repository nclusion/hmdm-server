package com.hmdm.persistence;

import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.CommonMapper;
import com.hmdm.persistence.mapper.ConfigurationFileMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.persistence.mapper.UploadedFileMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.rest.json.DeviceCreateOptions;
import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * <p>{@link UnsecureDAO#createNewDeviceOnDemand(String, DeviceCreateOptions)} takes the configuration QR code key
 * from the request. That key is a bearer secret, and the request controls its characters. When the DAO refuses
 * the key, the log line must name the key only by its SHA-256 fingerprint, and must keep the customer ID.</p>
 *
 * <p>The mappers are JDK proxy stubs: the Mockito 1.x on the test classpath cannot create mocks on Java 17.</p>
 */
public class UnsecureDAOQRCodeKeyLoggingTest {

    private static final int CUSTOMER_ID = 1;
    private static final int OTHER_CUSTOMER_ID = 2;
    private static final String INJECTED_LINE = "FORGED log line";
    private static final String QR_CODE_KEY = "qr-key-sentinel-6fd2c1b0\r\n" + INJECTED_LINE;

    private Configuration resolvedConfiguration;
    private UnsecureDAO unsecureDAO;
    private Logger daoLogger;
    private CapturingAppender appender;

    @Before
    public void setUp() {
        DeviceMapper deviceMapper = stub(DeviceMapper.class);
        ConfigurationMapper configurationMapper = (ConfigurationMapper) Proxy.newProxyInstance(
                ConfigurationMapper.class.getClassLoader(),
                new Class<?>[]{ConfigurationMapper.class},
                (proxy, method, args) -> "getConfigurationByQRCodeKey".equals(method.getName())
                        ? resolvedConfiguration
                        : defaultValue(method.getReturnType()));

        // Single-customer installation: the device always belongs to the default customer.
        unsecureDAO = new UnsecureDAO(
                deviceMapper,
                stub(UserMapper.class),
                configurationMapper,
                stub(CommonMapper.class),
                stub(ApplicationMapper.class),
                stub(UploadedFileMapper.class),
                null,
                null,
                null,
                null,
                null,
                stub(ConfigurationFileMapper.class),
                stub(CustomerMapper.class),
                null,
                "files",
                2,
                "com.hmdm.launcher");

        // The DAO logs through SLF4J, which this build binds to log4j 1.2; capture from the native logger.
        daoLogger = Logger.getLogger(UnsecureDAO.class.getName());
        appender = new CapturingAppender();
        daoLogger.addAppender(appender);
        daoLogger.setLevel(Level.DEBUG);
    }

    @After
    public void tearDown() {
        daoLogger.removeAppender(appender);
    }

    @Test
    public void unknownKeyIsLoggedByFingerprint() throws Exception {
        resolvedConfiguration = null;

        assertNull(unsecureDAO.createNewDeviceOnDemand("device-001", options()));

        assertOneSafeLineWithFingerprint();
    }

    @Test
    public void keyOfOtherCustomerIsLoggedByFingerprintAndCustomerId() throws Exception {
        resolvedConfiguration = new Configuration();
        resolvedConfiguration.setId(7);
        resolvedConfiguration.setCustomerId(OTHER_CUSTOMER_ID);

        assertNull(unsecureDAO.createNewDeviceOnDemand("device-001", options()));

        String line = assertOneSafeLineWithFingerprint();
        assertTrue("The log line must keep the customer ID: " + line,
                line.contains("customer " + CUSTOMER_ID));
    }

    private String assertOneSafeLineWithFingerprint() throws Exception {
        assertEquals(1, appender.messages.size());
        String line = appender.messages.get(0);
        assertFalse("The QR code key appeared in a log line: " + line, line.contains(QR_CODE_KEY));
        assertFalse("Text from the QR code key appeared in a log line: " + line, line.contains(INJECTED_LINE));
        assertFalse("A line break reached the log: " + line, line.contains("\r") || line.contains("\n"));
        assertTrue("The log line must name the key by its fingerprint: " + line,
                line.contains(expectedFingerprint()));
        return line;
    }

    /**
     * The first 8 hex characters of the SHA-256 digest of the key, computed here so the test does not trust the
     * helper under test.
     */
    private static String expectedFingerprint() throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(QR_CODE_KEY.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            hex.append(String.format("%02x", hash[i]));
        }
        return hex.toString();
    }

    private static DeviceCreateOptions options() {
        DeviceCreateOptions options = new DeviceCreateOptions();
        options.setConfiguration(QR_CODE_KEY);
        return options;
    }

    private static <T> T stub(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> defaultValue(method.getReturnType())));
    }

    private static Object defaultValue(Class<?> returnType) {
        if (returnType == boolean.class) {
            return false;
        }
        if (returnType == long.class) {
            return 0L;
        }
        if (returnType == int.class) {
            return 0;
        }
        return null;
    }

    /**
     * A log4j 1.2 appender that records each rendered message so the test can inspect what the DAO logged.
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
}
