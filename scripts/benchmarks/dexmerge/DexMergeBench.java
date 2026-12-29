import com.reandroid.apk.ApkModule;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Synthetic DEX-entry merge/write benchmark, not executable APKs or end-to-end merging. */
public final class DexMergeBench {
    private static final int SIZE = 8 * 1024 * 1024;

    private static void fixture(File file, int method, int seed) throws IOException {
        byte[] bytes = new byte[SIZE];
        new Random(seed).nextBytes(bytes);
        Arrays.fill(bytes, SIZE * 3 / 4, SIZE, (byte) 0);
        CRC32 crc = new CRC32();
        crc.update(bytes);
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            ZipEntry entry = new ZipEntry("classes.dex");
            entry.setMethod(method);
            entry.setSize(bytes.length);
            entry.setCrc(crc.getValue());
            zip.putNextEntry(entry);
            zip.write(bytes);
            zip.closeEntry();
        }
    }

    private static String verify(File[] inputs, File output) throws IOException {
        StringBuilder methods = new StringBuilder();
        byte[] buffer = new byte[65536];
        try (ZipFile zip = new ZipFile(output)) {
            if (zip.size() != inputs.length) throw new AssertionError("entry count");
            for (int i = 0; i < inputs.length; i++) {
                String name = i == 0 ? "classes.dex" : "classes" + (i + 1) + ".dex";
                ZipEntry actual = zip.getEntry(name);
                try (ZipFile input = new ZipFile(inputs[i])) {
                    ZipEntry expected = input.getEntry("classes.dex");
                    CRC32 crc = new CRC32();
                    long length = 0;
                    try (InputStream in = zip.getInputStream(actual)) {
                        int count;
                        while ((count = in.read(buffer)) != -1) {
                            crc.update(buffer, 0, count);
                            length += count;
                        }
                    }
                    if (length != expected.getSize() || actual.getSize() != expected.getSize()
                            || crc.getValue() != expected.getCrc() || actual.getCrc() != expected.getCrc())
                        throw new AssertionError(name + " changed");
                    if (i != 0) methods.append(',');
                    methods.append(actual.getMethod());
                }
            }
        }
        return methods.toString();
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        int warmups = Integer.parseInt(args[1]), trials = Integer.parseInt(args[2]);
        if (warmups < 0 || trials < 1) throw new IllegalArgumentException("round counts");
        File[] inputs = {new File(dir, "base.zip"), new File(dir, "feature.zip"),
                new File(dir, "compressed.zip")};
        for (int i = 0; i < inputs.length; i++)
            fixture(inputs[i], i == 2 ? ZipEntry.DEFLATED : ZipEntry.STORED, 150 + i);
        File output = new File(dir, "merged.zip");
        double[] times = new double[trials];
        String methods = "";
        for (int round = -warmups; round < trials; round++) {
            long start = System.nanoTime();
            try (ApkModule result = new ApkModule();
                 ApkModule base = ApkModule.loadApkFile(inputs[0]);
                 ApkModule feature = ApkModule.loadApkFile(inputs[1]);
                 ApkModule compressed = ApkModule.loadApkFile(inputs[2])) {
                result.setLoadDefaultFramework(false);
                result.merge(base);
                result.merge(feature);
                result.merge(compressed);
                result.writeApk(output);
            }
            double elapsed = (System.nanoTime() - start) / 1000000.0;
            if (round >= 0) times[round] = elapsed;
            methods = verify(inputs, output);
            System.out.println("round=" + round + " load_merge_write_close_ms=" + elapsed);
        }
        System.out.println("samples_ms=" + Arrays.toString(times));
        Arrays.sort(times);
        double median = (times[(times.length - 1) / 2] + times[times.length / 2]) / 2;
        System.out.println("median_ms=" + median + " output_bytes=" + output.length()
                + " methods=" + methods);
        System.out.println("PASS all output payload sizes and CRCs after every round");
    }
}
