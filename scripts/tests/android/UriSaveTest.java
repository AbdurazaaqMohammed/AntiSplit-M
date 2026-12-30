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

    private static final class Provider extends ContentProvider {
        final File target;
        final boolean failClose;
        volatile int opens;
        volatile int closes;
        volatile int queries;
        final CountDownLatch metadataRelease = new CountDownLatch(1);
        volatile ParcelFileDescriptor descriptor;
        final IOException closeFailure = new IOException("Injected destination close failure");
        Provider(File target, boolean failClose) { this.target = target; this.failClose = failClose; }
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
            descriptor = ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_WRITE_ONLY
                    | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
            return new AssetFileDescriptor(descriptor, 0, AssetFileDescriptor.UNKNOWN_LENGTH) {
                @Override public FileOutputStream createOutputStream() throws IOException {
                    // UNKNOWN_LENGTH represents the whole file. The asset-specific
                    // stream instead bounds writes by getLength(), which is zero
                    // immediately after truncation. Match the framework factory.
                    return new ParcelFileDescriptor.AutoCloseOutputStream(getParcelFileDescriptor()) {
                        @Override public void close() throws IOException {
                            try { super.close(); } finally { closes++; }
                            if (failClose) throw closeFailure;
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
            for (int scenario = 0; scenario < 3; scenario++) {
                final int test = scenario;
                java.nio.file.Files.write(target.toPath(), sentinel);
                Provider provider = new Provider(target, test == 2);
                try {
                ContentResolver resolver = ContentResolver.wrap(provider);
                Context context = new ContextWrapper(activity.getApplicationContext()) {
                    @Override public ContentResolver getContentResolver() { return resolver; }
                    @Override public Context getApplicationContext() { return this; }
                };
                Object state = stateType.getConstructor().newInstance();
                File input = test == 0 ? new File(root, "missing.apk") : source;
                Object apk = apkConstructor.newInstance(input, Uri.fromFile(input), "source.apk", Collections.emptyList());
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
                    if (test == 1) {
                        if (!failures.isEmpty() || !"source.apk".equals(saved.get(apk)) || saved.size() != 1)
                            throw new AssertionError("Readable source not saved with exact identity/name");
                    } else {
                        Throwable error = failures.get(apk);
                        if (failures.size() != 1 || !saved.isEmpty() || !(error instanceof IOException)
                                || (test == 0 && !(error instanceof java.io.FileNotFoundException))
                                || (test == 2 && error != provider.closeFailure))
                            throw new AssertionError("Original URI save failure not retained: " + test, error);
                    }
                });
                if (provider.opens != (test == 0 ? 0 : 1) || provider.closes != (test == 0 ? 0 : 1))
                    throw new AssertionError("Destination open/close counts: " + test);
                byte[] actual = java.nio.file.Files.readAllBytes(target.toPath());
                if (!Arrays.equals(actual, test == 0 ? sentinel : bytes))
                    throw new AssertionError("Destination bytes changed unexpectedly: " + test
                            + "; expected=" + Arrays.toString(test == 0 ? sentinel : bytes)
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
}
