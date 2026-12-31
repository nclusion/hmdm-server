package com.hmdm.util;

import com.hmdm.persistence.domain.Customer;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * <p>{@link FileUtil#renameContainedFile(Customer, String, String, String)} renames an uploaded file of a customer.
 * The old path comes from the database and the new path comes from the request. Both must stay inside the customer
 * files directory, also through symbolic links.</p>
 */
public class FileUtilRenameContainedTests {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private File files;
    private File customerDir;
    private File outside;
    private Customer customer;

    @Before
    public void setUp() throws Exception {
        files = temporaryFolder.newFolder("files");
        customerDir = new File(files, "cust");
        assertTrue(customerDir.mkdirs());
        outside = temporaryFolder.newFolder("outside");
        customer = new Customer();
        customer.setId(1);
        customer.setFilesDir("cust");
    }

    @Test
    public void movesAFileInsideTheCustomerDirectory() throws Exception {
        File source = write(new File(customerDir, "a.txt"));

        File moved = FileUtil.renameContainedFile(customer, files.getAbsolutePath(), "a.txt", "sub/b.txt");

        assertNotNull(moved);
        assertEquals(new File(customerDir, "sub/b.txt").getCanonicalFile(), moved);
        assertTrue(moved.isFile());
        assertFalse(source.exists());
    }

    @Test
    public void acceptsALeadingSlashAsTheCustomerDirectory() throws Exception {
        write(new File(customerDir, "a.txt"));

        File moved = FileUtil.renameContainedFile(customer, files.getAbsolutePath(), "/a.txt", "/b.txt");

        assertNotNull(moved);
        assertTrue(new File(customerDir, "b.txt").isFile());
    }

    @Test
    public void refusesATargetThatClimbsOutOfTheCustomerDirectory() throws Exception {
        File source = write(new File(customerDir, "a.txt"));

        assertNull(FileUtil.renameContainedFile(customer, files.getAbsolutePath(), "a.txt", "../../outside/x.txt"));

        assertTrue(source.isFile());
        assertFalse(new File(outside, "x.txt").exists());
    }

    @Test
    public void neverWritesToAnAbsoluteTarget() throws Exception {
        File source = write(new File(customerDir, "a.txt"));
        File absoluteTarget = new File(outside, "x.txt");

        File moved = FileUtil.renameContainedFile(customer, files.getAbsolutePath(), "a.txt",
                absoluteTarget.getAbsolutePath());

        assertFalse("an absolute target must not reach the outside directory", absoluteTarget.exists());
        if (moved == null) {
            assertTrue(source.isFile());
        } else {
            assertTrue("an absolute target may only land under the customer directory: " + moved,
                    moved.getPath().startsWith(customerDir.getCanonicalPath() + File.separator));
        }
    }

    @Test
    public void refusesATargetBehindASymlinkThatLeavesTheCustomerDirectory() throws Exception {
        File source = write(new File(customerDir, "a.txt"));
        assumeTrue(symlink(new File(customerDir, "link"), outside));

        assertNull(FileUtil.renameContainedFile(customer, files.getAbsolutePath(), "a.txt", "link/x.txt"));

        assertTrue(source.isFile());
        assertFalse(new File(outside, "x.txt").exists());
    }

    @Test
    public void refusesASourceThatClimbsOutOfTheCustomerDirectory() throws Exception {
        File secret = write(new File(outside, "secret.txt"));

        assertNull(FileUtil.renameContainedFile(customer, files.getAbsolutePath(), "../../outside/secret.txt", "b.txt"));

        assertTrue(secret.isFile());
        assertFalse(new File(customerDir, "b.txt").exists());
    }

    @Test
    public void refusesASourceSymlinkThatLeavesTheCustomerDirectory() throws Exception {
        File secret = write(new File(outside, "secret.txt"));
        assumeTrue(symlink(new File(customerDir, "a.txt"), secret));

        assertNull(FileUtil.renameContainedFile(customer, files.getAbsolutePath(), "a.txt", "b.txt"));

        assertTrue(secret.isFile());
        assertFalse(new File(customerDir, "b.txt").exists());
    }

    @Test
    public void refusesACustomerDirectoryThatLeavesTheFilesDirectory() throws Exception {
        write(new File(outside, "a.txt"));
        customer.setFilesDir("../outside");

        assertNull(FileUtil.renameContainedFile(customer, files.getAbsolutePath(), "a.txt", "b.txt"));

        assertTrue(new File(outside, "a.txt").isFile());
        assertFalse(new File(outside, "b.txt").exists());
    }

    @Test(expected = FileExistsException.class)
    public void refusesToOverwriteAnExistingTarget() throws Exception {
        write(new File(customerDir, "a.txt"));
        write(new File(customerDir, "b.txt"));

        FileUtil.renameContainedFile(customer, files.getAbsolutePath(), "a.txt", "b.txt");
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
