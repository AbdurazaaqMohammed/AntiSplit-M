import com.reandroid.archive.*;
import com.reandroid.archive.io.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

public final class ArchiveDirectoryTest {
    private static void reject(byte[] bytes) throws IOException {
        File file = File.createTempFile("broken", ".apk");
        try {
            Files.write(file.toPath(), bytes);
            ZipFileInput in = new ZipFileInput(file);
            try (ArchiveFile ignored = new ArchiveFile(in)) {
                throw new AssertionError("Accepted broken archive");
            } catch (IOException expected) {
                if (in.isOpen()) throw new AssertionError("Archive channel leaked");
            }
        } finally { file.delete(); }
    }
    public static void main(String[] args) throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(data)) {
            out.putNextEntry(new ZipEntry("classes.dex"));
            out.write(123);
            out.setComment("PK\005\006012345678901234567890123456789");
        }
        byte[] bytes = data.toByteArray();
        int end = bytes.length - 34 - 22;
        // APPNOTE 4.3.9: the four-byte descriptor signature is optional.
        java.nio.ByteBuffer header = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int central = header.getInt(end + 16);
        byte[] unsigned = new byte[bytes.length - 4];
        System.arraycopy(bytes, 0, unsigned, 0, central - 16);
        System.arraycopy(bytes, central - 12, unsigned, central - 16, bytes.length - central + 12);
        java.nio.ByteBuffer.wrap(unsigned).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt(end - 4 + 16, central - 4);
        try (ArchiveBytes zip = new ArchiveBytes(unsigned)) {
            ArchiveEntry entry = zip.getFiles().next();
            if (entry.getSize() != 1 || entry.getCompressedSize() != 3
                    || entry.getCrc() != (header.getInt(central + 16) & 0xffffffffL))
                throw new AssertionError("Descriptor without signature corrupted entry metadata");
        }
        System.out.println("PASS data descriptor without signature");
        try (ArchiveBytes zip = new ArchiveBytes(bytes)) {
            if (zip.size() != 1) throw new AssertionError("Comment mistaken for end record");
        }
        byte[] padded = new byte[bytes.length + 15];
        System.arraycopy(bytes, 0, padded, 3, bytes.length);
        try (ArchiveBytes zip = new ArchiveBytes(new ZipByteInput(padded, 3, bytes.length))) {
            if (zip.size() != 1) throw new AssertionError("Wrong slice");
        }
        reject(Arrays.copyOf(bytes, bytes.length - 1));
        byte[] broken = bytes.clone();
        broken[end + 10] = 2;
        reject(broken);
        broken[end + 10] = broken[end + 11] = (byte) 0xff;
        reject(broken);
        broken = bytes.clone();
        Arrays.fill(broken, end + 16, end + 20, (byte) 0x7f);
        reject(broken);
        broken = bytes.clone();
        broken[18] = 127; // Local compressed size extends into the central directory.
        reject(broken);
        System.out.println("PASS comment signature, nonzero slice, truncated comment, counts, offsets, data ranges, failure cleanup");
    }
}
