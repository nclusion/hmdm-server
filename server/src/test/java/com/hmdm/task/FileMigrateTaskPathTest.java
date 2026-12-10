package com.hmdm.task;

import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ConfigurationFile;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.UploadedFile;
import com.hmdm.persistence.mapper.ConfigurationFileMapper;
import com.hmdm.persistence.mapper.UploadedFileMapper;
import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * <p>{@link FileMigrateTask} reads the file path of each legacy configuration file row from the database and looks
 * at that file on disk. A path that leaves the customer files directory must not reach the disk outside: the task
 * leaves such a row as it is, and neither migrates nor deletes it. Rows with a path inside the directory keep the
 * upstream behavior.</p>
 *
 * <p>The mappers are JDK proxy stubs: the Mockito 1.x on the test classpath cannot create mocks on Java 17.</p>
 */
public class FileMigrateTaskPathTest {

    private static final int CUSTOMER_ID = 5;
    private static final int CONFIGURATION_ID = 7;
    private static final int UPLOADED_FILE_ID = 11;

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private File files;
    private File customerDir;
    private File outside;
    private Customer customer;
    private boolean configurationMissing;
    private boolean customerMissing;
    private boolean uploadedFileMissing;
    private final List<String> calls = Collections.synchronizedList(new ArrayList<String>());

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
    public void migratesARowWhoseFileIsInsideTheCustomerDirectory() throws Exception {
        write(new File(customerDir, "a.txt"));

        run(row("a.txt"));

        assertEquals(asList("uploadedFile.update:a.txt", "configurationFile.updateOldStyle"), calls);
    }

    @Test
    public void deletesARowWhoseFileIsMissingInsideTheCustomerDirectory() {
        run(row("missing.txt"));

        assertEquals(asList("configurationFile.delete"), calls);
    }

    @Test
    public void logsTheRowIdButNotThePathWhenItDeletesARow() {
        Logger taskLogger = Logger.getLogger(FileMigrateTask.class.getName());
        CapturingAppender appender = new CapturingAppender();
        taskLogger.addAppender(appender);
        try {
            run(row("client-name-sentinel.txt"));
        } finally {
            taskLogger.removeAppender(appender);
        }

        assertEquals(asList("configurationFile.delete"), calls);
        String deleteLine = appender.lines.stream().filter(l -> l.contains("deleting")).findFirst().orElse("");
        assertTrue("the delete line must name the row: " + appender.lines, deleteLine.contains("id=3"));
        for (String line : appender.lines) {
            assertFalse("a log line names the client path: " + line, line.contains("client-name-sentinel"));
        }
    }

    @Test
    public void namesTheRowIdWhenItDeletesARowWithNoConfiguration() {
        configurationMissing = true;

        assertEquals("Config file id=3: configuration missing, deleting", deleteLine(row("a.txt")));
    }

    @Test
    public void namesTheRowIdWhenItDeletesARowWithNoCustomer() {
        customerMissing = true;

        assertEquals("Config file id=3: customer missing, deleting", deleteLine(row("a.txt")));
    }

    @Test
    public void namesTheRowIdWhenItDeletesARowWithNoUploadedFile() {
        uploadedFileMissing = true;

        assertEquals("Config file id=3: uploaded file row missing (fileId=" + UPLOADED_FILE_ID + "), deleting",
                deleteLine(row("a.txt")));
    }

    @Test
    public void leavesARowWhosePathClimbsOut() {
        run(row("../../outside/secret.txt"));

        assertEquals(Collections.emptyList(), calls);
    }

    @Test
    public void neverMigratesARowAgainstAnAbsolutePathOutside() {
        run(row(new File(outside, "secret.txt").getAbsolutePath()));

        assertTrue("an absolute path must not migrate against the outside file: " + calls,
                !calls.contains("uploadedFile.update:" + new File(outside, "secret.txt").getAbsolutePath()));
    }

    @Test
    public void leavesARowWhoseFileIsASymlinkThatLeavesTheCustomerDirectory() {
        assumeTrue(symlink(new File(customerDir, "a.txt"), new File(outside, "secret.txt")));

        run(row("a.txt"));

        assertEquals(Collections.emptyList(), calls);
    }

    @Test
    public void leavesARowWhoseCustomerDirectoryClimbsOut() {
        customer.setFilesDir("../outside");

        run(row("secret.txt"));

        assertEquals(Collections.emptyList(), calls);
    }

    private String deleteLine(ConfigurationFile row) {
        Logger taskLogger = Logger.getLogger(FileMigrateTask.class.getName());
        CapturingAppender appender = new CapturingAppender();
        taskLogger.addAppender(appender);
        try {
            run(row);
        } finally {
            taskLogger.removeAppender(appender);
        }
        assertEquals(asList("configurationFile.delete"), calls);
        return appender.lines.stream().filter(l -> l.contains("deleting")).findFirst().orElse("");
    }

    private ConfigurationFile row(String filePath) {
        ConfigurationFile row = new ConfigurationFile();
        row.setId(3);
        row.setConfigurationId(CONFIGURATION_ID);
        row.setFileId(UPLOADED_FILE_ID);
        row.setFilePath(filePath);
        row.setDevicePath("/sdcard/a.txt");
        row.setRemove(false);
        return row;
    }

    private void run(ConfigurationFile row) {
        ConfigurationFileMapper configurationFileMapper = proxy(ConfigurationFileMapper.class, (method, args) -> {
            switch (method) {
                case "getOldStyleConfigurationFiles":
                    return new ArrayList<>(Collections.singletonList(row));
                case "deleteConfigurationFile":
                    calls.add("configurationFile.delete");
                    return null;
                case "updateOldStyleConfigurationFile":
                    calls.add("configurationFile.updateOldStyle");
                    return null;
                case "countFileUsedAsConfigFile":
                    return 0L;
                default:
                    return null;
            }
        });
        UploadedFileMapper uploadedFileMapper = proxy(UploadedFileMapper.class, (method, args) -> {
            switch (method) {
                case "findById":
                    if (uploadedFileMissing) {
                        return null;
                    }
                    UploadedFile file = new UploadedFile();
                    file.setId(UPLOADED_FILE_ID);
                    file.setCustomerId(CUSTOMER_ID);
                    return file;
                case "update":
                    calls.add("uploadedFile.update:" + ((UploadedFile) args[0]).getFilePath());
                    return null;
                case "findOrphaned":
                    return new ArrayList<UploadedFile>();
                default:
                    return null;
            }
        });
        UnsecureDAO unsecureDAO = new UnsecureDAO(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                files.getAbsolutePath(), 1, "com.example.launcher") {
            @Override
            public boolean isSingleCustomer() {
                return false;
            }

            @Override
            public Configuration getConfigurationById(Integer id) {
                if (configurationMissing) {
                    return null;
                }
                Configuration configuration = new Configuration();
                configuration.setId(id);
                configuration.setCustomerId(CUSTOMER_ID);
                return configuration;
            }

            @Override
            public Customer getCustomerByIdUnsecure(Integer id) {
                return customerMissing ? null : customer;
            }

            @Override
            public List<Customer> getAllCustomersUnsecure() {
                return Collections.singletonList(customer);
            }
        };

        new FileMigrateTask(configurationFileMapper, uploadedFileMapper, unsecureDAO, files.getAbsolutePath()).run();
    }

    static class CapturingAppender extends AppenderSkeleton {
        final List<String> lines = Collections.synchronizedList(new ArrayList<String>());

        @Override
        protected void append(LoggingEvent event) {
            lines.add(event.getRenderedMessage());
        }

        @Override
        public void close() {
        }

        @Override
        public boolean requiresLayout() {
            return false;
        }
    }

    interface Handler {
        Object handle(String method, Object[] args);
    }

    private static <T> T proxy(Class<T> type, Handler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    Object result = handler.handle(method.getName(), args);
                    if (result == null && method.getReturnType().isPrimitive()) {
                        if (method.getReturnType() == boolean.class) {
                            return false;
                        }
                        if (method.getReturnType() == long.class) {
                            return 0L;
                        }
                        if (method.getReturnType() == void.class) {
                            return null;
                        }
                        return 0;
                    }
                    return result;
                }));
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
