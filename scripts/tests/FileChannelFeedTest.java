import com.android.apksig.internal.util.FileChannelDataSource;
import com.android.apksig.util.DataSink;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.util.Arrays;

/** Functional I/O tests only. No signing, verification, or cryptographic operations. */
public final class FileChannelFeedTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class RecordingSink implements DataSink {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        @Override public void consume(byte[] data, int offset, int length) {
            bytes.write(data, offset, length);
        }
        @Override public void consume(ByteBuffer buffer) {
            while (buffer.hasRemaining()) bytes.write(buffer.get());
        }
    }

    private static final class FakeChannel extends FileChannel {
        final byte[] data;
        final boolean stalled;
        final int[] reads;
        long position;
        int calls;
        FakeChannel(byte[] data, boolean stalled, int... reads) {
            this.data = data;
            this.stalled = stalled;
            this.reads = reads;
        }
        @Override public int read(ByteBuffer buffer) throws IOException {
            // Bound the baseline regression too: an unfixed source must never hang this test.
            if (++calls > 16) throw new IOException("Test watchdog: more than 16 reads");
            if (stalled) return 0;
            int requested = calls <= reads.length ? reads[calls - 1] : 2;
            if (requested <= 0) return requested;
            if (position >= data.length) return -1;
            int count = Math.min(requested, Math.min(buffer.remaining(), data.length - (int) position));
            buffer.put(data, (int) position, count);
            position += count;
            return count;
        }
        @Override public long size() { return 8; }
        @Override public long position() { return position; }
        @Override public FileChannel position(long value) { position = value; return this; }
        @Override protected void implCloseChannel() { }
        @Override public long read(ByteBuffer[] dsts, int offset, int length) { throw unsupported(); }
        @Override public int read(ByteBuffer dst, long offset) { throw unsupported(); }
        @Override public int write(ByteBuffer src) { throw unsupported(); }
        @Override public long write(ByteBuffer[] srcs, int offset, int length) { throw unsupported(); }
        @Override public int write(ByteBuffer src, long offset) { throw unsupported(); }
        @Override public FileChannel truncate(long size) { throw unsupported(); }
        @Override public void force(boolean metadata) { throw unsupported(); }
        @Override public long transferTo(long p, long n, WritableByteChannel dst) { throw unsupported(); }
        @Override public long transferFrom(ReadableByteChannel src, long p, long n) { throw unsupported(); }
        @Override public MappedByteBuffer map(MapMode mode, long p, long n) { throw unsupported(); }
        @Override public FileLock lock(long p, long n, boolean shared) { throw unsupported(); }
        @Override public FileLock tryLock(long p, long n, boolean shared) { throw unsupported(); }
        private UnsupportedOperationException unsupported() { return new UnsupportedOperationException(); }
    }

    public static void main(String[] args) throws Exception {
        byte[] data = { 0, 1, 2, 3, 4, 5, 6, 7 };
        FakeChannel stalled = new FakeChannel(data, true);
        RecordingSink sink = new RecordingSink();
        try {
            new FileChannelDataSource(stalled).feed(0, 8, sink);
            throw new AssertionError("stalled feed succeeded");
        } catch (IOException expected) {
            check(stalled.calls <= 16, "source reached test watchdog after " + stalled.calls + " reads");
            check(sink.bytes.size() == 0, "stalled feed delivered bytes");
        }
        System.out.println("PASS zero progress bounded; reads=" + stalled.calls);

        FakeChannel partial = new FakeChannel(data, false, 0, 0, 2, 0, 0, 2, 0, 0, 2, 0, 0, 2);
        sink = new RecordingSink();
        new FileChannelDataSource(partial).feed(0, 8, sink);
        check(Arrays.equals(data, sink.bytes.toByteArray()), "partial read bytes differ");
        System.out.println("PASS temporary zero reads and partial progress reset the bound");

        FakeChannel eof = new FakeChannel(new byte[] { 1, 2 }, false);
        sink = new RecordingSink();
        try {
            new FileChannelDataSource(eof).feed(0, 8, sink);
            throw new AssertionError("premature EOF succeeded");
        } catch (RuntimeException expected) {
            check("Unexpected EOF encountered".equals(expected.getMessage()), "EOF behavior changed");
            check(eof.calls == 2 && sink.bytes.size() == 0, "unexpected EOF delivery");
        }
        System.out.println("PASS premature EOF retains existing exception behavior");

        FakeChannel unused = new FakeChannel(data, true);
        FileChannelDataSource source = new FileChannelDataSource(unused);
        sink = new RecordingSink();
        source.feed(0, 0, sink);
        source.feed(8, 0, sink);
        long[][] invalid = { { -1, 0 }, { 0, -1 }, { 9, 0 } };
        for (long[] range : invalid) {
            try {
                source.feed(range[0], range[1], sink);
                throw new AssertionError("invalid range accepted");
            } catch (IndexOutOfBoundsException expected) { }
        }
        check(unused.calls == 0 && sink.bytes.size() == 0, "empty/invalid feed performed I/O");
        System.out.println("PASS negative and empty feed semantics unchanged");
    }
}
