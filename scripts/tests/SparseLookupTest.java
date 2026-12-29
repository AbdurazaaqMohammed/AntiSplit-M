import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.header.TypeHeader;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.item.IntegerItem;
import com.reandroid.arsc.item.OffsetItem;
import com.reandroid.arsc.list.EntryItemList;
import com.reandroid.arsc.list.EntryItemOffsetList;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ValueType;
import java.util.Arrays;
import java.util.Random;

/** Standalone checks. Put compiled override classes before the app classes. */
public final class SparseLookupTest {
    private static int checks;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static EntryItemOffsetList sparse(int[] ids) {
        EntryItemOffsetList list = new EntryItemOffsetList(new IntegerItem());
        list.setCreator(OffsetItem.CREATOR_SPARSE);
        list.setSize(ids.length);
        for (int i = 0; i < ids.length; i++) list.get(i).setIdx(ids[i]);
        return list;
    }

    private static void compare(EntryItemOffsetList list, int[] ids, int query) {
        int first = -1;
        int after = ids.length;
        for (int i = 0; i < ids.length; i++) {
            if (first == -1 && ids[i] == query) first = i;
            if (ids[i] > query) { after = i; break; }
        }
        check(list.indexOfIdx(query) == first, "first match: " + query);
        check(list.findSortPoint(query) == after, "insertion point: " + query);
    }

    private static void comparison() {
        Random random = new Random(0x5a125eL);
        for (int length : new int[]{0, 1, 2, 3, 16, 127, 512}) {
            int[] ids = new int[length];
            for (int i = 0; i < length; i++) ids[i] = random.nextInt(128) * 2;
            Arrays.sort(ids);
            EntryItemOffsetList list = sparse(ids);
            for (int q = -1; q <= 257; q++) compare(list, ids, q);
            compare(list, ids, Integer.MIN_VALUE);
            compare(list, ids, Integer.MAX_VALUE);
        }
        int[] ids = {0, 0, 1, 32768, 65535, 65535};
        EntryItemOffsetList list = sparse(ids);
        for (int q : new int[]{-1, 0, 1, 2, 32767, 32768, 32769, 65534, 65535, 65536}) {
            compare(list, ids, q);
        }
        OffsetItem original = list.get(4);
        OffsetItem inserted = list.createAt(list.findSortPoint(65535));
        inserted.setIdx(65535);
        check(list.get(4) == original && list.get(6) == inserted, "insert after duplicates");
        check(list.indexOfIdx(65535) == 4, "keep first duplicate");
        System.out.println("PASS deterministic linear-oracle comparison, bounds and duplicates");
    }

    private static void denseAndNulls() {
        for (boolean offset16 : new boolean[]{false, true}) {
            EntryItemOffsetList list = new EntryItemOffsetList(new IntegerItem());
            if (offset16) list.setCreator(OffsetItem.CREATOR_OFFSET16);
            list.setSize(5);
            for (int q = -1; q <= 6; q++) compare(list, new int[]{0, 1, 2, 3, 4}, q);
            list.add((OffsetItem) null);
            list.add(2, null);
            list.set(2, null);
            check(list.size() == 5 && list.get(2) != null, "superclass ignores null writes");
            check(list.get(-1) == null && list.get(5) == null, "out of range remains null");
        }
        EntryItemOffsetList list = sparse(new int[]{2, 4});
        list.add((OffsetItem) null);
        list.set(0, null);
        check(list.size() == 2 && list.indexOfIdx(2) == 0, "sparse null writes ignored");
        System.out.println("PASS dense offsets and superclass null behavior");
    }

    private static final class CountingList extends EntryItemOffsetList {
        int reads;
        CountingList() { super(new IntegerItem()); }
        @Override public OffsetItem get(int index) {
            reads++;
            return super.get(index);
        }
    }

    private static void workBound() {
        CountingList list = new CountingList();
        list.setCreator(OffsetItem.CREATOR_SPARSE);
        list.setSize(32768);
        for (int i = 0; i < list.size(); i++) list.get(i).setIdx(i * 2);
        int maximum = 0;
        // At most floor(log2(n)) + 1 probes, plus one equality read.
        for (int q : new int[]{Integer.MIN_VALUE, -1, 0, 1, 32768, 65534, 65535, Integer.MAX_VALUE}) {
            list.reads = 0;
            int found = list.indexOfIdx(q);
            check(found == (q >= 0 && q <= 65534 && q % 2 == 0 ? q / 2 : -1), "large lookup");
            check(list.reads <= 17, "lookup exceeds logarithmic work: " + list.reads);
            maximum = Math.max(maximum, list.reads);
            list.reads = 0;
            int point = list.findSortPoint(q);
            int expected = q < 0 ? 0 : q >= 65534 ? list.size() : q / 2 + 1;
            check(point == expected, "large insertion point");
            check(list.reads <= 16, "insertion exceeds logarithmic work: " + list.reads);
            maximum = Math.max(maximum, list.reads);
        }
        System.out.println("PASS work bound: n=32768, max get calls=" + maximum + ", limits=17/16");
    }

    private static void roundTrip() throws Exception {
        TypeBlock block = new TypeBlock();
        block.setTypeId((byte) 1);
        EntryItemList entries = block.getEntryArray();
        entries.setOffsetType(TypeHeader.OFFSET_SPARSE);
        int[] insertionOrder = {100, 0, 65535, 7, 32768, 2};
        for (int id : insertionOrder) entries.getOrCreate(id).setValueAsRaw(ValueType.DEC, id + 17);
        Entry same = entries.getEntry(7);
        check(entries.getOrCreate(7) == same && entries.size() == 6, "reuse existing entry");
        check(entries.getEntry(3) == null && entries.getEntry(-1) == null, "missing entry returns null");
        block.refresh();
        byte[] bytes = block.getBytes();
        TypeBlock decoded = new TypeBlock();
        try (BlockReader reader = new BlockReader(bytes)) { decoded.readBytes(reader); }
        EntryItemList result = decoded.getEntryArray();
        check(result.isSparse() && result.size() == 6, "sparse type survives read");
        int[] sorted = insertionOrder.clone();
        Arrays.sort(sorted);
        for (int i = 0; i < sorted.length; i++) {
            int id = sorted[i];
            check(result.getEntryId(i) == id, "sorted IDs survive read");
            check(result.getEntry(id).getResValue().getData() == id + 17, "value survives read");
        }
        result.setOffsetType(TypeHeader.OFFSET_32);
        result.setOffsetType(TypeHeader.OFFSET_SPARSE);
        for (int id : sorted) check(result.getEntry(id).getResValue().getData() == id + 17,
                "dense/sparse conversion preserves value");
        decoded.refresh();
        check(Arrays.equals(bytes, decoded.getBytes()), "binary round trip after conversion");
        System.out.println("PASS sparse insertion, TypeBlock binary round trip and dense/sparse conversion");
    }

    public static void main(String[] args) throws Exception {
        comparison();
        denseAndNulls();
        workBound();
        roundTrip();
        System.out.println("PASS SparseLookupTest: " + checks + " checks");
    }
}
