package com.hmdm.persistence;

import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.CommonMapper;
import com.hmdm.persistence.mapper.ConfigurationFileMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.persistence.mapper.UploadedFileMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.rest.json.DeviceCreateOptions;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * <p>Tests that {@link UnsecureDAO#createNewDeviceOnDemand(String, DeviceCreateOptions)} resolves the requested
 * configuration only by its secret QR code key. A guessable integer configuration ID must not create a device.</p>
 *
 * <p>The mappers are JDK proxy stubs: the Mockito 1.x on the test classpath cannot create mocks on Java 17.</p>
 */
public class UnsecureDAOCreateOnDemandTest {

    private static final int CUSTOMER_ID = 1;
    private static final int OTHER_CUSTOMER_ID = 2;
    private static final int CONFIGURATION_ID = 7;
    private static final String QR_CODE_KEY = "6fd2c1b0a9e84e5c";
    private static final String DEVICE_NUMBER = "device-001";

    private Stub<DeviceMapper> deviceMapper;
    private Stub<ConfigurationMapper> configurationMapper;
    private UnsecureDAO unsecureDAO;

    @Before
    public void setUp() {
        deviceMapper = new Stub<>(DeviceMapper.class);
        configurationMapper = new Stub<>(ConfigurationMapper.class);
        // Single-customer installation: the device always belongs to the default customer.
        Stub<CustomerMapper> customerMapper = new Stub<>(CustomerMapper.class).answer("isMultiTenant", args -> false);

        // The DAO collaborators are only stored by the constructor; the method under test does not use them.
        unsecureDAO = new UnsecureDAO(
                deviceMapper.proxy,
                new Stub<>(UserMapper.class).proxy,
                configurationMapper.proxy,
                new Stub<>(CommonMapper.class).proxy,
                new Stub<>(ApplicationMapper.class).proxy,
                new Stub<>(UploadedFileMapper.class).proxy,
                null,
                null,
                null,
                null,
                null,
                new Stub<>(ConfigurationFileMapper.class).proxy,
                customerMapper.proxy,
                null,
                "files",
                2,
                "com.hmdm.launcher");
    }

    @Test
    public void integerConfigurationIdDoesNotCreateDevice() {
        Configuration existing = configuration(CUSTOMER_ID);
        configurationMapper.answer("getConfigurationById",
                args -> Integer.valueOf(CONFIGURATION_ID).equals(args[0]) ? existing : null);
        configurationMapper.answer("getConfigurationByQRCodeKey", args -> null);

        Device result = unsecureDAO.createNewDeviceOnDemand(DEVICE_NUMBER, options(String.valueOf(CONFIGURATION_ID)));

        Assert.assertNull(result);
        Assert.assertTrue(deviceMapper.calls("insertDevice").isEmpty());
        Assert.assertTrue(configurationMapper.calls("getConfigurationById").isEmpty());
    }

    @Test
    public void qrCodeKeyOfOtherCustomerDoesNotCreateDevice() {
        configurationMapper.answer("getConfigurationByQRCodeKey",
                args -> QR_CODE_KEY.equals(args[0]) ? configuration(OTHER_CUSTOMER_ID) : null);

        Device result = unsecureDAO.createNewDeviceOnDemand(DEVICE_NUMBER, options(QR_CODE_KEY));

        Assert.assertNull(result);
        Assert.assertTrue(deviceMapper.calls("insertDevice").isEmpty());
    }

    @Test
    public void qrCodeKeyOfSameCustomerCreatesDevice() {
        configurationMapper.answer("getConfigurationByQRCodeKey",
                args -> QR_CODE_KEY.equals(args[0]) ? configuration(CUSTOMER_ID) : null);

        unsecureDAO.createNewDeviceOnDemand(DEVICE_NUMBER, options(QR_CODE_KEY));

        List<Object[]> inserts = deviceMapper.calls("insertDevice");
        Assert.assertEquals(1, inserts.size());
        Device inserted = (Device) inserts.get(0)[0];
        Assert.assertEquals(Integer.valueOf(CONFIGURATION_ID), inserted.getConfigurationId());
        Assert.assertEquals(CUSTOMER_ID, inserted.getCustomerId());
        Assert.assertEquals(DEVICE_NUMBER, inserted.getNumber());
    }

    private static Configuration configuration(int customerId) {
        Configuration configuration = new Configuration();
        configuration.setId(CONFIGURATION_ID);
        configuration.setCustomerId(customerId);
        configuration.setQrCodeKey(QR_CODE_KEY);
        return configuration;
    }

    private static DeviceCreateOptions options(String configuration) {
        DeviceCreateOptions options = new DeviceCreateOptions();
        options.setConfiguration(configuration);
        return options;
    }

    /**
     * <p>A stub of a mapper interface. It records every call and answers by method name. A method without an answer
     * returns <code>null</code>, or <code>false</code> / <code>0</code> for a <code>boolean</code>, <code>int</code>
     * or <code>long</code> return type.</p>
     */
    private static final class Stub<T> {
        final T proxy;
        private final Map<String, Function<Object[], Object>> answers = new HashMap<>();
        private final Map<String, List<Object[]>> calls = new HashMap<>();

        Stub(Class<T> type) {
            this.proxy = type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (self, method, args) -> {
                        Object[] actual = args == null ? new Object[0] : args;
                        calls.computeIfAbsent(method.getName(), name -> new ArrayList<>()).add(actual);
                        Function<Object[], Object> answer = answers.get(method.getName());
                        if (answer != null) {
                            return answer.apply(actual);
                        }
                        Class<?> returnType = method.getReturnType();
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
                    }));
        }

        Stub<T> answer(String methodName, Function<Object[], Object> answer) {
            answers.put(methodName, answer);
            return this;
        }

        List<Object[]> calls(String methodName) {
            return calls.getOrDefault(methodName, new ArrayList<>());
        }
    }
}
