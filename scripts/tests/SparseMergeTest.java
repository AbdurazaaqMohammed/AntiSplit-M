import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.header.TypeHeader;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.list.EntryItemList;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ResValueMap;
import com.reandroid.arsc.value.ValueType;
import java.util.Arrays;
import java.util.Iterator;

/** Java 8 host regression. Run with the compiled app classes and API 28 stub. */
public final class SparseMergeTest {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    private static TableBlock load(byte[] bytes) throws Exception {
        TableBlock table = new TableBlock();
        try (BlockReader reader = new BlockReader(bytes)) { table.readBytes(reader); }
        return table;
    }
    private static TypeBlock type(TableBlock table) {
        PackageBlock pkg = table.getPackageArray().getPackageBlockById(127);
        pkg.getOrCreateSpecTypePair(1, "string");
        TypeBlock type = pkg.getOrCreateTypeBlock((byte) 1, "");
        if (type.getEntryArray().isEmpty())
            type.getEntryArray().setOffsetType(TypeHeader.OFFSET_SPARSE);
        return type;
    }
    private static void bag(Entry entry, int count, int seed) {
        entry.ensureComplex(true);
        entry.getResTableMapEntry().setValuesCount(count);
        for (int i = 0; i < count; i++) {
            ResValueMap value = entry.getResValueMapArray().get(i);
            value.setArrayIndex(i + 1);
            value.setValueType(ValueType.DEC);
            value.setData(seed + i);
        }
    }
    private static byte[] fixture(int[] ids, boolean source, boolean strings, int bagSize) {
        TableBlock table = new TableBlock();
        PackageBlock pkg = table.newPackage(127, "dev.antisplit.sparse");
        pkg.getOrCreateSpecTypePair(1, "string");
        TypeBlock type = pkg.getOrCreateTypeBlock((byte) 1, "");
        type.getEntryArray().setOffsetType(TypeHeader.OFFSET_SPARSE);
        // Force different indices for equal strings and entry names.
        table.getStringPool().getOrCreate(source ? "source padding" : "destination padding");
        pkg.getSpecStringPool().getOrCreate(source ? "source_padding" : "destination_padding");
        for (int id : ids) {
            Entry entry = type.getEntryArray().getOrCreate(id);
            if (bagSize > 0) bag(entry, bagSize, id + (source ? 91 : 17));
            else if (strings) entry.setValueAsString("value-" + (id % 5) + (source ? "-source café" : "-dest 中文"));
            else entry.setValueAsRaw(ValueType.DEC, id + (source ? 91 : 17));
            entry.setName("item_" + id);
        }
        table.refresh();
        return table.getBytes();
    }
    /** The pre-optimization algorithm, kept independent of merge(). */
    private static void reference(EntryItemList dest, EntryItemList source) {
        if (source != null && source != dest) {
            dest.ensureCapacity(dest.isSparse() ? source.size()
                    : source.getHighestEntryId() + 1 - dest.size());
            Iterator<Entry> iterator = source.iterator(true);
            while (iterator.hasNext()) {
                Entry entry = iterator.next();
                dest.getOrCreate(entry.getId()).merge(entry);
            }
            dest.buildOffsetList();
        }
    }
    private static void mutate(EntryItemList list, int mode) {
        if (mode == 1 && list.size() > 0) list.get(0).setNull(true);
        if (mode == 2 && list.size() > 1) list.getOffsetReferenceList().get(1)
                .setIdx(list.getEntryId(0));
        if (mode == 3 && list.size() > 1) {
            int first = list.getEntryId(0), last = list.getEntryId(list.size() - 1);
            list.getOffsetReferenceList().get(0).setIdx(last);
            list.getOffsetReferenceList().get(list.size() - 1).setIdx(first);
        }
        if (mode == 4) list.setOffsetType(TypeHeader.OFFSET_32);
    }
    private static void compare(String name, byte[] left, byte[] right,
            int leftMode, int rightMode, boolean expectWide) throws Exception {
        TableBlock a = load(left), b = load(right), oldA = load(left), oldB = load(right);
        EntryItemList dest = type(a).getEntryArray(), source = type(b).getEntryArray();
        mutate(dest, leftMode); mutate(type(oldA).getEntryArray(), leftMode);
        mutate(source, rightMode); mutate(type(oldB).getEntryArray(), rightMode);
        Entry[] retained = new Entry[dest.size()], incoming = new Entry[source.size()];
        int[] ids = new int[retained.length], sourceIds = new int[incoming.length];
        for (int i = 0; i < retained.length; i++) { retained[i] = dest.get(i); ids[i] = retained[i].getId(); }
        for (int i = 0; i < incoming.length; i++) { incoming[i] = source.get(i); sourceIds[i] = incoming[i].getId(); }
        b.refresh();
        byte[] sourceBefore = b.getBytes();
        dest.merge(source);
        reference(type(oldA).getEntryArray(), type(oldB).getEntryArray());
        for (int i = 0; i < retained.length; i++) {
            Entry entry = retained[i];
            check(entry.getParent() == dest && dest.get(entry.getIndex()) == entry, name + " retained identity");
            check(entry.getId() == ids[i], name + " retained ID");
            check(entry.getResourceId() == (0x7f010000 | ids[i]), name + " resource ID");
        }
        for (int i = 0; i < source.size(); i++) {
            check(source.get(i) == incoming[i] && incoming[i].getParent() == source
                    && incoming[i].getIndex() == i && incoming[i].getId() == sourceIds[i], name + " source ownership");
        }
        for (int i = 0; i < dest.size(); i++) {
            check(dest.get(i).getParent() == dest && dest.get(i).getIndex() == i, name + " index/parent");
            for (Entry entry : incoming) check(dest.get(i) != entry, name + " source object attached");
        }
        b.refresh();
        check(Arrays.equals(sourceBefore, b.getBytes()), name + " source changed");
        if (expectWide) check(dest.getOffsetType() == TypeHeader.OFFSET_32, name + " did not widen");
        a.refresh(); oldA.refresh();
        check(Arrays.equals(a.getBytes(), oldA.getBytes()), name + " old/new bytes differ");
        byte[] expected = a.getBytes();
        b.clear();
        a.refresh();
        check(Arrays.equals(expected, a.getBytes()), name + " source release changed result");
        // Reorder pools and update references after source release, then reload.
        a.getStringPool().sort(); oldA.getStringPool().sort();
        a.refresh(); oldA.refresh();
        check(Arrays.equals(a.getBytes(), oldA.getBytes()), name + " pool references differ");
        TableBlock decoded = load(a.getBytes()), oldDecoded = load(oldA.getBytes());
        decoded.refresh(); oldDecoded.refresh();
        // Sparse null records can be normalized on read. Compare both readers,
        // rather than require non-canonical null records to survive byte-for-byte.
        check(Arrays.equals(oldDecoded.getBytes(), decoded.getBytes()), name + " serialized reload");
        System.out.println("PASS " + name);
    }
    public static void main(String[] args) throws Exception {
        int[][][] cases = {
            {{0, 2, 4, 6, 8}, {1, 3, 5, 7, 9}},
            {{4, 8}, {0, 1, 12, 65535}},
            {{0, 2, 32768, 65535}, {0, 1, 32768, 65535}},
            {{}, {0, 32768, 65535}}, {{0, 8}, {}}, {{}, {}},
            {{0, 2, 4}, {0, 2, 4}}
        };
        for (int i = 0; i < cases.length; i++) {
            compare("numeric-" + i, fixture(cases[i][0], false, false, 0),
                    fixture(cases[i][1], true, false, 0), 0, 0, false);
            compare("strings-" + i, fixture(cases[i][0], false, true, 0),
                    fixture(cases[i][1], true, true, 0), 0, 0, false);
        }
        byte[] left = fixture(new int[]{0, 4, 8}, false, true, 0);
        byte[] right = fixture(new int[]{0, 2, 8, 12}, true, true, 0);
        for (int mode = 1; mode <= 4; mode++) {
            compare("destination-mode-" + mode, left, right, mode, 0, false);
            compare("source-mode-" + mode, left, right, 0, mode, false);
        }
        compare("null-both", left, right, 1, 1, false);
        compare("bags-overlap", fixture(new int[]{0, 4}, false, false, 3),
                fixture(new int[]{1, 4, 9}, true, false, 5), 0, 0, false);
        compare("compact-overflow", fixture(new int[]{0}, false, false, 12000),
                fixture(new int[]{1, 2}, true, false, 12000), 0, 0, true);
        TableBlock self = load(left); EntryItemList list = type(self).getEntryArray();
        byte[] before = self.getBytes(); list.merge(list); list.merge(null); self.refresh();
        check(Arrays.equals(before, self.getBytes()), "self/null merge changed bytes");
        System.out.println("PASS SparseMergeTest: " + checks + " checks");
    }
}
