import com.reandroid.arsc.chunk.*;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.value.Entry;
import java.io.*;
import java.util.*;

/** Generated table load/merge/refresh/serialization, without APK signing or extraction. */
public final class ResourceMergeBench {
    private static final String[] CONFIGS = {"", "fr", "es", "de", "it"};
    private static final int UNIQUE = 1000;

    private static byte[] fixture(int part) {
        TableBlock table = new TableBlock();
        table.getStringPool().setUtf8(part % 2 == 0);
        PackageBlock pkg = table.newPackage(127, "dev.antisplit.benchmark");
        pkg.getSpecStringPool().setUtf8(part % 2 != 0);
        pkg.getOrCreateSpecTypePair(1, "string");
        TypeBlock type = pkg.getOrCreateTypeBlock((byte) 1, CONFIGS[part]);
        int count = part == 0 ? 3000 : 2000;
        for (int i = 0; i < count; i++) {
            Entry entry = type.getOrCreateEntry(i);
            entry.setValueAsString("shared-value-" + i % UNIQUE + " café 中文");
            entry.setName("item_" + i);
        }
        table.refresh();
        return table.getBytes();
    }

    private static TableBlock load(byte[] bytes) throws IOException {
        TableBlock table = new TableBlock();
        try (BlockReader reader = new BlockReader(bytes)) { table.readBytes(reader); }
        return table;
    }

    private static int verify(byte[] bytes) throws IOException {
        TableBlock table = load(bytes);
        PackageBlock pkg = table.getPackageArray().getPackageBlockById(127);
        for (int part = 0; part < CONFIGS.length; part++) {
            TypeBlock type = pkg.getSpecTypePair(1).getTypeBlock(CONFIGS[part]);
            int count = part == 0 ? 3000 : 2000;
            if (type == null || type.getEntryArray().countNonNull() != count)
                throw new AssertionError("configuration " + part);
            for (int i = 0; i < count; i++) {
                Entry entry = type.getEntry((short) i);
                if (entry == null || !("item_" + i).equals(entry.getName())
                        || !("shared-value-" + i % UNIQUE + " café 中文").equals(entry.getValueAsString()))
                    throw new AssertionError("resource " + part + ":" + i);
            }
        }
        return table.getStringPool().size();
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        int warmups = Integer.parseInt(args[1]), trials = Integer.parseInt(args[2]);
        if (warmups < 0 || trials < 1) throw new IllegalArgumentException("round counts");
        byte[][] inputs = new byte[CONFIGS.length][];
        for (int i = 0; i < inputs.length; i++) inputs[i] = fixture(i);
        double[] times = new double[trials];
        int strings = 0, size = 0;
        for (int round = -warmups; round < trials; round++) {
            long start = System.nanoTime();
            TableBlock merged = new TableBlock();
            for (byte[] input : inputs) merged.merge(load(input), false);
            merged.refresh();
            byte[] bytes = merged.getBytes();
            double elapsed = (System.nanoTime() - start) / 1000000.0;
            if (round >= 0) times[round] = elapsed;
            strings = verify(bytes);
            size = bytes.length;
            try (OutputStream out = new FileOutputStream(new File(dir, "merged.arsc"))) { out.write(bytes); }
            System.out.println("round=" + round + " load_merge_refresh_serialize_ms=" + elapsed);
        }
        System.out.println("samples_ms=" + Arrays.toString(times));
        Arrays.sort(times);
        double median = (times[(times.length - 1) / 2] + times[times.length / 2]) / 2;
        System.out.println("median_ms=" + median + " output_bytes=" + size + " table_strings=" + strings);
        System.out.println("PASS all merged resource names, configurations and values after every round");
    }
}
