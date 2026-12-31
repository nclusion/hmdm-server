package com.hmdm.rest.resource;

import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.mapper.CustomerMapper;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;

/**
 * <p>Tests that the enrollment QR payload carries the configuration's QR code key in <code>com.hmdm.CONFIG</code>.
 * {@link UnsecureDAO#createNewDeviceOnDemand(String, com.hmdm.rest.json.DeviceCreateOptions)} resolves that value
 * only as a QR code key, so the producer and the consumer must agree.</p>
 *
 * <p>The customer mapper is a JDK proxy stub: the Mockito 1.x on the test classpath cannot create mocks on
 * Java 17.</p>
 */
public class QRCodeResourceCreateOnDemandTest {

    private static final int CONFIGURATION_ID = 7;
    private static final String QR_CODE_KEY = "6fd2c1b0a9e84e5c";
    private static final String CONFIG_ENTRY = "com.hmdm.CONFIG";

    private QRCodeResource resource;
    private Configuration configuration;

    @Before
    public void setUp() throws Exception {
        // Single-customer installation: the payload holds no com.hmdm.CUSTOMER entry and needs no CustomerDAO.
        CustomerMapper customerMapper = (CustomerMapper) Proxy.newProxyInstance(
                CustomerMapper.class.getClassLoader(), new Class<?>[]{CustomerMapper.class},
                (self, method, args) -> "isMultiTenant".equals(method.getName()) ? Boolean.FALSE : null);
        UnsecureDAO unsecureDAO = new UnsecureDAO(null, null, null, null, null, null, null, null, null, null, null, null,
                customerMapper, null, "files", 2, "com.hmdm.launcher");

        resource = new QRCodeResource(unsecureDAO, null, "files", "https://mdm.example.com/hmdm");

        configuration = new Configuration();
        configuration.setId(CONFIGURATION_ID);
        configuration.setCustomerId(1);
        configuration.setQrCodeKey(QR_CODE_KEY);
    }

    @Test
    public void createOnDemandPayloadCarriesQrCodeKey() throws Exception {
        JSONObject bundle = new JSONObject(extrasBundle("1"));

        Assert.assertEquals(QR_CODE_KEY, bundle.getString(CONFIG_ENTRY));
        Assert.assertNotEquals(String.valueOf(CONFIGURATION_ID), bundle.getString(CONFIG_ENTRY));
    }

    @Test
    public void payloadWithoutCreateOnDemandHasNoConfigurationEntry() throws Exception {
        Assert.assertFalse(new JSONObject(extrasBundle(null)).has(CONFIG_ENTRY));
        Assert.assertFalse(new JSONObject(extrasBundle("0")).has(CONFIG_ENTRY));
    }

    private String extrasBundle(String createOnDemand) throws Exception {
        Method method = QRCodeResource.class.getDeclaredMethod("generateExtrasBundle",
                String.class, String.class, Configuration.class, List.class, String.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(resource, null, createOnDemand, configuration, null, null, "/hmdm");
    }
}
