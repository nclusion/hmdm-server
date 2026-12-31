package com.hmdm.persistence.domain;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * <p>{@link UploadedFile#getFileByPath(String, Customer)} turns the stored file path into a file on disk. The file
 * list reads the size of that file, so a path that leaves the customer files directory must give no file.</p>
 */
public class UploadedFileGetFileByPathTest {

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
        Files.write(new File(outside, "secret.txt").toPath(), "secret".getBytes(StandardCharsets.UTF_8));
        customer = new Customer();
        customer.setFilesDir("cust");
    }

    @Test
    public void resolvesAPathInsideTheCustomerDirectory() throws Exception {
        File expected = new File(customerDir, "sub/a.txt");

        assertEquals(expected.getCanonicalFile(), file("sub/a.txt").getFileByPath(files.getAbsolutePath(), customer));
    }

    @Test
    public void resolvesAPathInsideTheFilesDirectoryForACustomerWithoutDirectory() throws Exception {
        customer.setFilesDir("");

        assertEquals(new File(files, "a.txt").getCanonicalFile(),
                file("a.txt").getFileByPath(files.getAbsolutePath(), customer));
    }

    @Test
    public void givesNoFileForAPathThatClimbsOut() {
        assertNull(file("../../outside/secret.txt").getFileByPath(files.getAbsolutePath(), customer));
    }

    @Test
    public void neverResolvesAnAbsolutePathOutside() throws Exception {
        File resolved = file(new File(outside, "secret.txt").getAbsolutePath())
                .getFileByPath(files.getAbsolutePath(), customer);

        if (resolved != null) {
            assertTrue("an absolute path may only resolve under the customer directory: " + resolved,
                    resolved.getPath().startsWith(customerDir.getCanonicalPath() + File.separator));
        }
    }

    @Test
    public void givesNoFileForASymlinkThatLeavesTheCustomerDirectory() throws Exception {
        assumeTrue(symlink(new File(customerDir, "link"), outside));

        assertNull(file("link/secret.txt").getFileByPath(files.getAbsolutePath(), customer));
    }

    @Test
    public void givesNoFileForACustomerDirectoryThatClimbsOut() {
        customer.setFilesDir("../outside");

        assertNull(file("secret.txt").getFileByPath(files.getAbsolutePath(), customer));
    }

    private static UploadedFile file(String filePath) {
        UploadedFile file = new UploadedFile();
        file.setFilePath(filePath);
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
