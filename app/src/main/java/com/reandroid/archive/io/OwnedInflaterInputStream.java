package com.reandroid.archive.io;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/** A raw ZIP inflater whose native state belongs to this stream. */
public final class OwnedInflaterInputStream extends InflaterInputStream {
    private final Inflater owned;
    private boolean ended;

    private OwnedInflaterInputStream(InputStream input, Inflater inflater) {
        super(input, inflater, 64 * 1024);
        owned = inflater;
    }

    public static OwnedInflaterInputStream open(InputStream input) throws IOException {
        Inflater inflater = null;
        try {
            inflater = new Inflater(true);
            return new OwnedInflaterInputStream(input, inflater);
        } catch (RuntimeException | Error failure) {
            if (inflater != null) inflater.end();
            try { input.close(); } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    @Override
    public void close() throws IOException {
        if (ended) return;
        ended = true;
        try {
            super.close();
        } finally {
            owned.end();
        }
    }

    public static final class TableTooLargeException extends IOException {
        private TableTooLargeException(String message) { super(message); }
    }

    /** Reserve heap for parsing as well as the single inflated byte array. */
    public static int checkedTableLength(long length) throws IOException {
        Runtime runtime = Runtime.getRuntime();
        long used = runtime.totalMemory() - runtime.freeMemory();
        long budget = Math.min(256L * 1024 * 1024,
                Math.min(runtime.maxMemory() / 4, (runtime.maxMemory() - used) / 2));
        if (length < 0 || length > budget) {
            throw new TableTooLargeException("Cannot load compressed resources.arsc: declared size "
                    + length + " bytes exceeds the safe heap budget (" + budget
                    + " bytes), or is invalid. Use a smaller APK or a device with more available heap.");
        }
        return (int) length;
    }

    /** Read one exact table array, without a growing buffer or a final clone. Closes input. */
    public static byte[] readTable(InputStream input, long length) throws IOException {
        try (InputStream stream = input) {
            byte[] bytes = new byte[checkedTableLength(length)];
            int offset = 0;
            while (offset < bytes.length) {
                int count = stream.read(bytes, offset, bytes.length - offset);
                if (count < 0) throw new EOFException("Truncated resources.arsc: expected "
                        + length + " bytes, received " + offset);
                if (count == 0) {
                    int value = stream.read();
                    if (value < 0) throw new EOFException("Truncated resources.arsc at " + offset);
                    bytes[offset++] = (byte) value;
                } else {
                    offset += count;
                }
            }
            if (stream.read() != -1) {
                throw new java.util.zip.ZipException("Invalid resources.arsc: inflated data exceeds declared size " + length);
            }
            return bytes;
        }
    }
}
