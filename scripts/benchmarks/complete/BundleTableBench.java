import com.reandroid.apk.ApkBundle;
import com.reandroid.apk.ApkModule;
import com.reandroid.arsc.chunk.TableBlock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.Arrays;

/** Compare the two bundle paths in one process using FixtureGenerator's matching APKs. */
public final class BundleTableBench {
    private static byte[] measure(File dir, boolean transfer, double[] times, int round) throws Exception {
        try (ApkBundle bundle = new ApkBundle()) {
            bundle.addModule(ApkModule.loadApkFile(new File(dir, "base.apk"), "base"));
            bundle.addModule(ApkModule.loadApkFile(new File(dir, "config.fr.apk"), "config.fr"));
            // As in the app, load manifests before the merge, not the tables.
            for (ApkModule module : bundle.getModules()) module.getAndroidManifest();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            long start = System.nanoTime();
            try (ApkModule merged = transfer ? bundle.mergeForWrite(true) : bundle.mergeModules(true)) {
                merged.getInputSource(TableBlock.FILE_NAME).write(output);
                double elapsed = (System.nanoTime() - start) / 1e6;
                if (round >= 0) times[round] = elapsed;
            }
            return output.toByteArray();
        }
    }

    private static double median(double[] times) {
        Arrays.sort(times);
        return (times[(times.length - 1) / 2] + times[times.length / 2]) / 2;
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        int warmups = Integer.parseInt(args[1]), trials = Integer.parseInt(args[2]);
        if (warmups < 0 || trials < 1) throw new IllegalArgumentException("round counts");
        double[] copy = new double[trials], transfer = new double[trials];
        byte[] reference = null;
        int wins = 0;
        for (int i = -warmups; i < trials; i++) {
            boolean first = (i & 1) == 0;
            byte[] a = measure(dir, first, first ? transfer : copy, i);
            byte[] b = measure(dir, !first, first ? copy : transfer, i);
            if (reference == null) reference = a;
            if (a.length == 0 || !Arrays.equals(reference, a) || !Arrays.equals(reference, b))
                throw new AssertionError("Serialized resource table differs at pair " + i);
            if (i >= 0 && transfer[i] < copy[i]) wins++;
        }
        System.out.println("copy_ms=" + Arrays.toString(copy));
        System.out.println("transfer_ms=" + Arrays.toString(transfer));
        System.out.println("copy_median_ms=" + median(copy) + " transfer_median_ms=" + median(transfer)
                + " faster_pairs=" + wins + "/" + trials);
        System.out.println("PASS identical serialized tables, bytes=" + reference.length);
    }
}
