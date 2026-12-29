package com.abdurazaaqmohammed.utils;

import android.content.res.AssetFileDescriptor;
import android.os.ParcelFileDescriptor;

import com.reandroid.apk.ApkBundle;
import com.reandroid.apk.ApkModule;
import com.reandroid.archive.ZipEntryMap;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Run with app_process and the debug APK on CLASSPATH. Pass an empty scratch directory. */
public final class ApkInputTest {
    private static final long UNKNOWN = AssetFileDescriptor.UNKNOWN_LENGTH;

    private static byte[] fixture(byte value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry("assets/payload"));
            out.write(new byte[]{value, 5, 6});
        }
        return bytes.toByteArray();
    }

    private static void write(File file, byte[]... chunks) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            for (byte[] chunk : chunks) out.write(chunk);
        }
    }

    private static ParcelFileDescriptor read(File file) throws IOException {
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private static ApkModule open(ParcelFileDescriptor fd, long start, long length, File cache,
            String name) throws IOException {
        // Close the provider descriptor before callers read or write the module.
        try (AssetFileDescriptor asset = new AssetFileDescriptor(fd, start, length)) {
            return ApkInput.open(asset, cache, name);
        }
    }

    private static ParcelFileDescriptor pipe(byte[] bytes) throws IOException {
        ParcelFileDescriptor[] ends = ParcelFileDescriptor.createPipe();
        try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(ends[1])) {
            out.write(bytes);
        }
        return ends[0];
    }

    private static byte[] bytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[256];
        int size;
        while ((size = in.read(buffer)) != -1) out.write(buffer, 0, size);
        return out.toByteArray();
    }

    private static void check(ApkModule module, byte value) throws IOException {
        try (InputStream input = module.getInputSource("assets/payload").openStream()) {
            if (!Arrays.equals(bytes(input), new byte[]{value, 5, 6}))
                throw new AssertionError("source bytes");
        }
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(module.writeApkBytes()))) {
            ZipEntry entry = zip.getNextEntry();
            if (entry == null || !"assets/payload".equals(entry.getName()))
                throw new AssertionError("written entry");
            if (!Arrays.equals(bytes(zip), new byte[]{value, 5, 6}) || zip.getNextEntry() != null)
                throw new AssertionError("written bytes");
        }
    }

    private static void empty(File cache) {
        if (cache.list().length != 0) throw new AssertionError("cache leak");
    }

    private static void malformed(ParcelFileDescriptor fd, File cache) throws IOException {
        try (ApkModule ignored = open(fd, 0, UNKNOWN, cache, "bad")) {
            throw new AssertionError("accepted malformed ZIP");
        } catch (IOException expected) {
            if (expected instanceof InterruptedIOException) throw expected;
        }
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        empty(dir);
        File cache = new File(dir, "cache");
        if (!cache.mkdir()) throw new AssertionError("cache directory");
        File first = new File(dir, "first.apk");
        File second = new File(dir, "second.apk");
        byte[] zip = fixture((byte) 4);
        byte[] other = fixture((byte) 9);
        write(first, zip);
        write(second, other);
        for (long length : new long[]{UNKNOWN, zip.length}) {
            // A regular file in place of a directory forbids accidental cache copies.
            try (ApkModule module = open(read(first), 0, length, first, "whole")) {
                check(module, (byte) 4);
                module.close(); // Owner close is idempotent.
            }
        }
        try (InputStream input = new FileInputStream(first)) {
            if (!Arrays.equals(bytes(input), zip)) throw new AssertionError("source changed");
        }
        System.out.println("PASS whole descriptors, closed provider, bytes and repeated close");
        second.setLastModified(first.lastModified());
        try (ApkModule one = open(read(first), 0, UNKNOWN, first, "one")) {
            for (int i = 0; i < 16; i++) {
                try (ApkModule two = open(read(second), 0, UNKNOWN, first, "two")) {
                    check(two, (byte) 9);
                    check(one, (byte) 4);
                }
            }
        }
        System.out.println("PASS independent modules and provider descriptor reuse");
        write(first, zip, other);
        try (ApkModule prefix = open(read(first), 0, zip.length, cache, "prefix");
             ApkModule slice = open(read(first), zip.length, other.length, cache, "slice")) {
            check(prefix, (byte) 4);
            check(slice, (byte) 9);
        }
        empty(cache);
        try (ApkModule streamed = open(pipe(zip), 0, UNKNOWN, cache, "pipe")) {
            check(streamed, (byte) 4);
        }
        empty(cache);
        System.out.println("PASS bounded prefix, offset slice and one-shot pipe");
        write(first, new byte[]{1});
        // This cache must not be touched when parsing a directly opened malformed ZIP.
        try {
            open(read(first), 0, UNKNOWN, first, "bad");
            throw new AssertionError("accepted malformed direct input");
        } catch (IOException expected) {
            if (expected.getMessage() != null && expected.getMessage().contains("Not a directory"))
                throw new AssertionError("malformed direct input tried cache", expected);
        }
        malformed(pipe(new byte[]{1}), cache);
        empty(cache);
        ParcelFileDescriptor cancelled = pipe(zip);
        Thread.currentThread().interrupt();
        try {
            open(cancelled, 0, UNKNOWN, cache, "cancelled");
            throw new AssertionError("ignored cancellation");
        } catch (InterruptedIOException expected) {
            // The caller clears the worker's interrupt state.
        } finally {
            Thread.interrupted();
        }
        empty(cache);
        // Interrupt after entry, so FileUtils must clean a partial copy.
        try (AssetFileDescriptor asset = new AssetFileDescriptor(pipe(zip), 0, UNKNOWN) {
            @Override public FileInputStream createInputStream() throws IOException {
                FileInputStream input = super.createInputStream();
                Thread.currentThread().interrupt();
                return input;
            }
        }) {
            try {
                ApkInput.open(asset, cache, "copy_cancelled");
                throw new AssertionError("copy ignored cancellation");
            } catch (InterruptedIOException expected) {
                // FileUtils stops before writing. The owner removes the copy.
            } finally {
                Thread.interrupted();
            }
        }
        empty(cache);
        System.out.println("PASS malformed direct/fallback and cancellation cleanup");
        try (ApkBundle bundle = new ApkBundle(0)) {
            bundle.addModule(open(pipe(zip), 0, UNKNOWN, cache, "module_0"));
            bundle.addModule(open(pipe(new byte[]{1}), 0, UNKNOWN, cache, "module_1"));
            throw new AssertionError("accepted partial selection");
        } catch (IOException expected) {
            empty(cache);
        }
        ApkBundle bundle = new ApkBundle(0);
        final int[] closed = {0};
        for (int i = 0; i < 2; i++) {
            ApkModule failing = new ApkModule("failure_" + i, new ZipEntryMap());
            failing.setCloseable(() -> { closed[0]++; throw new IOException("close"); });
            bundle.addModule(failing);
        }
        bundle.addModule(open(pipe(zip), 0, UNKNOWN, cache, "cleanup"));
        try {
            bundle.close();
            throw new AssertionError("missing close failure");
        } catch (IOException expected) {
            if (closed[0] != 2 || expected.getSuppressed().length != 1 || bundle.countModules() != 0)
                throw new AssertionError("incomplete bundle cleanup", expected);
        }
        bundle.close();
        empty(cache);
        if (!first.delete() || !second.delete() || !cache.delete()) throw new AssertionError("cleanup");
        empty(dir);
        System.out.println("PASS partial selection and bundle close failure cleanup");
    }
}
