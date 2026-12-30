import com.reandroid.apk.ApkModule;
import com.reandroid.archive.writer.ApkFileWriter;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Many small archived files. No manifest, resource table, extraction or signing. */
public final class EntryMergeBench {
    private static final int COUNT = 8000;
    private static boolean adjacent;

    private static String name(int i) {
        if (adjacent) return "assets/part" + (i % 2) + "/item_" + (10000 + i) + ".bin";
        return (i % 3 == 0 ? "res/drawable/" : "assets/data/") + "item_" + i + ".bin";
    }

    private static void fixture(File file, int parity, long[] expected) throws IOException {
        Random random = new Random(710 + parity);
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(file)))) {
            for (int i = parity; i < COUNT; i += 2) {
                byte[] data = new byte[128 + i % 512];
                random.nextBytes(data);
                CRC32 crc = new CRC32();
                crc.update(data);
                expected[i] = crc.getValue();
                ZipEntry entry = new ZipEntry(name(i));
                entry.setTime(1600000000000L);
                entry.setSize(data.length);
                entry.setCrc(expected[i]);
                if (i % 4 < 2) entry.setMethod(ZipEntry.STORED);
                zip.putNextEntry(entry);
                zip.write(data);
                zip.closeEntry();
            }
        }
    }

    private static void verify(File output, long[] expected) throws IOException {
        byte[] buffer = new byte[1024];
        try (ZipFile zip = new ZipFile(output)) {
            if (zip.size() != COUNT) throw new AssertionError("entry count");
            for (int i = 0; i < COUNT; i++) {
                ZipEntry entry = zip.getEntry(name(i));
                if (entry == null || entry.getMethod() != (i % 4 < 2 ? ZipEntry.STORED : ZipEntry.DEFLATED)
                        || entry.getCrc() != expected[i] || entry.getSize() != 128 + i % 512)
                    throw new AssertionError("metadata: " + name(i));
                CRC32 crc = new CRC32();
                int size = 0;
                try (InputStream in = zip.getInputStream(entry)) {
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        crc.update(buffer, 0, n);
                        size += n;
                    }
                }
                if (size != entry.getSize() || crc.getValue() != expected[i])
                    throw new AssertionError("payload: " + name(i));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        int warmups = Integer.parseInt(args[1]), trials = Integer.parseInt(args[2]);
        adjacent = args.length > 3 && "adjacent".equals(args[3]);
        File base = new File(dir, "base.zip"), split = new File(dir, "split.zip");
        File output = new File(dir, "entries.zip");
        long[] expected = new long[COUNT];
        fixture(base, 0, expected);
        fixture(split, 1, expected);
        double[] totals = new double[trials], prepare = new double[trials], write = new double[trials];
        for (int round = -warmups; round < trials; round++) {
            long start = System.nanoTime(), prepared, written;
            try (ApkModule result = new ApkModule(); ApkModule a = ApkModule.loadApkFile(base);
                 ApkModule b = ApkModule.loadApkFile(split)) {
                result.merge(a);
                result.merge(b);
                result.getZipEntryMap().autoSortApkFiles();
                ApkFileWriter writer = result.createApkFileWriter(output);
                prepared = System.nanoTime();
                writer.write();
                written = System.nanoTime();
            }
            double total = (System.nanoTime() - start) / 1e6;
            double prep = (prepared - start) / 1e6;
            double writing = (written - prepared) / 1e6;
            if (round >= 0) {
                totals[round] = total;
                prepare[round] = prep;
                write[round] = writing;
            }
            verify(output, expected);
            System.out.println("round=" + round + " total_ms=" + total + " prepare_ms=" + prep + " write_ms=" + writing);
        }
        Arrays.sort(totals);
        Arrays.sort(prepare);
        Arrays.sort(write);
        int lo = (trials - 1) / 2, hi = trials / 2;
        System.out.println("median_ms=" + (totals[lo] + totals[hi]) / 2
                + " write_median_ms=" + (write[lo] + write[hi]) / 2
                + " prepare_median_ms=" + (prepare[lo] + prepare[hi]) / 2 + " output_bytes=" + output.length());
        System.out.println("PASS all entry names, methods, sizes and payload CRCs after every round");
    }
}
