import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.header.TypeHeader;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.list.EntryItemList;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ValueType;
import java.util.Arrays;
import java.util.Iterator;

/** Accepts directory warmups trials, or reference|candidate count warmups trials. */
public final class SparseMergeBench {
    private static byte[] fixture(int count, int parity) {
        TypeBlock type = new TypeBlock(); type.setTypeId((byte) 1);
        EntryItemList entries = type.getEntryArray();
        entries.setOffsetType(TypeHeader.OFFSET_SPARSE);
        for (int i = 0; i < count; i++) {
            int id = i * 2 + parity;
            entries.getOrCreate(id).setValueAsRaw(ValueType.DEC, id + 17);
        }
        type.refresh(); return type.getBytes();
    }
    private static TypeBlock load(byte[] bytes) throws Exception {
        TypeBlock type = new TypeBlock();
        try (BlockReader reader = new BlockReader(bytes)) { type.readBytes(reader); }
        return type;
    }
    private static void reference(EntryItemList dest, EntryItemList source) {
        dest.ensureCapacity(source.size());
        Iterator<Entry> iterator = source.iterator(true);
        while (iterator.hasNext()) {
            Entry entry = iterator.next(); dest.getOrCreate(entry.getId()).merge(entry);
        }
        dest.buildOffsetList();
    }
    public static void main(String[] args) throws Exception {
        boolean explicit = args.length == 0 || args[0].equals("candidate") || args[0].equals("reference");
        if ((!explicit && args.length != 3) || args.length > 4)
            throw new IllegalArgumentException("Expected directory warmups trials, or reference|candidate count warmups trials");
        // The standard runner supplies a directory. This in-memory benchmark
        // needs no output file and calls the production merge on either APK.
        String mode = explicit && args.length > 0 ? args[0] : "candidate";
        int count = explicit && args.length > 1 ? Integer.parseInt(args[1]) : 8000;
        int warmups = explicit ? (args.length > 2 ? Integer.parseInt(args[2]) : 3)
                : Integer.parseInt(args[1]);
        int trials = explicit ? (args.length > 3 ? Integer.parseInt(args[3]) : 7)
                : Integer.parseInt(args[2]);
        if ((!mode.equals("candidate") && !mode.equals("reference")) || count < 1
                || count > 32768 || warmups < 0 || trials < 1) throw new IllegalArgumentException();
        byte[] left = fixture(count, 0), right = fixture(count, 1);
        double[] times = new double[trials];
        for (int round = -warmups; round < trials; round++) {
            TypeBlock dest = load(left), source = load(right);
            Entry[] retained = new Entry[count];
            for (int i = 0; i < count; i++) retained[i] = dest.getEntryArray().get(i);
            long start = System.nanoTime();
            if (mode.equals("reference")) reference(dest.getEntryArray(), source.getEntryArray());
            else dest.getEntryArray().merge(source.getEntryArray());
            double ms = (System.nanoTime() - start) / 1000000.0;
            if (round >= 0) times[round] = ms;
            EntryItemList result = dest.getEntryArray();
            if (result.countNonNull() != count * 2) throw new AssertionError("entry count");
            for (int i = 0; i < count; i++) {
                if (result.getEntry(i * 2) != retained[i]) throw new AssertionError("identity");
                Entry incoming = source.getEntryArray().get(i);
                if (incoming.getParent() != source.getEntryArray() || incoming.getId() != i * 2 + 1)
                    throw new AssertionError("source changed");
            }
            dest.refresh(); TypeBlock decoded = load(dest.getBytes());
            for (int id = 0; id < count * 2; id++) {
                Entry entry = decoded.getEntryArray().getEntry(id);
                if (entry == null || entry.isNull() || entry.getResValue().getData() != id + 17)
                    throw new AssertionError("value " + id);
            }
            if (!Arrays.equals(right, source.getBytes())) throw new AssertionError("source bytes");
            System.out.println("mode=" + mode + " round=" + round + " merge_ms=" + ms);
        }
        System.out.println("samples_ms=" + Arrays.toString(times)); Arrays.sort(times);
        System.out.println("median_ms=" + (times[(trials - 1) / 2] + times[trials / 2]) / 2);
        System.out.println("PASS all rounds: identity, ownership, source bytes, serialized IDs and values");
    }
}
