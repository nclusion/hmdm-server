package com.hmdm.task;

import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.UploadedFile;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * <p>{@link FileCheckTask} walks the files directory of each customer and adds a database row for each file it
 * finds. The walk must stay inside that directory: it must not follow a symbolic link out of it, and it must skip a
 * customer whose directory name leaves the files directory.</p>
 */
public class FileCheckTaskPathTest {

    private static final int CUSTOMER_ID = 5;

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private File files;
    private File customerDir;
    private File outside;
    private Customer customer;
    private final List<String> inserted = Collections.synchronizedList(new ArrayList<String>());

    @Before
    public void setUp() throws Exception {
        files = temporaryFolder.newFolder("files");
        customerDir = new File(files, "cust");
        assertTrue(customerDir.mkdirs());
        outside = temporaryFolder.newFolder("outside");
        write(new File(outside, "secret.txt"));
        customer = new Customer();
        customer.setId(CUSTOMER_ID);
        customer.setFilesDir("cust");
    }

    @Test
    public void addsARowForEachFileInsideTheCustomerDirectory() throws Exception {
        write(new File(customerDir, "a.txt"));
        write(new File(customerDir, "sub/b.txt"));

        run(false);

        Collections.sort(inserted);
        assertEquals(asList("a.txt", "sub/b.txt"), inserted);
    }

    @Test
    public void doesNotFollowADirectorySymlinkThatLeavesTheCustomerDirectory() throws Exception {
        write(new File(customerDir, "a.txt"));
        assumeTrue(symlink(new File(customerDir, "link"), outside));

        run(false);

        assertEquals(asList("a.txt"), inserted);
    }

    @Test
    public void doesNotAddAFileSymlinkThatLeavesTheCustomerDirectory() throws Exception {
        write(new File(customerDir, "a.txt"));
        assumeTrue(symlink(new File(customerDir, "secret.txt"), new File(outside, "secret.txt")));

        run(false);

        assertEquals(asList("a.txt"), inserted);
    }

    @Test
    public void skipsACustomerWhoseDirectoryClimbsOut() {
        customer.setFilesDir("../outside");

        run(false);

        assertEquals(Collections.emptyList(), inserted);
    }

    @Test
    public void neverWalksAnAbsoluteCustomerDirectoryOutside() {
        customer.setFilesDir(outside.getAbsolutePath());

        run(false);

        assertTrue("no file outside the files directory may be added: " + inserted, !inserted.contains("secret.txt"));
    }

    @Test
    public void skipsACustomerWithoutDirectoryInMultiCustomerMode() throws Exception {
        write(new File(customerDir, "a.txt"));
        customer.setFilesDir("");

        run(false);

        assertEquals(Collections.emptyList(), inserted);
    }

    @Test
    public void walksTheFilesDirectoryInSingleCustomerMode() throws Exception {
        write(new File(files, "top.txt"));

        run(true);

        assertEquals(asList("top.txt"), inserted);
    }

    private void run(boolean singleCustomer) {
        UnsecureDAO unsecureDAO = new UnsecureDAO(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                files.getAbsolutePath(), 1, "com.example.launcher") {
            @Override
            public boolean isSingleCustomer() {
                return singleCustomer;
            }

            @Override
            public List<Customer> getAllCustomersUnsecure() {
                return Collections.singletonList(customer);
            }

            @Override
            public UploadedFile getUploadedFileByPath(Integer customerId, String path) {
                return null;
            }

            @Override
            public int insertUploadedFile(UploadedFile uploadedFile) {
                inserted.add(uploadedFile.getFilePath().replace(File.separatorChar, '/'));
                return 1;
            }

            @Override
            public void updateUploadedFile(UploadedFile uploadedFile) {
            }
        };

        new FileCheckTask(unsecureDAO, files.getAbsolutePath()).run();
    }

    private static List<String> asList(String... values) {
        List<String> list = new ArrayList<>();
        Collections.addAll(list, values);
        return list;
    }

    private static void write(File file) throws Exception {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), "content".getBytes(StandardCharsets.UTF_8));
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
