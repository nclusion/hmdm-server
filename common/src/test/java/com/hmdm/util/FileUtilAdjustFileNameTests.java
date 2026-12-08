package com.hmdm.util;

import com.hmdm.persistence.domain.Customer;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * <p>Unit tests for {@link FileUtil#adjustFileName(String)} and the path handling of
 * {@link FileUtil#moveFile(Customer, String, String, String)}. A semicolon is a path-parameter
 * separator in URL routing, so it must never survive in a stored file name or path segment.</p>
 */
public class FileUtilAdjustFileNameTests {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void semicolonIsReplacedWithUnderscore() {
        Assert.assertEquals("my_file.apk", FileUtil.adjustFileName("my;file.apk"));
    }

    @Test
    public void semicolonInPathSegmentIsReplaced() {
        Assert.assertEquals("my_dir/sub_file.apk", FileUtil.adjustFileName("my;dir/sub file.apk"));
    }

    @Test
    public void existingReplacementsStillApply() {
        Assert.assertEquals("my___file_1.txt", FileUtil.adjustFileName("my + file (1).txt"));
    }

    @Test
    public void plainNameIsUnchanged() {
        Assert.assertEquals("plain.apk", FileUtil.adjustFileName("plain.apk"));
    }

    @Test
    public void moveFileReplacesSemicolonInStagedFileName() throws IOException {
        File files = temporaryFolder.newFolder("files-semi-name");
        File temp = FileUtil.createTempFile(files.getAbsolutePath(), "my;file.apk");
        try {
            writeBytes(temp, "data".getBytes(StandardCharsets.UTF_8));
            Customer customer = new Customer();
            customer.setFilesDir("");

            File moved = FileUtil.moveFile(customer, files.getAbsolutePath(), "/", temp.getAbsolutePath());

            Assert.assertNotNull(moved);
            Assert.assertEquals("my_file.apk", moved.getName());
            Assert.assertEquals(new File(files, "my_file.apk").getCanonicalFile(), moved.getCanonicalFile());
            Assert.assertFalse(new File(files, "my;file.apk").exists());
            Assert.assertFalse(temp.exists());
        } finally {
            if (temp.exists()) {
                temp.delete();
            }
        }
    }

    @Test
    public void moveFileReplacesSemicolonInLocalPath() throws IOException {
        File files = temporaryFolder.newFolder("files-semi-dir");
        File temp = FileUtil.createTempFile(files.getAbsolutePath(), "file.apk");
        try {
            writeBytes(temp, "data".getBytes(StandardCharsets.UTF_8));
            Customer customer = new Customer();
            customer.setFilesDir("");

            File moved = FileUtil.moveFile(customer, files.getAbsolutePath(), "my;dir", temp.getAbsolutePath());

            Assert.assertNotNull(moved);
            Assert.assertEquals(new File(files, "my_dir/file.apk").getCanonicalFile(), moved.getCanonicalFile());
            Assert.assertFalse(new File(files, "my;dir").exists());
        } finally {
            if (temp.exists()) {
                temp.delete();
            }
        }
    }

    private static void writeBytes(File file, byte[] bytes) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(bytes);
        }
    }
}
