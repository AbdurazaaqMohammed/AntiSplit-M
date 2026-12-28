package com.reandroid.archive.io;

import android.os.ParcelFileDescriptor;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/** Benchmark only. Bounds are independent of the number of archive entries. */
final class NativeHoles {
    static { System.loadLibrary("asholes"); }
    private static native long fillNative(int fd, ByteBuffer output, int used,
            long[] offsets, int[] destinations, int[] lengths, int count) throws IOException;
    private static boolean reported;
    private static final class Source {
        final ParcelFileDescriptor descriptor;
        final int fd;
        final long size;
        Source(File file) throws IOException {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            fd = descriptor.getFd();
            size = descriptor.getStatSize();
        }
    }
    private final Map<File, Source> sources = new HashMap<>();
    private File lastFile;
    private Source lastSource;
    private final long[] offsets = new long[1024];
    private final int[] destinations = new int[1024], lengths = new int[1024];
    private int count, fd = -1;
    private long calls, bytes, slices;

    void copy(FileChannelOutputStream owner, ByteBuffer buffer, ZipFileInput input,
            long offset, long length) throws IOException {
        if (offset < 0 || length < 0 || offset > Long.MAX_VALUE - length)
            throw new IOException("Invalid source range");
        File file = input.getFile();
        Source source = file == lastFile ? lastSource : sources.get(file);
        if (source == null) {
            source = new Source(file);
            sources.put(file, source);
        }
        lastFile = file;
        lastSource = source;
        long size = source.size;
        if (size < 0 || offset > size || length > size - offset)
            throw new IOException("Source range exceeds file");
        int nextFd = source.fd;
        if (count > 0 && fd != nextFd) owner.flush();
        fd = nextFd;
        while (length > 0) {
            if (!buffer.hasRemaining() || count == offsets.length) owner.flush();
            int n = (int)Math.min(length, buffer.remaining());
            offsets[count] = offset;
            destinations[count] = buffer.position();
            lengths[count++] = n;
            buffer.position(buffer.position() + n);
            offset += n;
            length -= n;
        }
    }

    void fill(ByteBuffer buffer) throws IOException {
        if (count == 0) return;
        bytes += fillNative(fd, buffer, buffer.position(), offsets, destinations, lengths, count);
        calls++;
        slices += count;
        count = 0;
    }

    void close() throws IOException {
        IOException failure = null;
        for (Source p : sources.values()) {
            try { p.descriptor.close(); } catch (IOException e) { failure = e; }
        }
        if (calls > 0 && !reported) {
            reported = true;
            System.out.println("JNI_HOLES nativeCalls=" + calls + " slices=" + slices
                    + " bytes=" + bytes + " sourceOpens=" + sources.size());
        }
        sources.clear();
        lastFile = null;
        lastSource = null;
        if (failure != null) throw failure;
    }
}
