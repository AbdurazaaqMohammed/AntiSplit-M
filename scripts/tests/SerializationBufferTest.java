package com.reandroid.archive.writer;

import com.reandroid.archive.Archive;
import com.reandroid.archive.InputSource;
import com.reandroid.archive.block.LocalFileHeader;
import com.reandroid.archive.io.CountingOutputStream;
import com.reandroid.archive.io.ZipByteOutput;
import com.reandroid.archive.io.ZipFileOutput;
import com.reandroid.archive.io.ZipOutput;
import com.reandroid.archive.io.ZipStreamOutput;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.*;

/** Host test. Open java.io and java.util.zip to ALL-UNNAMED for cleanup checks. */
public final class SerializationBufferTest {
    private static final int BUFFER = 64 * 1024;
    private static int checks;

    public static void main(String[] args) throws Exception {
        for (int backend = 0; backend < 3; backend++) {
            for (int method : new int[]{Archive.STORED, Archive.DEFLATED}) {
                matrix(backend, method);
            }
        }
        failures();
        large();
        System.out.println("PASS serialization buffering: " + checks
                + " entries/failures; file/byte/stream, CRC/sizes, flush/finish, ownership,"
                + " deflater cleanup, 96 MiB synthetic entries");
    }

    private static void matrix(int backend, int method) throws Exception {
        File file = File.createTempFile("serialization-buffer-", ".bin");
        TrackingOutput sink = new TrackingOutput(true);
        ZipOutput output = backend == 0 ? new ZipFileOutput(file)
                : backend == 1 ? new ZipByteOutput() : new ZipStreamOutput(sink);
        ByteArrayOutputStream expectedRaw = new ByteArrayOutputStream();
        try {
            for (int size : new int[]{0, 1, BUFFER - 1, BUFFER, BUFFER + 1, 3 * BUFFER + 123}) {
                long start = output.position();
                Source source = new Source(size, method, false, true);
                OutputSource entry = new OutputSource(source);
                entry.writeBuffer(output);
                LocalFileHeader header = entry.getLocalFileHeader();
                byte[] all = backend == 0 ? Files.readAllBytes(file.toPath())
                        : backend == 1 ? ((ZipByteOutput) output).toByteArray() : sink.bytes.toByteArray();
                byte[] raw = Arrays.copyOfRange(all, (int) start, all.length);
                byte[] plain = method == Archive.STORED ? raw : inflate(raw);
                byte[] expected = new byte[size];
                fill(expected, 0);
                require(Arrays.equals(plain, expected), "content backend=" + backend + " size=" + size);
                CRC32 crc = new CRC32();
                crc.update(expected);
                require(header.getSize() == size && header.getCompressedSize() == raw.length
                        && header.getCrc() == crc.getValue() && header.getMethod() == method, "metadata");
                require(output.position() == start + raw.length, "position/flush");
                require(source.disposed && !sink.closed && output.isOpen(), "ownership/dispose");
                if (source.deflater != null) requireEnded(source.deflater);
                if (method == Archive.STORED) expectedRaw.write(expected);
                checks++;
            }
            if (method == Archive.STORED && backend == 2) {
                require(Arrays.equals(expectedRaw.toByteArray(), sink.bytes.toByteArray()), "stored raw bytes");
                require(sink.writes < 100, "tiny writes were not coalesced: " + sink.writes);
            }
        } finally {
            output.close();
            require(file.delete(), "delete temporary file");
        }
    }

    private static void failures() throws Exception {
        for (int method : new int[]{Archive.STORED, Archive.DEFLATED}) {
            for (boolean sourceFailure : new boolean[]{true, false}) {
                TrackingOutput sink = new TrackingOutput(false);
                sink.failFlush = !sourceFailure;
                ZipStreamOutput output = new ZipStreamOutput(sink);
                Source source = new Source(BUFFER + 29, method, sourceFailure, true);
                try {
                    new OutputSource(source).writeBuffer(output);
                    throw new AssertionError("expected failure");
                } catch (IOException expected) {
                    require(expected.getMessage().equals(sourceFailure ? "source failure" : "flush failure"),
                            "primary failure: " + expected);
                }
                require(!sink.closed && output.isOpen() && !source.disposed, "failure ownership/dispose");
                if (source.deflater != null) requireEnded(source.deflater);
                sink.failFlush = false;
                new OutputSource(new Source(17, method, false, false)).writeBuffer(output);
                require(!sink.closed, "shared output closed after failure");
                output.close();
                checks++;
            }
        }
    }

    private static void large() throws Exception {
        // Much larger than -Xmx24m; neither source nor destination retains the entry.
        for (int method : new int[]{Archive.STORED, Archive.DEFLATED}) {
            TrackingOutput sink = new TrackingOutput(false);
            ZipStreamOutput output = new ZipStreamOutput(sink);
            Source source = new Source(96 * 1024 * 1024 + 7, method, false, false);
            OutputSource entry = new OutputSource(source);
            entry.writeBuffer(output);
            LocalFileHeader header = entry.getLocalFileHeader();
            require(header.getSize() == source.size && header.getCrc() == source.crc.getValue()
                    && header.getCompressedSize() == sink.count, "large metadata");
            require(source.disposed && !sink.closed, "large ownership");
            if (source.deflater != null) requireEnded(source.deflater);
            output.close();
            checks++;
        }
    }

    private static byte[] inflate(byte[] raw) throws IOException {
        Inflater inflater = new Inflater(true);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            InflaterInputStream input = new InflaterInputStream(new ByteArrayInputStream(raw), inflater);
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            require(inflater.finished() && inflater.getRemaining() == 0, "deflate finish/trailing bytes");
            return bytes.toByteArray();
        } finally {
            inflater.end();
        }
    }

    private static void fill(byte[] bytes, int offset) {
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) ((offset + i) * 31 + ((offset + i) >>> 8));
    }

    private static void requireEnded(Deflater deflater) {
        try {
            deflater.deflate(new byte[1]);
            throw new AssertionError("Deflater was not ended");
        } catch (NullPointerException | IllegalStateException expected) {
            // JDK Deflater.ensureOpen rejects a disposed native stream.
        }
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static final class Source extends InputSource {
        final int size;
        final boolean fail;
        final boolean mixed;
        final CRC32 crc = new CRC32();
        boolean disposed;
        Deflater deflater;

        Source(int size, int method, boolean fail, boolean mixed) {
            super("synthetic");
            this.size = size;
            this.fail = fail;
            this.mixed = mixed;
            setMethod(method);
        }

        @Override public InputStream openStream() { throw new AssertionError("must serialize directly"); }
        @Override public void disposeInputSource() { disposed = true; }

        @Override public long write(OutputStream output) throws IOException {
            require(output instanceof BufferedOutputStream, "buffer must precede accounting");
            try {
                Field field = FilterOutputStream.class.getDeclaredField("out");
                field.setAccessible(true);
                Object counter = field.get(output);
                require(counter instanceof CountingOutputStream, "buffer must precede counter");
                Object downstream = ((CountingOutputStream<?>) counter).getOutputStream();
                if (getMethod() == Archive.DEFLATED) {
                    require(downstream instanceof DeflaterOutputStream, "buffer must precede deflater");
                    // Capture native state for a host-only disposal check.
                    Field def = DeflaterOutputStream.class.getDeclaredField("def");
                    def.setAccessible(true);
                    deflater = (Deflater) def.get(downstream);
                }
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            byte[] chunk = new byte[mixed ? BUFFER + 37 : 8192];
            int position = 0;
            int turn = 0;
            while (position < size) {
                int length = mixed ? new int[]{1, 2, 3, 7, 31, BUFFER + 37}[turn++ % 6] : chunk.length;
                length = Math.min(length, size - position);
                fill(chunk, position);
                output.write(chunk, 0, 0);
                if (length == 1) output.write(chunk[0]);
                else output.write(chunk, 0, length);
                crc.update(chunk, 0, length);
                position += length;
                if (mixed && turn == 3) output.flush();
            }
            if (fail) throw new IOException("source failure");
            return position;
        }
    }

    private static final class TrackingOutput extends OutputStream {
        final ByteArrayOutputStream bytes;
        long count;
        int writes;
        boolean closed;
        boolean failFlush;
        TrackingOutput(boolean retain) { bytes = retain ? new ByteArrayOutputStream() : null; }
        @Override public void write(int value) throws IOException {
            throw new AssertionError("single-byte destination write");
        }
        @Override public void write(byte[] buffer, int offset, int length) throws IOException {
            require(!closed, "write after close");
            writes++;
            count += length;
            if (bytes != null) bytes.write(buffer, offset, length);
        }
        @Override public void flush() throws IOException {
            if (failFlush) throw new IOException("flush failure");
        }
        @Override public void close() { closed = true; }
    }
}
