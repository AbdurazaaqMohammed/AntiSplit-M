package com.abdurazaaqmohammed.utils;

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/** Reads the outer container only. Android's ZipFile uses the platform inflater. */
public final class SplitArchive implements Closeable {
    private final ZipFile zip;
    private final Closeable descriptor;
    private final Map<String, ZipEntry> splits = new LinkedHashMap<>();

    public enum Problem { SINGLE_APK, NO_APKS, NO_SELECTION, TOO_MANY, STORAGE, MISSING_BASE, MIXED }

    public static final class Failure extends IOException {
        public final Problem problem;

        public Failure(Problem problem) {
            super(problem.name());
            this.problem = problem;
        }
    }

    public SplitArchive(File file) throws IOException {
        this(file, null);
    }

    // On success the archive owns the descriptor that keeps its path unique.
    SplitArchive(File file, Closeable descriptor) throws IOException {
        this.descriptor = descriptor;
        zip = new ZipFile(file);
        try {
            if (zip.getEntry("AndroidManifest.xml") != null)
                throw new Failure(Problem.SINGLE_APK);
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.regionMatches(true, name.length() - 4, ".apk", 0, 4))
                    continue;
                if (splits.put(name, entry) != null)
                    throw new ZipException("Duplicate APK entry");
                if (splits.size() > 2048)
                    throw new Failure(Problem.TOO_MANY);
            }
            if (splits.isEmpty())
                throw new Failure(Problem.NO_APKS);
        } catch (IOException | RuntimeException error) {
            zip.close();
            throw error;
        }
    }

    public List<String> names() {
        return new ArrayList<>(splits.keySet());
    }

    public void extract(File directory, List<String> excluded) throws IOException {
        Set<String> exclusions = excluded == null ? null : new HashSet<>(excluded);
        byte[] buffer = new byte[64 * 1024];
        int count = 0;
        long available = directory.getUsableSpace();
        for (ZipEntry entry : splits.values()) {
            if (exclusions != null && exclusions.contains(entry.getName()))
                continue;
            if (entry.getSize() > available)
                throw new Failure(Problem.STORAGE);
            // Never resolve untrusted paths. Equal leaf names must remain distinct modules.
            File target = new File(directory, "module_" + count++ + ".apk");
            if (!target.createNewFile())
                throw new IOException("Module file already exists");
            boolean complete = false;
            try {
                CRC32 crc = new CRC32();
                long size = 0;
                try (InputStream in = zip.getInputStream(entry);
                     FileOutputStream out = new FileOutputStream(target)) {
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                        if (n == 0) throw new ZipException("APK input made no progress");
                        size += n;
                        if (size > entry.getSize())
                            throw new ZipException("APK exceeds declared size");
                        crc.update(buffer, 0, n);
                        out.write(buffer, 0, n);
                    }
                }
                if (size == 0 || size != entry.getSize() || crc.getValue() != entry.getCrc())
                    throw new ZipException("APK size or CRC mismatch");
                available -= size;
                complete = true;
            } finally {
                if (!complete)
                    target.delete();
            }
        }
        if (count == 0)
            throw new Failure(Problem.NO_SELECTION);
    }

    @Override public void close() throws IOException {
        try {
            zip.close();
        } finally {
            if (descriptor != null) descriptor.close();
        }
    }
}
