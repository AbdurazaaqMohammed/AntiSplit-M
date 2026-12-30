import com.reandroid.arsc.array.PackageArray;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.item.IntegerItem;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ValueType;
import java.io.IOException;

/** Bounded regression: package chunks, not the header count, create packages. */
public final class TablePackageCountTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private static final class CountingPackages extends PackageArray {
        int created;
        CountingPackages(IntegerItem count) { super(count); }
        @Override public PackageBlock newInstance() {
            created++;
            return super.newInstance();
        }
    }

    private static void headerDoesNotAllocate() throws Exception {
        IntegerItem count = new IntegerItem();
        CountingPackages packages = new CountingPackages(count);
        try (BlockReader reader = new BlockReader(new byte[]{8, 0, 0, 0})) {
            count.readBytes(reader);
        }
        check(count.get() == 8, "header count was read");
        check(packages.created == 0,
                "header read created " + packages.created + " placeholder packages");
        check(packages.size() == 0, "header read changed package array size");
        packages.createNext();
        packages.refresh();
        check(packages.created == 1 && count.get() == 1, "array refresh writes actual count");
        packages.clear();
        packages.refresh();
        check(count.get() == 0, "empty array refresh writes zero count");
        System.out.println("PASS header count 8 creates no placeholders; array refresh updates count");
    }

    private static TableBlock fixture(int count) {
        TableBlock table = new TableBlock();
        for (int i = 0; i < count; i++) {
            PackageBlock pkg = table.newPackage(0x7f + i, "test.package" + i);
            Entry entry = pkg.getOrCreateSpecTypePair(1, "integer")
                    .getTypeBlockArray().createNext().getOrCreateEntry(0);
            entry.setValueAsRaw(ValueType.DEC, 100 + i);
            entry.setName("value_" + i);
        }
        table.refresh();
        return table;
    }

    private static TableBlock load(byte[] bytes) throws IOException {
        TableBlock table = new TableBlock();
        try (BlockReader reader = new BlockReader(bytes)) { table.readBytes(reader); }
        return table;
    }

    private static void verify(TableBlock table, int count) {
        check(table.size() == count, "actual package count " + count);
        for (int i = 0; i < count; i++) {
            PackageBlock pkg = table.get(i);
            check(pkg.getId() == 0x7f + i, "package ID/order " + i);
            check(("test.package" + i).equals(pkg.getName()), "package name " + i);
            Entry entry = table.getEntry("test.package" + i, "integer", "value_" + i);
            check(entry != null, "resource exists " + i);
            check(entry.getResourceId() == ((0x7f + i) << 24 | 0x10000), "resource ID " + i);
            check(entry.getResValue().getValueType() == ValueType.DEC
                    && entry.getResValue().getData() == 100 + i, "resource value " + i);
        }
    }

    private static int storedCount(byte[] bytes) {
        return (bytes[8] & 255) | ((bytes[9] & 255) << 8)
                | ((bytes[10] & 255) << 16) | ((bytes[11] & 255) << 24);
    }

    private static void roundTrips() throws Exception {
        for (int actual : new int[]{0, 1, 3}) {
            byte[] original = fixture(actual).getBytes();
            check(storedCount(original) == actual, "generated header count");
            for (int declared : new int[]{0, 1, 3, 8}) {
                byte[] bytes = original.clone();
                bytes[8] = (byte) declared;
                bytes[9] = bytes[10] = bytes[11] = 0;
                TableBlock read = load(bytes);
                verify(read, actual);
                check(read.getHeaderBlock().getPackageCount().get() == declared,
                        "read preserves declared count until refresh");
                read.refresh();
                check(read.getHeaderBlock().getPackageCount().get() == actual,
                        "table refresh writes actual count");
                byte[] written = read.getBytes();
                check(storedCount(written) == actual, "serialized actual count");
                verify(load(written), actual);
            }
        }
        System.out.println("PASS zero/one/three package round trips; declared counts 0/1/3/8 preserve real chunks and values");
    }

    private static void wrongTableType() throws Exception {
        byte[] bytes = fixture(0).getBytes();
        // STRING instead of TABLE; retain a complete header with bounded count 8.
        bytes[0] = 1;
        bytes[1] = 0;
        bytes[8] = 8;
        TableBlock table = new TableBlock();
        try (BlockReader reader = new BlockReader(bytes)) {
            try {
                table.readBytes(reader);
                throw new AssertionError("wrong table type accepted");
            } catch (IOException expected) {
                check(table.getHeaderBlock().getPackageCount().get() == 8,
                        "wrong-type header count reached parser");
                // Rejection precedes TableBlock's package-array clear, so size is observable.
                check(table.size() == 0, "wrong-type header created placeholders before rejection");
            }
        }
        System.out.println("PASS wrong table type rejects with IOException and no placeholders");
    }

    public static void main(String[] args) throws Exception {
        headerDoesNotAllocate();
        roundTrips();
        wrongTableType();
        System.out.println("PASS TablePackageCountTest checks=" + checks);
    }
}
