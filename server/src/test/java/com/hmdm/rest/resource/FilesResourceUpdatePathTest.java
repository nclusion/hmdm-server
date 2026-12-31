package com.hmdm.rest.resource;

import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.UploadedFileDAO;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.UploadedFile;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.util.FileUtil;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * <p>{@code POST /private/web-ui-files/update} with a file ID changes an uploaded file: it renames it, or replaces
 * its content with a staged upload. The new path comes from the request. The old path and the kind of the file
 * (uploaded or external) come from the database row. Every path must stay inside the customer files directory.</p>
 */
public class FilesResourceUpdatePathTest {

    private static final int CUSTOMER_ID = 5;
    private static final int FILE_ID = 11;

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private File files;
    private File customerDir;
    private File outside;
    private UploadedFile dbFile;
    private final List<UploadedFile> updated = new ArrayList<>();
    private FilesResource resource;

    @Before
    public void setUp() throws Exception {
        files = temporaryFolder.newFolder("files");
        customerDir = new File(files, "cust");
        assertTrue(customerDir.mkdirs());
        outside = temporaryFolder.newFolder("outside");
        write(new File(outside, "secret.txt"));

        dbFile = new UploadedFile();
        dbFile.setId(FILE_ID);
        dbFile.setCustomerId(CUSTOMER_ID);
        dbFile.setFilePath("a.txt");
        dbFile.setDevicePath("/sdcard/a.txt");

        UserRole role = new UserRole();
        role.setSuperAdmin(true);
        User user = new User();
        user.setId(1);
        user.setLogin("admin");
        user.setCustomerId(CUSTOMER_ID);
        user.setUserRole(role);
        SecurityContext.init(user);

        resource = newResource();
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void renamesAFileInsideTheCustomerDirectory() throws Exception {
        write(new File(customerDir, "a.txt"));

        Response response = resource.updateFile(request("sub/b.txt"));

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertTrue(new File(customerDir, "sub/b.txt").isFile());
        assertFalse(new File(customerDir, "a.txt").exists());
        assertEquals(1, updated.size());
        assertEquals("sub/b.txt", updated.get(0).getFilePath());
    }

    @Test
    public void renameReplacesSemicolonsInTheNewName() throws Exception {
        write(new File(customerDir, "a.txt"));

        Response response = resource.updateFile(request("b;c.txt"));

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertTrue(new File(customerDir, "b_c.txt").isFile());
        assertEquals("b_c.txt", updated.get(0).getFilePath());
    }

    @Test
    public void refusesARenameThatClimbsOut() throws Exception {
        write(new File(customerDir, "a.txt"));

        Response response = resource.updateFile(request("../../outside/x.txt"));

        assertNotEquals(Response.ResponseStatus.OK, response.getStatus());
        assertTrue(new File(customerDir, "a.txt").isFile());
        assertFalse(new File(outside, "x.txt").exists());
        assertTrue(updated.isEmpty());
    }

    @Test
    public void neverRenamesToAnAbsolutePathOutside() throws Exception {
        write(new File(customerDir, "a.txt"));
        File absoluteTarget = new File(outside, "x.txt");

        resource.updateFile(request(absoluteTarget.getAbsolutePath()));

        assertFalse(absoluteTarget.exists());
        for (UploadedFile file : updated) {
            assertFalse("the stored path must not point outside: " + file.getFilePath(),
                    FileUtil.resolveContainedChild(customerDir, file.getFilePath()) == null);
        }
    }

    @Test
    public void refusesARenameIntoASymlinkThatLeavesTheCustomerDirectory() throws Exception {
        write(new File(customerDir, "a.txt"));
        assumeTrue(symlink(new File(customerDir, "link"), outside));

        Response response = resource.updateFile(request("link/x.txt"));

        assertNotEquals(Response.ResponseStatus.OK, response.getStatus());
        assertTrue(new File(customerDir, "a.txt").isFile());
        assertFalse(new File(outside, "x.txt").exists());
        assertTrue(updated.isEmpty());
    }

    @Test
    public void refusesARenameOfAStoredPathThatClimbsOut() throws Exception {
        dbFile.setFilePath("../../outside/secret.txt");

        Response response = resource.updateFile(request("b.txt"));

        assertNotEquals(Response.ResponseStatus.OK, response.getStatus());
        assertTrue(new File(outside, "secret.txt").isFile());
        assertFalse(new File(customerDir, "b.txt").exists());
        assertTrue(updated.isEmpty());
    }

    @Test
    public void theExternalFlagOfTheRequestCannotSkipThePathChecks() throws Exception {
        write(new File(customerDir, "a.txt"));
        UploadedFile request = request("../../outside/x.txt");
        request.setExternal(true);
        request.setExternalUrl("https://example.com/x.txt");

        Response response = resource.updateFile(request);

        assertNotEquals(Response.ResponseStatus.OK, response.getStatus());
        assertTrue(updated.isEmpty());
    }

    @Test
    public void anExternalRowKeepsItsStoredPath() {
        dbFile.setExternal(true);
        dbFile.setExternalUrl("https://example.com/a.txt");
        dbFile.setFilePath("");
        UploadedFile request = request("../../outside/x.txt");
        request.setExternal(true);
        request.setExternalUrl("https://example.com/b.txt");

        Response response = resource.updateFile(request);

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals("", updated.get(0).getFilePath());
        assertEquals("https://example.com/b.txt", updated.get(0).getExternalUrl());
    }

    @Test
    public void refusesAContentReplacementFromAPathOutsideTheUploadDirectory() throws Exception {
        File existing = write(new File(customerDir, "a.txt"));
        UploadedFile request = request("a.txt");
        request.setTmpPath(new File(outside, "secret.txt").getAbsolutePath());

        Response response = resource.updateFile(request);

        assertNotEquals(Response.ResponseStatus.OK, response.getStatus());
        assertTrue("the old file must stay when the new content is refused", existing.isFile());
        assertTrue(new File(outside, "secret.txt").isFile());
        assertTrue(updated.isEmpty());
    }

    @Test
    public void replacesTheContentFromAStagedUpload() throws Exception {
        write(new File(customerDir, "a.txt"));
        File staged = FileUtil.createTempFile(files.getAbsolutePath(), "new.txt");
        Files.write(staged.toPath(), "new content".getBytes(StandardCharsets.UTF_8));
        UploadedFile request = request("a.txt");
        request.setTmpPath(staged.getAbsolutePath());

        Response response = resource.updateFile(request);

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals("new content",
                new String(Files.readAllBytes(new File(customerDir, "a.txt").toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void replacesTheContentOfALegacyNameInPlace() throws Exception {
        dbFile.setFilePath("My Docs/a (1).txt");
        write(new File(customerDir, "My Docs/a (1).txt"));
        UploadedFile request = request("My Docs/a (1).txt");
        request.setTmpPath(staged("new content").getAbsolutePath());

        Response response = resource.updateFile(request);

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals("new content", read(new File(customerDir, "My Docs/a (1).txt")));
        assertFalse(new File(customerDir, "My_Docs").exists());
        assertEquals("My Docs/a (1).txt", updated.get(0).getFilePath());
    }

    @Test
    public void anUnchangedLegacyNameIsNotRenamed() throws Exception {
        dbFile.setFilePath("a (1).txt");
        write(new File(customerDir, "a (1).txt"));
        write(new File(customerDir, "a_1.txt"));

        Response response = resource.updateFile(request("a (1).txt"));

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals("content", read(new File(customerDir, "a (1).txt")));
        assertEquals("a (1).txt", updated.get(0).getFilePath());
    }

    @Test
    public void replacesTheContentAndRenamesTogether() throws Exception {
        write(new File(customerDir, "a.txt"));
        UploadedFile request = request("sub/b c.txt");
        request.setTmpPath(staged("new content").getAbsolutePath());

        Response response = resource.updateFile(request);

        assertEquals(Response.ResponseStatus.OK, response.getStatus());
        assertEquals("new content", read(new File(customerDir, "sub/b_c.txt")));
        assertFalse(new File(customerDir, "a.txt").exists());
        assertEquals("sub/b_c.txt", updated.get(0).getFilePath());
    }

    @Test
    public void keepsTheOldContentWhenTheNewNameIsTaken() throws Exception {
        write(new File(customerDir, "a.txt"));
        File taken = write(new File(customerDir, "b.txt"));
        Files.write(taken.toPath(), "other".getBytes(StandardCharsets.UTF_8));
        UploadedFile request = request("b.txt");
        request.setTmpPath(staged("new content").getAbsolutePath());

        Response response = resource.updateFile(request);

        assertEquals(Response.ResponseStatus.ERROR, response.getStatus());
        assertEquals("error.duplicate.file", response.getMessage());
        assertEquals("content", read(new File(customerDir, "a.txt")));
        assertEquals("other", read(taken));
        assertTrue(updated.isEmpty());
    }

    private File staged(String content) throws Exception {
        File staged = FileUtil.createTempFile(files.getAbsolutePath(), "new.txt");
        Files.write(staged.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return staged;
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private UploadedFile request(String filePath) {
        UploadedFile request = new UploadedFile();
        request.setId(FILE_ID);
        request.setFilePath(filePath);
        request.setDevicePath("/sdcard/a.txt");
        return request;
    }

    private FilesResource newResource() {
        UnsecureDAO unsecureDAO = new UnsecureDAO(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                files.getAbsolutePath(), 1, "com.example.launcher");
        CustomerDAO customerDAO = new CustomerDAO(
                null, null, null, null, null, null, null,
                files.getAbsolutePath(), 1, null) {
            @Override
            public Customer findById(int customerId) {
                Customer customer = new Customer();
                customer.setId(CUSTOMER_ID);
                customer.setFilesDir("cust");
                return customer;
            }
        };
        UploadedFileDAO uploadedFileDAO = new UploadedFileDAO(null, null, customerDAO, files.getAbsolutePath()) {
            @Override
            public UploadedFile getById(Integer id) {
                return id == FILE_ID ? dbFile : null;
            }

            @Override
            public void update(UploadedFile file) {
                updated.add(file);
            }
        };
        return new FilesResource(files.getAbsolutePath(), "http://hmdm:8080", customerDAO, unsecureDAO,
                null, null, uploadedFileDAO, null, null, null, null);
    }

    private static File write(File file) throws Exception {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), "content".getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static boolean symlink(File link, File target) {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath());
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
