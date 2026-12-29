import com.reandroid.archive.*;
import com.reandroid.archive.writer.ApkFileWriter;
import com.reandroid.arsc.chunk.*;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.value.Entry;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Actual generated ARSC serialization; excludes merge, signing and provider I/O. */
public final class ResourceWriteBench {
    private static final int ENTRIES = 6000;
    private static final String[] CONFIGS = {"", "fr"};

    private static TableBlock fixture() {
        TableBlock table = new TableBlock();
        PackageBlock pkg = table.newPackage(127, "dev.antisplit.benchmark");
        pkg.getOrCreateSpecTypePair(1, "string");
        for (String config : CONFIGS) {
            TypeBlock type = pkg.getOrCreateTypeBlock((byte) 1, config);
            for (int i = 0; i < ENTRIES; i++) {
                Entry entry = type.getOrCreateEntry(i);
                entry.setValueAsString("value-" + config + "-" + i + " café 中文");
                entry.setName("item_" + i);
            }
        }
        table.refresh();
        return table;
    }

    private static void verify(File output, int method, byte[] expected) throws Exception {
        byte[] payload;
        try (ZipFile zip = new ZipFile(output)) {
            ZipEntry entry = zip.getEntry("resources.arsc");
            if (entry == null || entry.getMethod() != method || zip.size() != 1)
                throw new AssertionError("output layout");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = zip.getInputStream(entry)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            }
            payload = bytes.toByteArray();
            CRC32 crc = new CRC32();
            crc.update(payload);
            if (!Arrays.equals(expected, payload) || entry.getSize() != payload.length
                    || entry.getCrc() != crc.getValue()) throw new AssertionError("payload or CRC");
        }
        TableBlock loaded = new TableBlock();
        try (BlockReader reader = new BlockReader(payload)) { loaded.readBytes(reader); }
        PackageBlock pkg = loaded.getPackageArray().getPackageBlockById(127);
        for (String config : CONFIGS) {
            TypeBlock type = pkg.getSpecTypePair(1).getTypeBlock(config);
            for (int i = 0; i < ENTRIES; i++) {
                Entry entry = type.getEntry((short) i);
                if (entry == null || !("item_" + i).equals(entry.getName())
                        || !("value-" + config + "-" + i + " café 中文").equals(entry.getValueAsString()))
                    throw new AssertionError("resource " + config + ":" + i);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        int warmups = Integer.parseInt(args[1]), trials = Integer.parseInt(args[2]);
        if (warmups < 0 || trials < 1) throw new IllegalArgumentException("round counts");
        TableBlock table = fixture();
        byte[] expected = table.getBytes();
        for (int method : new int[]{ZipEntry.STORED, ZipEntry.DEFLATED}) {
            File output = new File(dir, "resources-" + method + ".zip");
            double[] times = new double[trials];
            for (int round = -warmups; round < trials; round++) {
                BlockInputSource<TableBlock> source = new BlockInputSource<>("resources.arsc", table);
                source.setMethod(method);
                long start = System.nanoTime();
                new ApkFileWriter(output, new InputSource[]{source}).write();
                double elapsed = (System.nanoTime() - start) / 1000000.0;
                if (round >= 0) times[round] = elapsed;
                verify(output, method, expected);
                System.out.println("method=" + method + " round=" + round + " refresh_write_ms=" + elapsed);
            }
            System.out.println("method=" + method + " samples_ms=" + Arrays.toString(times));
            Arrays.sort(times);
            double median = (times[(times.length - 1) / 2] + times[times.length / 2]) / 2;
            System.out.println("method=" + method + " median_ms=" + median + " output_bytes=" + output.length());
        }
        System.out.println("PASS all resource payload bytes, CRCs, names, configurations and values after every round");
    }
}
