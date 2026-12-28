import com.reandroid.archive.ArchiveFile;
import com.reandroid.archive.InputSource;
import com.reandroid.common.FileChannelInputStream;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.*;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Host-only regression tests for bounded file reads. */
public class ArchiveReadTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        File file = File.createTempFile("archive-read-", ".bin");
        File output = File.createTempFile("archive-read-out-", ".bin");
        File zip = File.createTempFile("archive-read-", ".zip");
        try {
            byte[] data = new byte[300000];
            for (int i = 0; i < data.length; i++) data[i] = (byte) (i * 31);
            Files.write(file.toPath(), data);
            slices(file, data);
            transfers(file, output, data);
            sourceReads();
            archives(zip, output);
            System.out.println("PASS: " + checks + " checks");
        } finally {
            // Delete only the three files created by this test.
            Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(output.toPath());
            Files.deleteIfExists(zip.toPath());
        }
    }

    private static void slices(File file, byte[] data) throws Exception {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            TestChannel channel = new TestChannel(raf.getChannel());
            channel.position(17);
            FileChannelInputStream in = new FileChannelInputStream(channel, 200000);
            check(in.read() == (data[17] & 255), "nonzero slice offset");
            // Model LocalFileDirectory's reset + absolute skip for each header.
            for (int offset = 100; offset < 100000; offset += 100) {
                in.reset();
                check(in.skip(offset) == offset, "absolute skip");
                check(in.read() == (data[17 + offset] & 255), "window contents");
            }
            check(channel.readCalls == 1 && channel.bytesRead == 102400,
                    "header reset/skip must reuse the 100 KiB window");
            in.reset();
            in.skip(150000);
            check(in.read() == (data[150017] & 255), "skip outside current window");
            in.reset();
            in.skip(150010);
            int reads = channel.readCalls;
            check(in.read() == (data[150027] & 255) && channel.readCalls == reads,
                    "reset before later window retains that window");
            in.mark(1);
            int expected = in.read();
            in.reset();
            check(in.read() == expected, "mark saves logical position");
            check(in.skip(-1) == 0, "negative skip");
            in.skip(Long.MAX_VALUE);
            check(in.available() == 0 && in.read() == -1, "slice EOF");
            check(in.read(new byte[0]) == 0, "zero-length read at EOF");
            try {
                in.read(new byte[1], -1, 0);
                throw new AssertionError("invalid bounds accepted");
            } catch (IndexOutOfBoundsException expectedException) { checks++; }
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            TestChannel channel = new TestChannel(raf.getChannel());
            channel.maxRead = 3;
            channel.position(data.length - 5);
            FileChannelInputStream in = new FileChannelInputStream(channel, 20, 8);
            byte[] bytes = new byte[20];
            check(in.read(bytes) == 5, "short physical file returns partial read");
            check(Arrays.equals(Arrays.copyOf(bytes, 5), Arrays.copyOfRange(data,
                    data.length - 5, data.length)), "short read contents");
            check(in.read() == -1, "premature EOF terminates");
            check(in.transferTo(new ByteArrayOutputStream()) == 0, "EOF transfer terminates");
            channel.position(0);
            channel.zeroRead = true;
            expectIOException(() -> new FileChannelInputStream(channel, 1).read(),
                    "zero read fails without looping");
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            FileChannelInputStream in = new FileChannelInputStream(raf.getChannel(), 0);
            check(in.read() == -1 && in.skip(1) == 0, "empty slice");
            FileChannelInputStream huge = new FileChannelInputStream(raf.getChannel(),
                    (long) Integer.MAX_VALUE + 100);
            check(huge.available() == Integer.MAX_VALUE, "available does not overflow");
        }
        byte[] padded = FileChannelInputStream.read(file, data.length + 3);
        check(Arrays.equals(Arrays.copyOf(padded, data.length), data)
                && padded[data.length] == 0, "static read preserves probe padding");
    }

    private static void transfers(File file, File output, byte[] data) throws Exception {
        try (RandomAccessFile source = new RandomAccessFile(file, "r");
             RandomAccessFile target = new RandomAccessFile(output, "rw")) {
            TestChannel input = new TestChannel(source.getChannel());
            TestChannel out = new TestChannel(target.getChannel());
            out.zeroTransfer = true;
            input.maxRead = 7;
            out.maxWrite = 3;
            input.position(11);
            target.setLength(0);
            FileChannelInputStream.transfer(input, out, 91);
            check(Arrays.equals(Files.readAllBytes(output.toPath()),
                    Arrays.copyOfRange(data, 11, 102)), "zero-transfer fallback and short writes");
            input.position(data.length - 2);
            expectIOException(() -> FileChannelInputStream.transfer(input, out, 3),
                    "truncated transfer fails");
            input.position(0);
            input.zeroRead = true;
            expectIOException(() -> FileChannelInputStream.transfer(input, out, 1),
                    "zero-progress fallback read fails");
            input.zeroRead = false;
            out.maxWrite = 0;
            expectIOException(() -> FileChannelInputStream.transfer(input, out, 1),
                    "zero-progress fallback write fails");
        }
    }

    private static void sourceReads() throws Exception {
        final boolean[] closed = {false};
        InputSource source = new InputSource("probe") {
            public InputStream openStream() {
                return new ByteArrayInputStream(new byte[]{1, 2, 3}) {
                    private boolean zero = true;
                    public synchronized int read(byte[] b, int off, int len) {
                        if (zero) { zero = false; return 0; }
                        return super.read(b, off, Math.min(len, 1));
                    }
                    public void close() { closed[0] = true; }
                };
            }
        };
        check(Arrays.equals(source.getBytes(5), new byte[]{1, 2, 3, 0, 0}),
                "generic short/zero reads and header probe padding");
        check(closed[0], "getBytes closes input");
    }

    private static void archives(File zip, File output) throws Exception {
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            for (int i = 0; i < 500; i++) {
                byte[] bytes = {(byte) i, 2, 3};
                ZipEntry entry = new ZipEntry("entry" + i);
                if (i % 2 == 0) {
                    entry.setMethod(ZipEntry.STORED);
                    entry.setSize(bytes.length);
                    CRC32 crc = new CRC32();
                    crc.update(bytes);
                    entry.setCrc(crc.getValue());
                }
                out.putNextEntry(entry);
                out.write(bytes);
                out.closeEntry();
            }
        }
        try (ArchiveFile archive = new ArchiveFile(zip)) {
            check(archive.size() == 500, "many local headers and deflated data descriptors");
            for (int i = 0; i < 500; i++) {
                InputSource source = archive.getEntrySource("entry" + i);
                check(Arrays.equals(source.getBytes(8), new byte[]{(byte) i, 2, 3, 0, 0, 0, 0, 0}),
                        "entry probe cannot cross entry boundary " + i);
            }
            archive.getEntrySource("entry0").write(output);
            check(Arrays.equals(Files.readAllBytes(output.toPath()), new byte[]{0, 2, 3}),
                    "stored source extraction");
            archive.extract(output, archive.iterator().next());
            check(Arrays.equals(Files.readAllBytes(output.toPath()), new byte[]{0, 2, 3}),
                    "archive stored extraction");
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    private interface Action { void run() throws Exception; }
    private static void expectIOException(Action action, String message) throws Exception {
        try { action.run(); } catch (IOException expected) { checks++; return; }
        throw new AssertionError(message);
    }

    private static class TestChannel extends FileChannel {
        final FileChannel delegate;
        int readCalls, bytesRead, maxRead = Integer.MAX_VALUE, maxWrite = Integer.MAX_VALUE;
        boolean zeroRead, zeroTransfer;
        TestChannel(FileChannel delegate) { this.delegate = delegate; }
        public int read(ByteBuffer dst) throws IOException {
            readCalls++;
            if (zeroRead) return 0;
            int limit = dst.limit();
            dst.limit(dst.position() + Math.min(dst.remaining(), maxRead));
            try {
                int n = delegate.read(dst);
                if (n > 0) bytesRead += n;
                return n;
            } finally { dst.limit(limit); }
        }
        public int write(ByteBuffer src) throws IOException {
            int limit = src.limit();
            src.limit(src.position() + Math.min(src.remaining(), maxWrite));
            try { return delegate.write(src); } finally { src.limit(limit); }
        }
        public long transferFrom(ReadableByteChannel src, long pos, long count) throws IOException {
            return zeroTransfer ? 0 : delegate.transferFrom(src, pos, count);
        }
        public long position() throws IOException { return delegate.position(); }
        public FileChannel position(long pos) throws IOException { delegate.position(pos); return this; }
        public long size() throws IOException { return delegate.size(); }
        public FileChannel truncate(long size) throws IOException { delegate.truncate(size); return this; }
        public void force(boolean meta) throws IOException { delegate.force(meta); }
        public long transferTo(long p, long c, WritableByteChannel t) throws IOException { return delegate.transferTo(p, c, t); }
        public int read(ByteBuffer b, long p) throws IOException { return delegate.read(b, p); }
        public int write(ByteBuffer b, long p) throws IOException { return delegate.write(b, p); }
        public long read(ByteBuffer[] b, int o, int n) throws IOException { return delegate.read(b, o, n); }
        public long write(ByteBuffer[] b, int o, int n) throws IOException { return delegate.write(b, o, n); }
        public MappedByteBuffer map(MapMode m, long p, long s) throws IOException { return delegate.map(m, p, s); }
        public FileLock lock(long p, long s, boolean shared) throws IOException { return delegate.lock(p, s, shared); }
        public FileLock tryLock(long p, long s, boolean shared) throws IOException { return delegate.tryLock(p, s, shared); }
        protected void implCloseChannel() throws IOException { delegate.close(); }
    }
}
