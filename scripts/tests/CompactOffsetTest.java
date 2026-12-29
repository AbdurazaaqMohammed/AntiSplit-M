import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.header.TypeHeader;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ResValueMap;
import com.reandroid.arsc.value.ValueType;

/** Compact type offsets count four-byte units. Only OFFSET16 reserves 0xffff. */
public final class CompactOffsetTest {
    private static TypeBlock type(int format) {
        TypeBlock block = new TypeBlock();
        block.setTypeId((byte) 1);
        block.getEntryArray().setOffsetType(format);
        return block;
    }

    private static TypeBlock roundTrip(TypeBlock block) throws Exception {
        block.refresh();
        if ((block.getHeaderBlock().getEntriesStart().get() & 3) != 0)
            throw new AssertionError("entry data is not four-byte aligned");
        TypeBlock copy = new TypeBlock();
        try (BlockReader reader = new BlockReader(block.getBytes())) {
            copy.readBytes(reader);
        }
        if (copy.countBytes() != block.countBytes()) throw new AssertionError("lost bytes on read");
        return copy;
    }

    private static void addBag(TypeBlock block, int id, int count) {
        Entry entry = block.getEntryArray().getOrCreate(id);
        entry.ensureComplex(true);
        entry.getResTableMapEntry().setValuesCount(count);
        for (int i = 0; i < count; i++) {
            ResValueMap item = entry.getResValueMapArray().get(i);
            item.setArrayIndex(i + 1);
            item.setValueType(ValueType.DEC);
            item.setData(id + i);
        }
    }

    private static void checkBag(TypeBlock block, int id, int count) {
        Entry entry = block.getEntry(id);
        if (entry == null || !entry.isComplex() || entry.getResValueMapArray().size() != count)
            throw new AssertionError("missing bag " + id);
        for (int i = 0; i < count; i++) {
            if (entry.getResValueMapArray().get(i).getData() != id + i)
                throw new AssertionError("bad bag value at " + id + ":" + i);
        }
    }

    private static void merge(int format, int offset) throws Exception {
        TypeBlock left = type(format), right = type(format);
        // Each entry has 16 fixed bytes. Each bag item adds another 12 bytes.
        int records = 2 + (offset - 262136) / 4;
        int items = (offset - records * 16) / 12;
        addBag(left, 3, items / 2);
        addBag(right, 7, items - items / 2);
        for (int i = 2; i < records; i++)
            left.getEntryArray().getOrCreate(7 + 2 * i).setValueAsRaw(ValueType.DEC, i);
        right.getEntryArray().getOrCreate(21).setValueAsRaw(ValueType.DEC, 1234);
        left = roundTrip(left);
        right = roundTrip(right);
        if (left.getEntryArray().getOffsetType() != format || right.getEntryArray().getOffsetType() != format)
            throw new AssertionError("inputs should fit");
        left.getEntryArray().merge(right.getEntryArray());
        TypeBlock result = roundTrip(left);
        Entry last = result.getEntry(21);
        if (last == null || last.isNull() || last.getResValue().getData() != 1234)
            throw new AssertionError("lost ID 21 at byte offset " + offset);
        if (result.getEntryArray().getOffsetReferenceList().get(last.getIndex()).getOffset() != offset)
            throw new AssertionError("wrong offset");
        checkBag(result, 3, items / 2);
        checkBag(result, 7, items - items / 2);
        for (int i = 2; i < records; i++)
            if (result.getEntry(7 + 2 * i).getResValue().getData() != i) throw new AssertionError();
        int limit = format == TypeHeader.OFFSET_16 ? 262136 : 262140;
        int expected = offset <= limit ? format : TypeHeader.OFFSET_32;
        if (result.getEntryArray().getOffsetType() != expected || result.getEntryArray().countNonNull() != records + 1)
            throw new AssertionError("wrong format or entry count");
        System.out.println("PASS " + (format == TypeHeader.OFFSET_16 ? "OFFSET16" : "SPARSE")
                + " start=" + offset + (expected == format ? " retained" : " promoted to OFFSET32"));
    }

    public static void main(String[] args) throws Exception {
        TypeBlock odd = type(TypeHeader.OFFSET_16);
        odd.getEntryArray().getOrCreate(2).setValueAsRaw(ValueType.DEC, 12);
        odd = roundTrip(odd);
        if (odd.getEntry(2).getResValue().getData() != 12 || odd.getEntryArray().size() != 3)
            throw new AssertionError("odd offset count");
        odd.getEntryArray().getOrCreate(3).setValueAsRaw(ValueType.DEC, 13);
        odd = roundTrip(odd);
        if (odd.getEntry(3).getResValue().getData() != 13) throw new AssertionError("even offset count");
        System.out.println("PASS OFFSET16 odd and even counts aligned");
        for (int format : new int[]{TypeHeader.OFFSET_16, TypeHeader.OFFSET_SPARSE})
            for (int offset = 262136; offset <= 262144; offset += 4) merge(format, offset);
    }
}
