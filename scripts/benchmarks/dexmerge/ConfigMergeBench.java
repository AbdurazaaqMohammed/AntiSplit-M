import com.reandroid.arsc.chunk.*;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.value.Entry;
import java.io.*;
import java.util.*;

/** 240 configurations across overlapping split tables. Host or app_process. */
public final class ConfigMergeBench {
    private static final int SPLITS = 4, PER_SPLIT = 120, STEP = 40, ENTRIES = 8;
    private static String qualifier(int config) { return "sw" + (100 + config) + "dp"; }
    private static byte[] fixture(int split) {
        TableBlock table = new TableBlock();
        PackageBlock pkg = table.newPackage(127, "test.config.benchmark");
        pkg.getOrCreateSpecTypePair(1, "string");
        for (int c = split * STEP; c < split * STEP + PER_SPLIT; c++) {
            TypeBlock type = pkg.getOrCreateTypeBlock((byte) 1, qualifier(c));
            for (int i = split * ENTRIES; i < (split + 1) * ENTRIES; i++) {
                Entry entry = type.getOrCreateEntry(i);
                entry.setValueAsString("value_" + c + "_" + i);
                entry.setName("item_" + i);
            }
        }
        table.refresh();
        return table.getBytes();
    }
    private static TableBlock load(byte[] bytes) throws IOException {
        TableBlock result = new TableBlock();
        try (BlockReader reader = new BlockReader(bytes)) { result.readBytes(reader); }
        return result;
    }
    private static void verify(byte[] bytes) throws IOException {
        PackageBlock pkg = load(bytes).getPackageArray().getPackageBlockById(127);
        if (pkg.getSpecTypePair(1).getTypeBlockArray().size() != 240) throw new AssertionError("config count");
        for (int c = 0; c < 240; c++) {
            TypeBlock type = pkg.getSpecTypePair(1).getTypeBlock(qualifier(c));
            if (type == null || type.getTypeId() != 1) throw new AssertionError("config/ID " + c);
            int count = 0;
            for (int split = 0; split < SPLITS; split++) {
                if (c < split * STEP || c >= split * STEP + PER_SPLIT) continue;
                for (int i = split * ENTRIES; i < (split + 1) * ENTRIES; i++) {
                    Entry entry = type.getEntry(i);
                    if (entry == null || !("item_" + i).equals(entry.getName())
                            || !("value_" + c + "_" + i).equals(entry.getValueAsString()))
                        throw new AssertionError("entry " + c + ":" + i);
                    count++;
                }
            }
            if (type.getEntryArray().countNonNull() != count) throw new AssertionError("entry count " + c);
        }
    }
    private static double median(double[] values) {
        double[] sorted = values.clone(); Arrays.sort(sorted);
        return (sorted[(sorted.length - 1) / 2] + sorted[sorted.length / 2]) / 2;
    }
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        int warmups = Integer.parseInt(args[1]), trials = Integer.parseInt(args[2]);
        if (warmups < 0 || trials < 1) throw new IllegalArgumentException("round counts");
        byte[][] inputs = new byte[SPLITS][];
        for (int i = 0; i < SPLITS; i++) inputs[i] = fixture(i);
        double[] times = new double[trials], mergeTimes = new double[trials];
        int size = 0;
        for (int round = -warmups; round < trials; round++) {
            long start = System.nanoTime();
            TableBlock[] loaded = new TableBlock[SPLITS];
            for (int i = 0; i < SPLITS; i++) loaded[i] = load(inputs[i]);
            TableBlock merged = new TableBlock();
            long mergeStart = System.nanoTime();
            for (TableBlock source : loaded) merged.merge(source, false);
            double merge = (System.nanoTime() - mergeStart) / 1000000.0;
            merged.refresh(); byte[] bytes = merged.getBytes();
            double elapsed = (System.nanoTime() - start) / 1000000.0;
            if (round >= 0) { times[round] = elapsed; mergeTimes[round] = merge; }
            verify(bytes); size = bytes.length;
            try (OutputStream out = new FileOutputStream(new File(dir, "config-merged.arsc"))) { out.write(bytes); }
            System.out.println("round=" + round + " load_merge_refresh_serialize_ms=" + elapsed + " merge_ms=" + merge);
        }
        System.out.println("samples_ms=" + Arrays.toString(times));
        System.out.println("merge_samples_ms=" + Arrays.toString(mergeTimes));
        System.out.println("median_ms=" + median(times) + " merge_median_ms=" + median(mergeTimes) + " output_bytes=" + size);
        System.out.println("PASS all 240 configurations, resource IDs, names, values and counts after reload in every round");
    }
}
