package com.hmdm.notification;

import com.google.inject.Guice;
import com.hmdm.notification.persistence.NotificationDAO;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.resource.ConfigurationResource;
import com.hmdm.rest.resource.DeviceResource;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionManager;
import org.apache.log4j.Level;
import org.junit.Test;
import org.aopalliance.intercept.MethodInvocation;
import org.mybatis.guice.transactional.Transactional;
import org.mybatis.guice.transactional.TransactionalMethodInterceptor;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class PushTransactionLoggingTest extends PushLogCapture {
    private String failure;
    private String sentId;
    private final List<String> calls = new ArrayList<>();
    private final ConfigurationDAO configurations = new ConfigurationDAO(null, null, null, null, "", null) {
        @Override public Configuration getConfigurationByName(String name) { return null; }
        @Override public void updateConfiguration(Configuration configuration) {}
        @Override public Configuration getConfigurationById(Integer id) { return new Configuration(); }
    };
    private final DeviceDAO devices = new DeviceDAO(null, null, Guice.createInjector(), null, 0) {
        @Override public Device getDeviceById(Integer id) { return getDeviceByNumber(DEVICE); }
        @Override public Device getDeviceByNumber(String number) {
            Device stored = device();
            stored.setConfigurationId(1);
            return stored;
        }
        @Override public void updateDevice(Device device) {}
        @Override public List<Device> getDeviceIdsByConfigurationId(int id) {
            return Collections.singletonList(device());
        }
    };

    private PushService service() {
        SqlSession session = proxy(SqlSession.class, (self, method, args) -> {
            calls.add(method.getName());
            if (failure.equals(method.getName())) throw new IllegalStateException(CONTENT);
            return null;
        });
        SqlSessionFactory factory = proxy(SqlSessionFactory.class, (self, method, args) -> {
            calls.add(method.getName());
            if (failure.equals(method.getName())) throw new IllegalStateException(CONTENT);
            return session;
        });
        TransactionalMethodInterceptor tx = new TransactionalMethodInterceptor();
        tx.setSqlSessionManager(SqlSessionManager.newInstance(factory));
        PushSenderPolling polling = new PushSenderPolling(new NotificationDAO(null) {
            @Override public int send(PushMessage message) {
                sentId = message.getCorrelationId();
                if ("rollback".equals(failure)) throw new IllegalStateException(CONTENT);
                return 1;
            }
        });
        PushSenderMqtt mqtt = new PushSenderMqtt("", "", false, "", 0, null, null, null, new PushExpiry());
        // Drive the real interceptor without requiring JVM module access for Guice code generation.
        return new PushService(mqtt, polling, configurations, devices) {
            @Override void runInTransaction(Runnable notification) {
                try {
                    tx.invoke(proxy(MethodInvocation.class, (self, method, args) -> {
                        if ("getMethod".equals(method.getName())) {
                            return PushService.class.getDeclaredMethod("runInTransaction", Runnable.class);
                        }
                        if ("proceed".equals(method.getName())) super.runInTransaction(notification);
                        return null;
                    }));
                } catch (RuntimeException e) {
                    throw e;
                } catch (Throwable e) {
                    throw new AssertionError(e);
                }
            }
        };
    }

    @Test
    public void transactionInterceptionStaysInsideTheFailureHandler() throws Exception {
        assertFalse(PushService.class.isAnnotationPresent(Transactional.class));
        for (Method entry : PushService.class.getMethods()) {
            assertFalse(entry.getName(), entry.isAnnotationPresent(Transactional.class));
        }
        assertTrue(PushService.class.getDeclaredMethod("runInTransaction", Runnable.class)
                .isAnnotationPresent(Transactional.class));
    }

    @Test
    public void transactionErrorsKeepResponsesAndCorrelationWithoutSessionDiagnostics() {
        asAdmin();
        PushService service = service();
        ConfigurationResource configs = new ConfigurationResource(configurations, null, service, null, null, "");
        DeviceResource deviceResource = new DeviceResource(devices, null, service, null, null, null);
        for (String step : Arrays.asList("openSession", "commit", "rollback", "close")) {
            failure = step;
            for (boolean config : new boolean[]{true, false}) {
                calls.clear();
                sentId = null;
                Configuration update = new Configuration();
                update.setId(2);
                Device target = device();
                target.setConfigurationId(2);
                Response result = config ? configs.updateConfiguration(update) : deviceResource.updateDevice(target);
                assertEquals(Response.ResponseStatus.ERROR, result.getStatus());
                assertEquals(config ? "error.internal.server" : null, result.getMessage());
                assertTrue(calls.toString(), calls.contains(step));
                assertEquals("openSession".equals(step), sentId == null);
                if (sentId != null) expect(Level.ERROR, sentId + " stage=SETTINGS");
                expect(Level.ERROR, "errorCode=TRANSACTION_FAILED");
            }
        }
    }
}
