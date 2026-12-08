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
 * <p>{@link FileUtil#moveStagedFile(Customer, String, String, String, boolean)} puts a staged upload at an exact
 * path of the customer. The source must be in the upload temp directory, and the target must stay inside the
 * customer files directory, also through symbolic links.</p>
 */
public class FileUtilMoveStagedTests {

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
    public void keepsTheTargetNameAsGiven() throws Exception {
        File staged = staged("new");

        File moved = FileUtil.moveStagedFile(customer, files.getAbsolutePath(), staged.getAbsolutePath(),
                "My Docs/a (1).txt", false);

        assertNotNull(moved);
        assertEquals("new", read(new File(customerDir, "My Docs/a (1).txt")));
        assertFalse(staged.exists());
    }

    @Test
    public void replacesAnExistingFileOnlyWhenAsked() throws Exception {
        File existing = write(new File(customerDir, "a.txt"), "old");

        assertNotNull(FileUtil.moveStagedFile(customer, files.getAbsolutePath(), staged("new").getAbsolutePath(),
                "a.txt", true));

        assertEquals("new", read(existing));
    }

    @Test(expected = FileExistsException.class)
    public void refusesToOverwriteWithoutReplace() throws Exception {
        write(new File(customerDir, "a.txt"), "old");

        FileUtil.moveStagedFile(customer, files.getAbsolutePath(), staged("new").getAbsolutePath(), "a.txt", false);
    }

    @Test
    public void refusesASourceOutsideTheUploadDirectory() throws Exception {
        File secret = write(new File(outside, "secret.txt"), "secret");

        assertNull(FileUtil.moveStagedFile(customer, files.getAbsolutePath(), secret.getAbsolutePath(),
                "a.txt", true));

        assertTrue(secret.isFile());
        assertFalse(new File(customerDir, "a.txt").exists());
    }

    @Test
    public void refusesATargetThatClimbsOut() throws Exception {
        File staged = staged("new");

        assertNull(FileUtil.moveStagedFile(customer, files.getAbsolutePath(), staged.getAbsolutePath(),
                "../../outside/x.txt", true));

        assertTrue(staged.isFile());
        assertFalse(new File(outside, "x.txt").exists());
    }

    @Test
    public void refusesATargetBehindASymlinkThatLeavesTheCustomerDirectory() throws Exception {
        File staged = staged("new");
        assumeTrue(symlink(new File(customerDir, "link"), outside));

        assertNull(FileUtil.moveStagedFile(customer, files.getAbsolutePath(), staged.getAbsolutePath(),
                "link/x.txt", true));

        assertTrue(staged.isFile());
        assertFalse(new File(outside, "x.txt").exists());
    }

    @Test
    public void refusesACustomerDirectoryThatLeavesTheFilesDirectory() throws Exception {
        File staged = staged("new");
        customer.setFilesDir("../outside");

        assertNull(FileUtil.moveStagedFile(customer, files.getAbsolutePath(), staged.getAbsolutePath(),
                "x.txt", true));

        assertFalse(new File(outside, "x.txt").exists());
    }

    private File staged(String content) throws Exception {
        File staged = FileUtil.createTempFile(files.getAbsolutePath(), "new.txt");
        Files.write(staged.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return staged;
    }

    private static File write(File file, String content) throws Exception {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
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
