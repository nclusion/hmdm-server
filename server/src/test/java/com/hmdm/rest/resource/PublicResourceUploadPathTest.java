package com.hmdm.rest.resource;

import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.Device;
import com.hmdm.rest.json.Response;
import com.hmdm.util.CryptoUtil;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * <p>Tests the public application-upload endpoint with client-supplied names. A semicolon is a
 * path-parameter separator in URL routing, so it must never reach the stored file name or the
 * application URL.</p>
 */
public class PublicResourceUploadPathTest {

    private static final String HASH_SECRET = "test-secret";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void semicolonInNameAndPathIsReplaced() throws Exception {
        File files = temporaryFolder.newFolder("files");
        Application[] inserted = new Application[1];

        PublicResource resource = newPublicResource(files, inserted);
        FormDataContentDisposition fileDetail = FormDataContentDisposition.name("file").fileName("evil;name.apk").build();
        String hash = CryptoUtil.getMD5String("dev1" + HASH_SECRET);
        String app = "{\"name\":\"My App\",\"pkg\":\"com.example.app\",\"version\":\"1.0\","
                + "\"localPath\":\"my;dir\",\"fileName\":\"evil;name.apk\","
                + "\"deviceId\":\"dev1\",\"hash\":\"" + hash + "\"}";

        Response response = resource.uploadFiles(
                new ByteArrayInputStream("apk".getBytes(StandardCharsets.UTF_8)), fileDetail, app);

        assertEquals(Response.ResponseStatus.OK, response.getStatus());

        File expected = new File(files, "cust/my_dir/evil_name.apk");
        assertTrue("file should be stored under the adjusted path: " + expected, expected.exists());
        assertFalse("no raw ';'-named directory may be created", new File(files, "cust/my;dir").exists());

        assertNotNull(inserted[0]);
        String url = inserted[0].getUrl();
        assertNotNull(url);
        assertFalse("url must not contain ';': " + url, url.contains(";"));
        assertFalse("url must not contain %3B: " + url, url.contains("%3B"));
        assertFalse("url must not contain %3b: " + url, url.contains("%3b"));
    }

    @Test
    public void plainNameUploadIsUnchanged() throws Exception {
        File files = temporaryFolder.newFolder("files");
        Application[] inserted = new Application[1];

        PublicResource resource = newPublicResource(files, inserted);
        FormDataContentDisposition fileDetail = FormDataContentDisposition.name("file").fileName("plain.apk").build();
        String hash = CryptoUtil.getMD5String("dev1" + HASH_SECRET);
        String app = "{\"name\":\"My App\",\"pkg\":\"com.example.app\",\"version\":\"1.0\","
                + "\"localPath\":\"apps\",\"fileName\":\"plain.apk\","
                + "\"deviceId\":\"dev1\",\"hash\":\"" + hash + "\"}";

        Response response = resource.uploadFiles(
                new ByteArrayInputStream("apk".getBytes(StandardCharsets.UTF_8)), fileDetail, app);

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        File expected = new File(files, "cust/apps/plain.apk");
        assertTrue("file should be stored under the requested path: " + expected, expected.exists());
        assertEquals("http://hmdm:8080/rest/files/cust/apps/plain.apk", inserted[0].getUrl());
    }

    private PublicResource newPublicResource(File files, Application[] inserted) {
        UnsecureDAO unsecureDAO = new UnsecureDAO(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                files.getAbsolutePath(), 1, "com.example.launcher") {
            @Override
            public Device getDeviceByNumber(String number) {
                Device device = new Device();
                device.setCustomerId(1);
                return device;
            }

            @Override
            public List<Application> findByPackageIdAndVersion(Integer customerId, String pkg, String version) {
                return new ArrayList<Application>();
            }

            @Override
            public void insertApplication(Application application) {
                inserted[0] = application;
            }
        };
        CustomerDAO customerDAO = new CustomerDAO(
                null, null, null, null, null, null, null,
                files.getAbsolutePath(), 1, null) {
            @Override
            public Customer findById(int customerId) {
                Customer customer = new Customer();
                customer.setFilesDir("cust");
                return customer;
            }
        };
        return new PublicResource(
                files.getAbsolutePath(),
                "http://hmdm:8080/rest",
                "hmdm", "", "vendor", "", "signup", "terms",
                unsecureDAO, customerDAO, HASH_SECRET);
    }
}
