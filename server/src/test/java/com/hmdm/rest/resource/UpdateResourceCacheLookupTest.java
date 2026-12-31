package com.hmdm.rest.resource;

import com.hmdm.persistence.ApplicationDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationVersion;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.UpdateEntry;
import com.hmdm.rest.json.UpdateRequest;
import com.hmdm.util.UpdateSettings;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * <p>Tests how check-for-updates finds update-cache files in {@code files.directory}. A new file is
 * saved under the adjusted name ({@code FileUtil.adjustFileName}). A file that an earlier version
 * saved under the raw last URL segment must still be found, so that it is not downloaded again.</p>
 *
 * <p>Every URL points to {@code 127.0.0.1:1}, so a download attempt fails at once and needs no network.</p>
 */
public class UpdateResourceCacheLookupTest {

    private static final String HOST = "http://127.0.0.1:1/files/";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private String savedManifestUrl;
    private boolean savedWebUpdateEnabled;
    private String savedWebSuffix;
    private File files;

    @Before
    public void setUp() throws Exception {
        savedManifestUrl = UpdateSettings.MANIFEST_URL;
        savedWebUpdateEnabled = UpdateSettings.WEB_UPDATE_ENABLED;
        savedWebSuffix = UpdateSettings.WEB_SUFFIX;
        UpdateSettings.WEB_UPDATE_ENABLED = true;
        UpdateSettings.WEB_SUFFIX = "os";
        files = temporaryFolder.newFolder("files");
    }

    @After
    public void tearDown() {
        UpdateSettings.MANIFEST_URL = savedManifestUrl;
        UpdateSettings.WEB_UPDATE_ENABLED = savedWebUpdateEnabled;
        UpdateSettings.WEB_SUFFIX = savedWebSuffix;
    }

    @Test
    public void webAppSavedUnderRawNameIsDownloadedAndNotDownloadedAgain() throws Exception {
        String rawName = "hmdm-5.30.3-os;build.war";
        writeFile(new File(files, rawName));

        UpdateEntry entry = checkSingle("web", HOST + rawName);
        assertTrue("a file saved under the raw name must count as downloaded", entry.isDownloaded());

        entry.setOutdated(true);
        UpdateRequest request = new UpdateRequest();
        request.setUpdates(Collections.singletonList(entry));
        newResource(null).downloadUpdates(request);

        assertFalse("the update must not try to download the file again", entry.isUpdateDisabled());
        assertArrayEquals("no second copy may be created", new String[]{rawName}, files.list());
    }

    @Test
    public void mobileAppSavedUnderRawNameIsDownloaded() throws Exception {
        String rawName = "my%20app+(1);v2.apk";
        writeFile(new File(files, rawName));

        UpdateEntry entry = checkSingle("com.example.app", HOST + rawName);

        assertTrue("a file saved under the raw name must count as downloaded", entry.isDownloaded());
    }

    @Test
    public void launcherSavedUnderRawNameIsDownloaded() throws Exception {
        String rawName = "hmdm-6.0.0-os;x.apk";
        writeFile(new File(files, rawName));

        UpdateEntry entry = checkSingle(UpdateEntry.LAUNCHER_PKG, HOST + "hmdm-6.0.0-LAUNCHER_SUFFIX;x.apk");

        assertTrue("a file saved under the raw name must count as downloaded", entry.isDownloaded());
    }

    @Test
    public void fileSavedUnderAdjustedNameIsDownloaded() throws Exception {
        writeFile(new File(files, "my_app_1_v2.apk"));

        UpdateEntry entry = checkSingle("com.example.app", HOST + "my app+(1);v2.apk");

        assertTrue(entry.isDownloaded());
    }

    @Test
    public void missingFileIsNotDownloaded() throws Exception {
        UpdateEntry entry = checkSingle("com.example.app", HOST + "absent;v2.apk");

        assertFalse(entry.isDownloaded());
    }

    @Test
    public void parentDirectorySegmentIsNotLookedUp() throws Exception {
        UpdateEntry entry = checkSingle("com.example.app", HOST + "..");

        assertFalse("'..' must not resolve to the parent of the files directory", entry.isDownloaded());
    }

    @Test
    public void rawNameWithDotDotOrBackslashIsRefused() throws Exception {
        String rawName = "..\\outside;v2.apk";
        writeFile(new File(files, rawName));
        writeFile(new File(files.getParentFile(), "outside;v2.apk"));

        UpdateEntry entry = checkSingle("com.example.app", HOST + rawName);

        assertFalse("a raw name with '..' or a backslash must not be looked up", entry.isDownloaded());
    }

    @Test
    public void lookupDoesNotRenameOrDeleteFiles() throws Exception {
        String rawName = "keep;me.apk";
        writeFile(new File(files, rawName));

        checkSingle("com.example.app", HOST + rawName);

        assertEquals(Arrays.asList(rawName), Arrays.asList(files.list()));
    }

    private UpdateEntry checkSingle(String pkg, String url) throws Exception {
        File manifest = temporaryFolder.newFile();
        String json = "[{\"pkg\":\"" + pkg + "\",\"version\":\"9.9.9\",\"url\":\"" + url.replace("\\", "\\\\") + "\"}]";
        Files.write(manifest.toPath(), json.getBytes(StandardCharsets.UTF_8));
        UpdateSettings.MANIFEST_URL = manifest.toURI().toString();

        Response response = newResource(applicationDAO(pkg)).checkUpdates();

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        @SuppressWarnings("unchecked")
        List<UpdateEntry> entries = (List<UpdateEntry>) response.getData();
        assertEquals(1, entries.size());
        return entries.get(0);
    }

    private UpdateResource newResource(ApplicationDAO applicationDAO) {
        UnsecureDAO unsecureDAO = new UnsecureDAO(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                files.getAbsolutePath(), 1, "com.example.launcher") {
            @Override
            public boolean isSingleCustomer() {
                return true;
            }
        };
        return new UpdateResource(files.getAbsolutePath(), "http://hmdm.example",
                applicationDAO, unsecureDAO, null, null);
    }

    private ApplicationDAO applicationDAO(String pkg) {
        return new ApplicationDAO(null, null, files.getAbsolutePath(), "http://hmdm.example", null, null) {
            @Override
            public List<Application> findByPackageId(String packageId) {
                List<Application> list = new ArrayList<>();
                if (packageId.equals(pkg)) {
                    Application application = new Application();
                    application.setId(1);
                    application.setName("App");
                    list.add(application);
                }
                return list;
            }

            @Override
            public List<ApplicationVersion> getApplicationVersions(Integer id) {
                ApplicationVersion version = new ApplicationVersion();
                version.setVersion("1.0.0");
                version.setDeletionProhibited(true);
                version.setUrl("http://hmdm.example/files/hmdm-1.0.0-os.apk");
                return Collections.singletonList(version);
            }
        };
    }

    private static void writeFile(File file) throws Exception {
        Files.write(file.toPath(), "content".getBytes(StandardCharsets.UTF_8));
    }
}
