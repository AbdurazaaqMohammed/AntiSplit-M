import com.reandroid.apk.APKLogger;
import com.reandroid.apk.ApkModule;
import com.reandroid.apk.ApkBundle;
import com.reandroid.archive.ArchiveFile;
import com.reandroid.archive.ZipEntryMap;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Host-only regression for archive ownership during module setup. */
public class ApkModuleOwnershipTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        File apk = Files.createTempFile("module-ownership-", ".apk").toFile();
        File framework = Files.createTempFile("module-framework-", ".apk").toFile();
        try {
            writeZip(apk);
            writeZip(framework);
            successfulOwnership(apk);
            // Warm class loading and the handle counter before taking the baseline.
            failures(apk, framework, 4);
            long before = openHandles();
            failures(apk, framework, 64);
            long after = openHandles();
            System.out.println("Open handles/descriptors: before=" + before + ", after=" + after);
            check(after <= before + 8, "failed setup leaked handles (192 attempted loads)");
            suppressedCleanup(apk);
            bundleCleanup();
            System.out.println("PASS: " + checks + " checks");
        } finally {
            // Delete only files created by this test. Deletion is not the leak oracle.
            Files.deleteIfExists(apk.toPath());
            Files.deleteIfExists(framework.toPath());
        }
    }

    private static void writeZip(File file) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
            out.putNextEntry(new ZipEntry("assets/probe"));
            out.write(new byte[]{1, 2, 3});
            out.closeEntry();
        }
    }

    private static void successfulOwnership(File apk) throws Exception {
        assertOwned(ApkModule.loadApkFile(apk, "probe"));
        assertOwned(ApkModule.loadApkFile(null, apk, (File[]) null));
        assertOwned(ApkModule.loadApkFile(null, apk, new File[]{null}));
    }

    private static void assertOwned(ApkModule module) throws Exception {
        Field field = ApkModule.class.getDeclaredField("mCloseable");
        field.setAccessible(true);
        ArchiveFile archive = (ArchiveFile) field.get(module);
        try {
            check(archive.getZipInput().isOpen(), "returned module keeps archive open");
            try (InputStream in = module.getInputSource("assets/probe").openStream()) {
                check(in.read() == 1, "returned module can read its archive");
            }
        } finally {
            module.close();
        }
        check(!archive.getZipInput().isOpen(), "module.close closes owned archive");
    }

    private static void failures(File apk, File framework, int repetitions) throws Exception {
        RuntimeException runtime = new IllegalStateException("injected logger runtime");
        Error error = new AssertionError("injected logger error");
        for (int i = 0; i < repetitions; i++) {
            try {
                ApkModule.loadApkFile((APKLogger) null, apk, apk);
                throw new AssertionError("self-framework accepted");
            } catch (IOException expected) {
                check(expected.getMessage().startsWith("External framework should be different:"),
                        "preserve self-framework IOException");
            }
            loggerFailure(apk, framework, runtime);
            loggerFailure(apk, framework, error);
        }
    }

    private static void loggerFailure(File apk, File framework, Throwable failure) throws Exception {
        final boolean[] called = {false};
        APKLogger logger = new APKLogger() {
            public void logMessage(String message) {
                called[0] = true;
                check(message.startsWith("Loading external framework:"), "fail during framework setup");
                if (failure instanceof RuntimeException) throw (RuntimeException) failure;
                throw (Error) failure;
            }
            public void logError(String message, Throwable error) { }
            public void logVerbose(String message) { }
        };
        try {
            ApkModule.loadApkFile(logger, apk, framework);
            throw new AssertionError("logger failure swallowed");
        } catch (RuntimeException | Error actual) {
            check(actual == failure && called[0], "preserve original logger throwable");
        }
    }

    private static void suppressedCleanup(File apk) throws Exception {
        Method cleanup = ApkModule.class.getDeclaredMethod("closeFailedLoad", ArchiveFile.class, Throwable.class);
        cleanup.setAccessible(true);
        Throwable[] failures = {new IOException("close IO"),
                new IllegalStateException("close runtime"), new AssertionError("close error")};
        for (Throwable closeFailure : failures) {
            ArchiveFile archive = new ArchiveFile(apk) {
                public void close() throws IOException {
                    super.close();
                    if (closeFailure instanceof IOException) throw (IOException) closeFailure;
                    if (closeFailure instanceof RuntimeException) throw (RuntimeException) closeFailure;
                    throw (Error) closeFailure;
                }
            };
            Throwable original = new IOException("setup failure");
            cleanup.invoke(null, archive, original);
            check(original.getSuppressed().length == 1
                    && original.getSuppressed()[0] == closeFailure, "suppress cleanup failure");
            check(!archive.getZipInput().isOpen(), "cleanup closes test archive");
        }
    }

    private static void bundleCleanup() throws Exception {
        Throwable[] firstFailures = {new IOException("bundle IO"),
                new IllegalStateException("bundle runtime"), new AssertionError("bundle error")};
        for (Throwable first : firstFailures) {
            ApkBundle bundle = new ApkBundle();
            int[] attempts = {0};
            Throwable later = new IOException("later cleanup");
            for (int i = 0; i < 3; i++) {
                bundle.addModule(new ApkModule("cleanup_" + i, new ZipEntryMap()) {
                    public void close() throws IOException {
                        int attempt = attempts[0]++;
                        // Use invocation order, not HashMap iteration order.
                        Throwable failure = attempt == 0 ? first : attempt == 1 ? later : first;
                        if (failure instanceof IOException) throw (IOException) failure;
                        if (failure instanceof RuntimeException) throw (RuntimeException) failure;
                        throw (Error) failure;
                    }
                });
            }
            Throwable actual = null;
            try { bundle.close(); } catch (IOException | RuntimeException | Error failure) { actual = failure; }
            check(actual == first, "bundle preserves first cleanup throwable and type");
            check(attempts[0] == 3, "bundle attempts every module close");
            check(first.getSuppressed().length == 1 && first.getSuppressed()[0] == later,
                    "bundle suppresses later failures without self-suppression");
            check(bundle.countModules() == 0, "bundle clears ownership after failed close");
            bundle.close();
            check(attempts[0] == 3, "bundle repeated close does not close modules again");
        }
        ApkBundle empty = new ApkBundle();
        empty.close();
        check(empty.countModules() == 0, "empty bundle close succeeds");
    }

    private static long openHandles() throws Exception {
        if (System.getProperty("os.name").startsWith("Windows")) {
            // Windows permits some open-file renames/deletes. Count JVM handles instead.
            String pid = ManagementFactory.getRuntimeMXBean().getName().split("@")[0];
            Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                    "-Command", "(Get-Process -Id " + Long.parseLong(pid) + ").HandleCount")
                    .redirectErrorStream(true).start();
            String output;
            try (InputStream in = process.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
            }
            if (process.waitFor() != 0) throw new IOException("Handle counter failed: " + output);
            return Long.parseLong(output);
        }
        Object bean = ManagementFactory.getOperatingSystemMXBean();
        Method count = Class.forName("com.sun.management.UnixOperatingSystemMXBean")
                .getMethod("getOpenFileDescriptorCount");
        return ((Number) count.invoke(bean)).longValue();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
