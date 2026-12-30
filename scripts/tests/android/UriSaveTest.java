package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/** Local resolver tests of the actual asynchronous URI save path. */
public final class UriSaveTest {
    private interface Checked { void run() throws Exception; }
    private static void main(Instrumentation instrumentation, Checked action) throws Exception {
        Throwable[] failure = new Throwable[1];
        instrumentation.runOnMainSync(() -> {
            try { action.run(); } catch (Throwable error) { failure[0] = error; }
        });
        if (failure[0] instanceof Error) throw (Error) failure[0];
        if (failure[0] != null) throw new Exception(failure[0]);
    }
    private static Field member(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
    private static Object field(Object target, String name) throws Exception { return member(target, name).get(target); }

    private enum Mode { SUCCESS, OPEN_FAILURE, FLUSH_FAILURE, CLOSE_FAILURE }

    private static final class Provider extends ContentProvider {
        final File target;
        final Mode failureMode;
        volatile int opens;
        volatile int closes;
        volatile int queries;
        final CountDownLatch metadataRelease = new CountDownLatch(1);
        volatile ParcelFileDescriptor descriptor;
        final IOException closeFailure = new IOException("Injected destination close failure");
        final IOException flushFailure = new IOException("Injected destination flush failure");
        final java.io.FileNotFoundException openFailure = new java.io.FileNotFoundException("Injected destination open failure");
        Provider(File target, Mode mode) { this.target = target; this.failureMode = mode; }
        @Override public boolean onCreate() { return true; }
        @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
            queries++;
            try {
                if (!metadataRelease.await(5, TimeUnit.SECONDS))
                    throw new IllegalStateException("Metadata gate timed out");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Metadata query interrupted", error);
            }
            MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME});
            cursor.addRow(new Object[]{"destination.apk"});
            return cursor;
        }
        @Override public AssetFileDescriptor openAssetFile(Uri uri, String mode) throws java.io.FileNotFoundException {
            if (!"wt".equals(mode)) throw new AssertionError("Unexpected write mode");
            opens++;
            if (failureMode == Mode.OPEN_FAILURE) throw openFailure;
            descriptor = ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_WRITE_ONLY
                    | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
            return new AssetFileDescriptor(descriptor, 0, AssetFileDescriptor.UNKNOWN_LENGTH) {
                @Override public FileOutputStream createOutputStream() throws IOException {
                    // UNKNOWN_LENGTH represents the whole file. The asset-specific
                    // stream instead bounds writes by getLength(), which is zero
                    // immediately after truncation. Match the framework factory.
                    return new ParcelFileDescriptor.AutoCloseOutputStream(getParcelFileDescriptor()) {
                        @Override public void flush() throws IOException {
                            if (failureMode == Mode.FLUSH_FAILURE) throw flushFailure;
                            super.flush();
                        }
                        @Override public void close() throws IOException {
                            try { super.close(); } finally { closes++; }
                            if (failureMode == Mode.CLOSE_FAILURE) throw closeFailure;
                        }
                    };
                }
            };
        }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
            throw new AssertionError("Expected asset stream path");
        }
        @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
        @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    }

    @SuppressWarnings("unchecked") public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        File root = new File(activity.getCacheDir(), "uri-save-" + UUID.randomUUID());
        if (!root.mkdir()) throw new AssertionError("Cannot create URI save fixtures");
        File source = new File(root, "source.apk");
        File target = new File(root, "destination.apk");
        byte[] bytes = {0, 1, 2, (byte) 255, 10, 13, 42};
        byte[] sentinel = {9, 8, 7, 6};
        try {
            java.nio.file.Files.write(source.toPath(), bytes);
            ClassLoader loader = activity.getClassLoader();
            Class<?> stateType = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.MainActivity$ResultState", true, loader);
            Class<?> apkType = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.MergeController$MergedApk", true, loader);
            Class<?> saveType = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.SaveState", true, loader);
            Class<?> opType = Class.forName(saveType.getName() + "$Operation", true, loader);
            Constructor<?> apkConstructor = apkType.getDeclaredConstructor(File.class, Uri.class, String.class, java.util.List.class);
            apkConstructor.setAccessible(true);
            Constructor<?> opConstructor = opType.getDeclaredConstructor(apkType);
            opConstructor.setAccessible(true);
            Method write = saveType.getDeclaredMethod("writeUri", Context.class, stateType, opType, Uri.class);
            write.setAccessible(true);
            Object retryState = stateType.getConstructor().newInstance();
            Object retryApk = apkConstructor.newInstance(source, Uri.fromFile(source), "source.apk", Collections.emptyList());
            Object independentApk = apkConstructor.newInstance(source, Uri.fromFile(source), "other.apk", Collections.emptyList());
            IOException independentFailure = new IOException("Independent test failure");
            main(instrumentation, () -> ((Map<Object, Throwable>) field(retryState, "saveFailures"))
                    .put(independentApk, independentFailure));
            for (int scenario = 0; scenario < 6; scenario++) {
                final int test = scenario;
                java.nio.file.Files.write(target.toPath(), sentinel);
                Provider provider = new Provider(target, test == 2 ? Mode.CLOSE_FAILURE
                        : test == 3 ? Mode.OPEN_FAILURE : test == 4 ? Mode.FLUSH_FAILURE : Mode.SUCCESS);
                try {
                ContentResolver resolver = ContentResolver.wrap(provider);
                Context context = new ContextWrapper(activity.getApplicationContext()) {
                    @Override public ContentResolver getContentResolver() { return resolver; }
                    @Override public Context getApplicationContext() { return this; }
                };
                Object state = test == 3 || test == 5 ? retryState : stateType.getConstructor().newInstance();
                File input = test == 0 ? new File(root, "missing.apk") : source;
                Object apk = test == 3 || test == 5 ? retryApk
                        : apkConstructor.newInstance(input, Uri.fromFile(input), "source.apk", Collections.emptyList());
                assertSourceClosed(source);
                Object operation = opConstructor.newInstance(apk);
                main(instrumentation, () -> {
                    member(state, "activeSave").set(state, operation);
                    write.invoke(null, context, state, operation, Uri.parse("content://uri-save-test/destination"));
                });
                long deadline = android.os.SystemClock.uptimeMillis() + 10000;
                boolean[] done = {false};
                do {
                    main(instrumentation, () -> done[0] = field(state, "activeSave") == null);
                    if (done[0]) break;
                    android.os.SystemClock.sleep(10);
                } while (android.os.SystemClock.uptimeMillis() < deadline);
                if (!done[0]) throw new AssertionError("URI save completion timed out: " + test);
                Class<?> background = Class.forName("com.abdurazaaqmohammed.utils.BackgroundTask", true, loader);
                Field executor = background.getDeclaredField("EXECUTOR");
                executor.setAccessible(true);
                CountDownLatch barrier = new CountDownLatch(1);
                ((ExecutorService) executor.get(null)).execute(barrier::countDown);
                if (!barrier.await(2, TimeUnit.SECONDS))
                    throw new AssertionError("Shared worker blocked after URI save: " + test);
                if (provider.queries != 0 || provider.metadataRelease.getCount() != 1)
                    throw new AssertionError("Save queried optional metadata: " + test);
                main(instrumentation, () -> {
                    Map<Object, Throwable> failures = (Map<Object, Throwable>) field(state, "saveFailures");
                    Map<Object, String> saved = (Map<Object, String>) field(field(state, "results"), "savedNames");
                    if (test == 1 || test == 5) {
                        if (failures.containsKey(apk) || failures.size() != (test == 5 ? 1 : 0)
                                || !"source.apk".equals(saved.get(apk)) || saved.size() != 1)
                            throw new AssertionError("Readable source not saved with exact identity/name");
                    } else {
                        Throwable error = failures.get(apk);
                        if (failures.size() != (test == 3 ? 2 : 1) || !saved.isEmpty() || !(error instanceof IOException)
                                || (test == 0 && !(error instanceof java.io.FileNotFoundException))
                                || (test == 2 && error != provider.closeFailure)
                                || (test == 3 && error != provider.openFailure)
                                || (test == 4 && error != provider.flushFailure))
                            throw new AssertionError("Original URI save failure not retained: " + test, error);
                    }
                    if ((test == 3 || test == 5) && failures.get(independentApk) != independentFailure)
                        throw new AssertionError("Retry changed an independent APK failure");
                });
                assertSourceClosed(source);
                if (provider.opens != (test == 0 ? 0 : 1) || provider.closes != (test == 0 || test == 3 ? 0 : 1))
                    throw new AssertionError("Destination open/close counts: " + test);
                byte[] actual = java.nio.file.Files.readAllBytes(target.toPath());
                if (!Arrays.equals(actual, test == 0 || test == 3 ? sentinel : bytes))
                    throw new AssertionError("Destination bytes changed unexpectedly: " + test
                            + "; expected=" + Arrays.toString(test == 0 || test == 3 ? sentinel : bytes)
                            + "; actual=" + Arrays.toString(actual));
                if (provider.descriptor != null && provider.descriptor.getFileDescriptor().valid())
                    throw new AssertionError("Destination descriptor remains open");
                } finally {
                    provider.metadataRelease.countDown();
                }
            }
        } finally {
            source.delete(); target.delete(); root.delete();
        }
    }

    private static void assertSourceClosed(File source) throws Exception {
        String canonical = source.getCanonicalPath();
        File[] descriptors = new File("/proc/self/fd").listFiles();
        if (descriptors == null) throw new AssertionError("Cannot inspect source descriptor closure");
        for (File descriptor : descriptors) {
            String target;
            try { target = android.system.Os.readlink(descriptor.getPath()); }
            catch (android.system.ErrnoException error) {
                // Directory enumeration itself can open an fd which has already closed.
                if (error.errno == android.system.OsConstants.ENOENT) continue;
                throw error;
            }
            if (canonical.equals(target) || (canonical + " (deleted)").equals(target))
                throw new AssertionError("Source descriptor remains open");
        }
    }
}
