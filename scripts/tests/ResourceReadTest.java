import com.reandroid.arsc.io.BlockReader;
import com.reandroid.common.FileChannelInputStream;
import java.io.*;

/** Run with -Xmx24m: growing a byte array and cloning it cannot fit. */
public final class ResourceReadTest {
    public static void main(String[] args) throws Exception {
        File file = File.createTempFile("resources", ".arsc");
        int length = 14 * 1024 * 1024;
        try {
            try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
                out.seek(length - 1);
                out.write(27);
            }
            try (FileChannelInputStream in = new FileChannelInputStream(file);
                 BlockReader reader = new BlockReader(in)) {
                if (reader.length() != length || reader.getBuffer()[length - 1] != 27)
                    throw new AssertionError("incomplete resource table");
            }
            System.out.println("PASS 14 MiB stored table, heap limit=" + Runtime.getRuntime().maxMemory());
            InputStream shortReads = new ByteArrayInputStream(new byte[]{1,2,3}) {
                @Override public int read(byte[] b, int off, int len) {
                    return super.read(b, off, Math.min(1, len));
                }
            };
            if (new BlockReader(shortReads, 3).getBuffer()[2] != 3) throw new AssertionError();
            try {
                new BlockReader(shortReads, 1);
                throw new AssertionError("missing EOF");
            } catch (EOFException expected) { }
            try (FileChannelInputStream in = new FileChannelInputStream(file, Integer.MAX_VALUE, 8192)) {
                new BlockReader(in);
                throw new AssertionError("missing bounds check");
            } catch (EOFException expected) { }
            System.out.println("PASS partial reads, premature EOF and oversized slice");
        } finally { file.delete(); }
    }
}
