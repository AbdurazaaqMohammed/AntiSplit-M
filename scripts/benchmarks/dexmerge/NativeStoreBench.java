import com.reandroid.apk.ApkModule;
import com.reandroid.archive.ArchiveEntry;
import com.reandroid.archive.ArchiveFile;
import com.reandroid.archive.writer.ApkFileWriter;
import com.reandroid.archive.writer.HeaderInterceptor;
import com.reandroid.archive.block.LocalFileHeader;
import com.reandroid.archive.block.CentralEntryHeader;
import com.reandroid.archive.block.DataDescriptor;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Synthetic compressed-library conversion; payloads are not executable libraries. */
public final class NativeStoreBench {
    private static final int SIZE = 12 * 1024 * 1024;
    private static final String[] NAMES = {"lib/arm64-v8a/first.so", "lib/arm64-v8a/second.so"};

    private static void fixture(File input) throws IOException {
        byte[] data = new byte[SIZE];
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(input))) {
            for (int i = 0; i < NAMES.length; i++) {
                new Random(940 + i).nextBytes(data);
                if (i == 1) {
                    for (int j = 512; j < data.length; j++) data[j] = data[j % 512];
                }
                ZipEntry entry = new ZipEntry(NAMES[i]);
                entry.setTime(1600000000000L);
                out.putNextEntry(entry);
                out.write(data);
                out.closeEntry();
            }
        }
    }

    private static void verify(File input, File output) throws IOException {
        byte[] buffer = new byte[65536];
        byte[] original = new byte[buffer.length];
        try (ZipFile before = new ZipFile(input); ZipFile after = new ZipFile(output)) {
            if (after.size() != NAMES.length) throw new AssertionError("count");
            for (String name : NAMES) {
                ZipEntry expected = before.getEntry(name), actual = after.getEntry(name);
                if (actual == null || actual.getMethod() != ZipEntry.STORED)
                    throw new AssertionError("method " + name);
                CRC32 crc = new CRC32();
                long size = 0;
                try (InputStream in = after.getInputStream(actual);
                     DataInputStream source = new DataInputStream(before.getInputStream(expected))) {
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        source.readFully(original, 0, count);
                        for (int j = 0; j < count; j++)
                            if (buffer[j] != original[j]) throw new AssertionError("bytes " + name);
                        crc.update(buffer, 0, count);
                        size += count;
                    }
                    if (source.read() != -1) throw new AssertionError("source length");
                }
                if (size != expected.getSize() || actual.getSize() != size
                        || actual.getCrc() != expected.getCrc() || crc.getValue() != expected.getCrc())
                    throw new AssertionError("payload " + name);
            }
        }
        try (ArchiveFile archive = new ArchiveFile(output)) {
            Iterator<ArchiveEntry> entries = archive.getFiles();
            while (entries.hasNext()) {
                ArchiveEntry entry = entries.next();
                if (entry.getFileOffset() % 16384 != 0) throw new AssertionError("alignment");
            }
        }
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        int warmups = Integer.parseInt(args[1]), trials = Integer.parseInt(args[2]);
        if (warmups < 0 || trials < 1) throw new IllegalArgumentException("round counts");
        File input = new File(dir, "libraries.zip"), output = new File(dir, "stored.zip");
        fixture(input);
        double[] times = new double[trials];
        final long[] temporaryBytes = {0};
        for (int round = -warmups; round < trials; round++) {
            long start = System.nanoTime();
            try (ApkModule module = ApkModule.loadApkFile(input)) {
                module.setLoadDefaultFramework(false);
                ApkFileWriter writer = module.createApkFileWriter(output);
                writer.setHeaderInterceptor(new HeaderInterceptor() {
                    @Override public void onWriteLfh(LocalFileHeader header) {
                        long size = 0;
                        for (File file : dir.listFiles())
                            if (file.getName().startsWith("apk-writer-")) size += file.length();
                        temporaryBytes[0] = Math.max(temporaryBytes[0], size);
                    }
                    @Override public void onWriteDD(DataDescriptor descriptor) {}
                    @Override public void onWriteCeh(CentralEntryHeader header) {}
                });
                writer.write();
            }
            double elapsed = (System.nanoTime() - start) / 1000000.0;
            if (round >= 0) times[round] = elapsed;
            verify(input, output);
            System.out.println("round=" + round + " load_store_write_close_ms=" + elapsed);
        }
        System.out.println("samples_ms=" + Arrays.toString(times));
        Arrays.sort(times);
        double median = (times[(times.length - 1) / 2] + times[times.length / 2]) / 2;
        System.out.println("median_ms=" + median + " output_bytes=" + output.length());
        System.out.println("temporary_payload_bytes=" + temporaryBytes[0]);
        System.out.println("PASS all stored payload sizes, CRCs and 16 KiB alignment after every round");
    }
}
