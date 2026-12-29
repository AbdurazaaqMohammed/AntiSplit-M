package com.abdurazaaqmohammed.utils;

import android.content.res.AssetFileDescriptor;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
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
    }
}
