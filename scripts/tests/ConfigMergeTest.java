import com.reandroid.arsc.array.TypeBlockArray;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.item.IntegerItem;
import com.reandroid.arsc.item.SpecFlagsArray;
import com.reandroid.arsc.value.ResConfig;
import com.reandroid.arsc.value.ValueType;
import java.lang.reflect.Field;
import java.util.Arrays;

/** Standalone differential regression against the original merge loop. */
public final class ConfigMergeTest {
    private static int checks;
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }
    private static TypeBlockArray array() {
        TableBlock table = new TableBlock();
        return table.newPackage(127, "test.config")
                .getOrCreateSpecTypePair(1, "integer").getTypeBlockArray();
    }
    private static TypeBlock add(TypeBlockArray array, String qualifier, int id) {
        TypeBlock type = array.createNext();
        type.getResConfig().parseQualifiers(qualifier);
        type.getOrCreateEntry(id).setValueAsRaw(ValueType.DEC, id + 17);
        return type;
    }
    private static void original(TypeBlockArray target, TypeBlockArray source) {
        if (source != null && source != target) {
            int size = source.size();
            for (int i = 0; i < size; i++) {
                TypeBlock type = source.get(i);
                target.getOrCreate(type.getResConfig()).merge(type);
            }
        }
    }
    private static Object cache(TypeBlockArray array) throws Exception {
        Field field = TypeBlockArray.class.getDeclaredField("mQualifiersMap");
        field.setAccessible(true);
        return field.get(array);
    }
    private static void same(TypeBlockArray actual, TypeBlockArray expected) throws Exception {
        check(actual.size() == expected.size(), "config count");
        for (int i = 0; i < actual.size(); i++) {
            check(Arrays.equals(actual.get(i).getBytes(), expected.get(i).getBytes()),
                    "config/order/ID/entries at " + i);
        }
        check((cache(actual) == null) == (cache(expected) == null), "cache lifetime");
    }
    private static void duplicates() throws Exception {
        TypeBlockArray a = array(), b = array(), source = array();
        add(a, "en", 0); add(b, "en", 0);
        TypeBlock lastA = add(a, "en", 1), lastB = add(b, "en", 1);
        // Padding is not a qualifier. Qualifier matching must win over raw equality.
        lastA.getResConfig().setReservedColorModePadding(1);
        lastB.getResConfig().setReservedColorModePadding(1);
        check(a.get(0).getQualifiers().equals(lastA.getQualifiers()), "padding qualifier fixture");
        check(!a.get(0).getResConfig().equals(lastA.getResConfig()), "raw bytes fixture");
        add(source, "en", 2); add(source, "fr", 3); add(source, "fr", 4);
        byte[] before = source.getBytes().clone();
        for (int i = 0; i < 4; i++) {
            a.merge(source); original(b, source); same(a, b);
            check(a.get(0).getEntry(2) == null && lastA.getEntry(2) != null,
                    "last qualifier duplicate must beat first raw match");
            check(Arrays.equals(before, source.getBytes()), "source bytes unchanged");
            check(source.get(0).getParent() == source, "source parent unchanged");
        }
        System.out.println("PASS duplicate qualifiers, unequal raw bytes, qualifier-first precedence, repeated merges, source unchanged");
    }
    private static void mutations() throws Exception {
        for (boolean prime : new boolean[]{false, true}) {
            TypeBlockArray a = array(), b = array(), source = array();
            add(a, "en", 0); add(b, "en", 0);
            add(a, "fr", 1); add(b, "fr", 1);
            if (prime) { a.getTypeBlock("en"); b.getTypeBlock("en"); }
            a.get(1).getResConfig().setLanguage("de");
            b.get(1).getResConfig().setLanguage("de");
            add(source, "de", 2);
            a.merge(source); original(b, source); same(a, b);
            check(a.size() == 2 && a.get(1).getEntry(2) != null, "raw fallback after stale cache miss");
            a.get(0).getResConfig().setLanguage("es");
            b.get(0).getResConfig().setLanguage("es");
            source.get(0).getResConfig().setLanguage("es");
            a.merge(source); original(b, source); same(a, b);
            // Stale cache hit must rebuild, selecting the last duplicate.
            a.get(1).getResConfig().setLanguage("es");
            b.get(1).getResConfig().setLanguage("es");
            source.get(0).getResConfig().setLanguage("de");
            a.merge(source); original(b, source); same(a, b);
        }
        System.out.println("PASS mutation between merges, warm/cold qualifier cache, raw-equality fallback, stale-hit rebuild");
    }
    private static void creation() throws Exception {
        TypeBlockArray a = array(), b = array(), source = array();
        add(source, "en", 0);
        a.merge(source); original(b, source); same(a, b);
        check(cache(a) == null, "createNext must invalidate qualifier cache");
        add(source, "fr", 1); add(source, "en", 2);
        a.merge(source); original(b, source); same(a, b);
        check(cache(a) != null, "lookup after creation must rebuild cache");
        a.merge(null); a.merge(a); same(a, b);
        System.out.println("PASS creation invalidation, rebuild after creation, null/self merge");
    }
    private static void rawDuplicates() throws Exception {
        TypeBlockArray a = array(), b = array(), source = array();
        for (TypeBlockArray target : new TypeBlockArray[]{a, b}) {
            add(target, "en", 0); add(target, "fr", 1);
            target.getTypeBlock("en");
            target.get(0).getResConfig().setLanguage("de");
            target.get(1).getResConfig().setLanguage("de");
        }
        add(source, "de", 2);
        a.merge(source); original(b, source); same(a, b);
        check(a.get(0).getEntry(2) != null && a.get(1).getEntry(2) == null,
                "stale qualifier miss must choose first raw duplicate");
        a.merge(array()); same(a, b);
        System.out.println("PASS first raw duplicate fallback and empty-source no-op");
    }
    private static TableBlock load(byte[] bytes) throws Exception {
        TableBlock table = new TableBlock();
        try (BlockReader reader = new BlockReader(bytes)) { table.readBytes(reader); }
        return table;
    }
    private static void reload() throws Exception {
        TableBlock target = new TableBlock(), expected = new TableBlock();
        PackageBlock pa = target.newPackage(127, "test.config"), pb = expected.newPackage(127, "test.config");
        for (int split = 0; split < 3; split++) {
            TableBlock source = new TableBlock();
            PackageBlock pkg = source.newPackage(127, "test.config");
            TypeBlockArray sa = pkg.getOrCreateSpecTypePair(1, "integer").getTypeBlockArray();
            for (int c = 0; c < 40; c++) {
                TypeBlock type = add(sa, "sw" + (100 + c + split * 20) + "dp", split);
                type.getEntry(split).setName("item_" + split);
            }
            source.refresh();
            byte[] before = source.getBytes().clone();
            TypeBlockArray a = pa.getOrCreateSpecTypePair(1, "integer").getTypeBlockArray();
            TypeBlockArray b = pb.getOrCreateSpecTypePair(1, "integer").getTypeBlockArray();
            a.merge(sa); original(b, sa);
            check(Arrays.equals(before, source.getBytes()), "table source unchanged");
        }
        target.refresh(); expected.refresh();
        check(Arrays.equals(target.getBytes(), expected.getBytes()), "serialized original parity");
        TableBlock reread = load(target.getBytes());
        TypeBlockArray types = reread.getPackageArray().getPackageBlockById(127).getSpecTypePair(1).getTypeBlockArray();
        check(types.size() == 80, "reloaded config count");
        for (int c = 0; c < 80; c++) {
            ResConfig config = new ResConfig(); config.parseQualifiers("sw" + (100 + c) + "dp");
            TypeBlock type = types.getTypeBlock(config);
            check(type != null && type.getTypeId() == 1, "reloaded config and ID");
            for (int split = 0; split < 3; split++) {
                if (c >= split * 20 && c < split * 20 + 40) {
                    check(type.getEntry(split) != null && ("item_" + split).equals(type.getEntry(split).getName()),
                            "reloaded entry name/ID");
                    check(type.getEntry(split).getResValue().getData() == split + 17,
                            "reloaded entry value");
                }
            }
        }
        System.out.println("PASS serialized table reloads, order/IDs/names and original byte parity");
    }
    private static void specFlags() {
        for (int n : new int[]{0, 3, 65536, 65539}) {
            IntegerItem count = new IntegerItem();
            SpecFlagsArray actual = new SpecFlagsArray(count);
            SpecFlagsArray expected = new SpecFlagsArray(new IntegerItem());
            SpecFlagsArray source = new SpecFlagsArray(new IntegerItem());
            actual.setSize(7);
            actual.put(0, 0x80000000);
            actual.put(1, 0x40000001);
            actual.put(6, 42);
            expected.set(actual.toArray());
            source.setSize(n);
            for (int i = 0; i < n; i++) source.put(i, i % 3 == 2 ? 0 : 0x40000001);
            byte[] before = source.getBytes().clone();
            for (int pass = 0; pass < 2; pass++) {
                expected.ensureArraySize(n);
                int[] old = expected.toArray(), incoming = source.toArray();
                for (int i = 0; i < n; i++) {
                    if (incoming[i] != 0) expected.put(i, old[i] | incoming[i]);
                }
                actual.merge(source);
                check(count.get() == expected.size(), "flag count");
                check(Arrays.equals(expected.getBytes(), actual.getBytes()), "flag snapshot parity");
                check(Arrays.equals(before, source.getBytes()), "source flags changed");
            }
        }
        System.out.println("PASS spec flag bytes match snapshot merge, including high bits and oversized arrays");
    }
    public static void main(String[] args) throws Exception {
        specFlags(); duplicates(); mutations(); creation(); rawDuplicates(); reload();
        System.out.println("PASS all " + checks + " configuration merge checks");
    }
}
