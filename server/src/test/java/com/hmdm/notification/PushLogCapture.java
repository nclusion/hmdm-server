package com.hmdm.notification;

import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.security.SecurityContext;
import com.hmdm.util.logging.LineBreakEscapingPatternLayout;
import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.WriterAppender;
import org.apache.log4j.spi.LoggingEvent;
import org.junit.After;
import org.junit.Before;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;

import static org.junit.Assert.*;

@RunWith(Parameterized.class)
public abstract class PushLogCapture {
    static final String ID = "6be12f84-bcd1-4280-a73d-a56ebdf81dee";
    static final String DEVICE = "synthetic-device";
    static final String CONTENT = "{\"payload\":\"synthetic-payload\",\"title\":\"synthetic-title\","
            + "\"body\":\"synthetic-body\",\"template\":\"synthetic-template\","
            + "\"customer\":\"synthetic-customer\",\"agent\":\"synthetic-agent\","
            + "\"credential\":\"synthetic-credential\",\"token\":\"synthetic-token\"}";
    private final Logger root = Logger.getRootLogger();
    private final Level previous = root.getLevel();
    private final StringWriter output = new StringWriter();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();
    private final ByteArrayOutputStream console = new ByteArrayOutputStream();
    private final PrintStream stdout = System.out;
    private final PrintStream stderr = System.err;
    private WriterAppender appender;

    @Parameterized.Parameters(name = "{0}")
    public static Object[] levels() {
        return new Object[]{Level.TRACE, Level.DEBUG, Level.INFO, Level.WARN, Level.ERROR};
    }

    @Parameterized.Parameter public Level level;

    @Before
    public void capture() {
        LineBreakEscapingPatternLayout layout = new LineBreakEscapingPatternLayout();
        layout.setConversionPattern("%m%n");
        appender = new WriterAppender(layout, output);
        root.addAppender(appender);
        root.setLevel(level);
        System.setOut(new PrintStream(console));
        System.setErr(new PrintStream(errors));
    }

    @After
    public void verifyAndRestore() {
        System.setOut(stdout);
        System.setErr(stderr);
        root.removeAppender(appender);
        root.setLevel(previous);
        SecurityContext.release();
        assertEquals("", errors.toString());
        assertFalse(console.toString().contains("synthetic"));
        assertFalse(output.toString().contains("synthetic"));
        for (String line : output.toString().split("\\R")) {
            if (!line.isEmpty()) {
                if (line.matches("stage=WORKER_ACCESS outcome=(DENIED|RESTORED)")) continue;
                assertTrue(line, line.matches("(correlationId=[0-9a-fA-F-]{36} stage=[A-Z_]+"
                        + "|stage=(AUTH|IP_FILTER|PLUGIN_ACCESS|REQUEST)) transport=[A-Z_]+"
                        + "( targetCount=[0-9]+)? outcome=[A-Z_]+( errorCode=[A-Z_]+)?"));
            }
        }
    }

    void expectWorkerAccessEvents(String... outcomes) {
        StringBuilder expected = new StringBuilder();
        if (Level.INFO.isGreaterOrEqual(level)) {
            for (String outcome : outcomes) expected.append("stage=WORKER_ACCESS outcome=").append(outcome).append('\n');
        }
        StringBuilder events = new StringBuilder();
        for (String line : output.toString().split("\\R")) {
            if (line.contains("stage=WORKER_ACCESS")) events.append(line).append('\n');
        }
        assertEquals(expected.toString(), events.toString());
    }

    void expectAbsent(String text) {
        assertFalse(output.toString(), output.toString().contains(text));
    }

    void expect(Level severity, String text) {
        if (severity.isGreaterOrEqual(level)) {
            assertTrue(output.toString(), output.toString().contains(text));
        }
    }

    static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    static void asAdmin() {
        UserRole role = new UserRole();
        role.setSuperAdmin(true);
        User user = new User();
        user.setLogin("synthetic-agent");
        user.setId(456789);
        user.setCustomerId(123456);
        user.setUserRole(role);
        SecurityContext.init(user);
    }

    static Device device() {
        Device device = new Device();
        device.setId(987654);
        device.setNumber(DEVICE);
        return device;
    }

    static class Devices extends UnsecureDAO {
        Devices() {
            super(null, null, null, null, null, null, null, null, null, null, null, null, null, "", 0, "");
        }

        @Override public Device getDeviceByNumber(String number) { return device(); }
        @Override public Device getDeviceById(Integer id) { return device(); }
    }

    static class Batch {
        final PushTestClock clock = new PushTestClock();
        boolean advanceOnSecond;
        boolean advanceAfterConversion;
        boolean serialized;
        final PushMessage first = new PushMessage("first", CONTENT, 987654) {
            @Override public String toJsonString() {
                serialized = true;
                return super.toJsonString();
            }
            @Override public String getPayload() {
                if (advanceAfterConversion) advanceOnSecond = true;
                return super.getPayload();
            }
        };
        final PushMessage second = new PushMessage("second", null, 987654) {
            @Override public BigDecimal getDeadline() {
                if (advanceOnSecond) clock.atDeadline();
                return super.getDeadline();
            }
        };

        Batch() {
            first.setDeadline(BigDecimal.TEN);
            first.setCorrelationId(ID);
            first.setId(1);
            second.setDeadline(BigDecimal.valueOf(20));
            second.setCorrelationId("dc2508f0-f47c-4f44-93d8-cf8cb16fe006");
            second.setId(2);
        }
    }

    static AutoCloseable onLog(String event, Runnable action) {
        Logger log = Logger.getLogger(PushLog.class);
        AppenderSkeleton listener = new AppenderSkeleton() {
            @Override public void close() {}
            @Override public boolean requiresLayout() { return false; }
            @Override protected void append(LoggingEvent line) {
                if (line.getRenderedMessage().contains(event)) action.run();
            }
        };
        log.addAppender(listener);
        return () -> log.removeAppender(listener);
    }
}
