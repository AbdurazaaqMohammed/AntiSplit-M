package com.abdurazaaqmohammed.utils;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Run with app_process and the debug APK on CLASSPATH. Pass an empty scratch directory. */
public final class ArchiveInputTest {
    private static final long UNKNOWN = AssetFileDescriptor.UNKNOWN_LENGTH;

    private static byte[] fixture(String name) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry(name));
            out.write(new byte[]{4, 5, 6});
        }
        return bytes.toByteArray();
    }

    private static SplitArchive open(ParcelFileDescriptor fd, long start, long length, File cache)
            throws IOException {
        try (AssetFileDescriptor asset = new AssetFileDescriptor(fd, start, length)) {
            return ArchiveInput.open(asset, cache);
        }
    }

    private static ParcelFileDescriptor read(File file) throws IOException {
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private static ParcelFileDescriptor pipe(byte[] bytes) throws IOException {
        ParcelFileDescriptor[] ends = ParcelFileDescriptor.createPipe();
        try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(ends[1])) {
            out.write(bytes);
        }
        return ends[0];
    }

    private static void check(SplitArchive archive, File dir, String name) throws IOException {
        try (SplitArchive input = archive) {
            if (!input.names().equals(Collections.singletonList(name))) throw new AssertionError(name);
            input.extract(dir, null);
            File module = new File(dir, "module_0.apk");
            if (module.length() != 3 || !module.delete()) throw new AssertionError("extraction");
        }
    }

    private static int descriptorsFor(String path) throws IOException {
        String[] descriptors = new File("/proc/self/fd").list();
        if (descriptors == null) throw new IOException("Cannot list descriptors");
        int count = 0;
        for (String descriptor : descriptors) {
            try {
                String target = Os.readlink("/proc/self/fd/" + descriptor);
                if (target.equals(path) || target.equals(path + " (deleted)")
                        || target.startsWith(path + "/splits_")) count++;
            } catch (ErrnoException gone) {
                // Listing /proc/self/fd can include the descriptor used to list it.
                if (gone.errno != android.system.OsConstants.ENOENT) throw new IOException(gone);
            }
        }
        return count;
    }

    private static void providerCloseFailure(File dir, byte[] zip, boolean copied) throws Exception {
        File cache = new File(dir, "close-cache");
        if (!cache.mkdir()) throw new AssertionError("cache directory");
        File source = new File(dir, "close-source.zip");
        try (FileOutputStream out = new FileOutputStream(source)) {
            out.write(zip);
            if (copied) out.write(0); // A bounded prefix must take the copy path.
        }
        String sourcePath = source.getCanonicalPath();
        String archivePath = copied ? cache.getCanonicalPath() : sourcePath;
        IOException failure = new IOException("injected provider close failure");
        int[] closes = {0};
        AssetFileDescriptor asset = new AssetFileDescriptor(read(source), 0,
                copied ? zip.length : UNKNOWN) {
            @Override public void close() throws IOException {
                closes[0]++;
                // Verify that close fails after the archive has acquired its ZIP descriptor.
                int live = descriptorsFor(archivePath);
                try {
                    super.close();
                } finally {
                    if (live < (copied ? 1 : 2))
                        throw new AssertionError("archive was not open before provider close");
                }
                throw failure;
            }
        };
        ContentProvider provider = new ContentProvider() {
            @Override public AssetFileDescriptor openAssetFile(Uri uri, String mode) { return asset; }
            @Override public boolean onCreate() { return true; }
            @Override public String getType(Uri uri) { return "application/zip"; }
            @Override public Cursor query(Uri uri, String[] projection, String selection,
                    String[] selectionArgs, String sortOrder) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
            @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
            @Override public int update(Uri uri, ContentValues values, String selection,
                    String[] selectionArgs) { return 0; }
        };
        // app_process does not attach an application. The wrapped resolver needs one.
        Class<?> activityThread = Class.forName("android.app.ActivityThread");
        Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
        if (thread == null) {
            if (android.os.Looper.getMainLooper() == null) android.os.Looper.prepareMainLooper();
            thread = activityThread.getMethod("systemMain").invoke(null);
        }
        Context systemContext = (Context) activityThread.getMethod("getSystemContext").invoke(thread);
        ContentResolver resolver = ContentResolver.wrap(provider);
        Context context = new ContextWrapper(systemContext) {
            @Override public ContentResolver getContentResolver() { return resolver; }
            @Override public File getCacheDir() { return cache; }
        };
        try (SplitArchive ignored = ArchiveInput.open(context, Uri.parse("content://archive-input/fixture"))) {
            throw new AssertionError("ignored provider close failure");
        } catch (IOException expected) {
            if (expected != failure) throw new AssertionError("replaced original exception", expected);
        }
        if (closes[0] != 1) throw new AssertionError("provider close count");
        if (descriptorsFor(sourcePath) != 0 || descriptorsFor(cache.getCanonicalPath()) != 0)
            throw new AssertionError("archive descriptor leak");
        if (cache.list().length != 0) throw new AssertionError("cache leak");
        if (!source.delete() || !cache.delete()) throw new AssertionError("fixture cleanup");
        System.out.println("PASS provider close failure, original exception and "
                + (copied ? "copied" : "direct") + " archive cleanup");
    }

    private static void suppressedCleanup() throws Exception {
        java.lang.reflect.Method close = ArchiveInput.class.getDeclaredMethod(
                "closeAfterFailure", Closeable.class, Throwable.class);
        close.setAccessible(true);
        IOException failure = new IOException("original");
        IOException cleanup = new IOException("cleanup");
        close.invoke(null, (Closeable) () -> { throw cleanup; }, failure);
        if (failure.getSuppressed().length != 1 || failure.getSuppressed()[0] != cleanup)
            throw new AssertionError("missing suppressed cleanup failure");
        close.invoke(null, (Closeable) () -> { throw failure; }, failure);
        if (failure.getSuppressed().length != 1)
            throw new AssertionError("self-suppression");
        System.out.println("PASS suppressed cleanup failure and self-suppression guard");
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        if (dir.list().length != 0) throw new AssertionError("need empty scratch directory");
        File source = new File(dir, "source.zip");
        byte[] zip = fixture("base.apk");
        try (FileOutputStream out = new FileOutputStream(source)) {
            out.write(zip);
        }
        // A regular file in place of the cache directory makes accidental copying fail.
        check(open(read(source), 0, UNKNOWN, source), dir, "base.apk");
        check(open(read(source), 0, zip.length, source), dir, "base.apk");
        if (source.length() != zip.length) throw new AssertionError("changed source");
        System.out.println("PASS whole descriptors without a writable cache");
        byte[] tail = fixture("other.apk");
        File second = new File(dir, "second.zip");
        try (FileOutputStream out = new FileOutputStream(second)) {
            out.write(tail);
        }
        // The OS may recycle the provider's descriptor number while a picker holds the ZIP.
        second.setLastModified(source.lastModified());
        try (SplitArchive first = open(read(source), 0, UNKNOWN, source)) {
            check(open(read(second), 0, UNKNOWN, source), dir, "other.apk");
            if (!first.names().equals(Collections.singletonList("base.apk"))) throw new AssertionError();
        }
        if (!second.delete()) throw new AssertionError("missing second input");
        System.out.println("PASS independent open archives");
        try (FileOutputStream out = new FileOutputStream(source, true)) {
            out.write(tail);
        }
        check(open(read(source), 0, zip.length, dir), dir, "base.apk");
        check(open(read(source), zip.length, tail.length, dir), dir, "other.apk");
        if (!source.delete()) throw new AssertionError("missing source");
        System.out.println("PASS bounded prefix and nonzero-offset slice");
        check(open(pipe(zip), 0, UNKNOWN, dir), dir, "base.apk");
        try (SplitArchive ignored = open(pipe(new byte[]{1}), 0, UNKNOWN, dir)) {
            throw new AssertionError("accepted malformed stream");
        } catch (java.util.zip.ZipException expected) {
            if (dir.list().length != 0) throw new AssertionError("cache leak");
        }
        System.out.println("PASS one-shot pipe, malformed stream and cleanup");
        providerCloseFailure(dir, zip, false);
        providerCloseFailure(dir, zip, true);
        suppressedCleanup();
    }
}
