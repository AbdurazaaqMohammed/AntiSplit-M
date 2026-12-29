import com.reandroid.arsc.base.Block;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.item.IntegerItem;
import com.reandroid.arsc.item.ReferenceItem;
import com.reandroid.arsc.item.StringItem;
import com.reandroid.arsc.item.StyleItem;
import com.reandroid.arsc.pool.SpecStringPool;
import com.reandroid.arsc.pool.StringPool;
import com.reandroid.arsc.pool.TableStringPool;
import com.reandroid.arsc.pool.TypeStringPool;
import com.reandroid.arsc.value.Entry;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Objects;

/** Standalone host regression. Compile with --release 8 and the API 28 stub. */
public final class StringPoolMergeTest {
    private static int checks;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static final class Ref implements ReferenceItem {
        private int index;
        public int get() { return index; }
        public void set(int value) { index = value; }
        public <T extends Block> T getReferredParent(Class<T> type) { return null; }
    }

    private static Ref[] refs(StringItem item, int count) {
        Ref[] result = new Ref[count];
        for (int i = 0; i < count; i++) {
            result[i] = new Ref();
            item.addReference(result[i]);
        }
        return result;
    }

    private static void intact(StringItem item, Ref[] refs) {
        check(item.getReferencesSize() == refs.length, "reference count changed");
        for (Ref ref : refs) {
            check(ref.get() == item.getIndex(), "reference index changed");
            boolean found = false;
            Iterator<ReferenceItem> iterator = item.getReferences();
            while (iterator.hasNext()) found |= iterator.next() == ref;
            check(found, "reference identity lost");
        }
    }

    private static <T extends StringItem> void plain(StringPool<T> target,
            StringPool<T> source, int leftRefs, int rightRefs, String text) {
        target.ensureStringLinkUnlockedInternal();
        source.ensureStringLinkUnlockedInternal();
        source.createNewString("source padding");
        T left = target.createNewString(text), right = source.createNewString(text);
        Ref[] a = refs(left, leftRefs), b = refs(right, rightRefs);
        int oldComparison = left.compareTo(right);
        int index = right.getIndex();
        byte[] bytes = right.getBytes().clone();
        for (int i = 0; i < 4; i++) {
            target.merge(source);
            check(target.size() == 2, "plain duplicate: " + target.getClass().getSimpleName()
                    + " refs=" + leftRefs + "/" + rightRefs);
            check(target.getString(text) == left, "existing item was replaced");
            check(left.compareTo(right) == oldComparison, "global comparator changed");
            check(right.getIndex() == index && source.size() == 2, "source structure changed");
            check(Arrays.equals(bytes, right.getBytes()), "source string bytes changed");
            intact(left, a);
            intact(right, b);
        }
    }

    private static void matrix() {
        String[] values = {"", "ASCII", "caf\u00e9 \u4e2d\u6587 a\ud83d\ude03z", "a\u0000b"};
        for (boolean left : new boolean[]{true, false}) {
            for (boolean right : new boolean[]{true, false}) {
                for (int[] counts : new int[][]{{2, 1}, {0, 1}, {1, 0}, {1, 1}}) {
                    for (String text : values) {
                        plain(new TableStringPool(left), new TableStringPool(right),
                                counts[0], counts[1], text);
                        plain(new SpecStringPool(left), new SpecStringPool(right),
                                counts[0], counts[1], text);
                    }
                }
            }
        }
        System.out.println("PASS both resource pools: refs 2/1,0/1,1/0,1/1; repeated merges; UTF8/16 Unicode; source references");
    }

    private static <T extends StringItem> T styled(StringPool<T> pool) {
        pool.ensureStringLinkUnlockedInternal();
        T item = pool.createNewString("hello");
        StyleItem span = pool.getStyleArray().createNext();
        item.linkStyleItemInternal(span);
        span.add("b", 0, 4);
        pool.onStringChanged("hello", item);
        return item;
    }

    private static <T extends StringItem> void mergeStyled(StringPool<T> target,
            StringPool<T> source, boolean insertsStyle) {
        try {
            target.merge(source);
            check(!(target instanceof SpecStringPool) || !insertsStyle,
                    "SpecString unexpectedly supports creating styles");
        } catch (NullPointerException expected) {
            // SpecString.getOrCreateStyle() returns null. Preserve this existing limit.
            if (!(target instanceof SpecStringPool) || !insertsStyle) throw expected;
            check(true, "existing SpecString style-copy limitation");
        }
    }

    private static <T extends StringItem> void styles(StringPool<T> target,
            StringPool<T> source, boolean styledTarget) {
        target.ensureStringLinkUnlockedInternal();
        source.ensureStringLinkUnlockedInternal();
        T a = styledTarget ? styled(target) : target.createNewString("<b>hello</b>");
        T b = styledTarget ? source.createNewString("<b>hello</b>") : styled(source);
        check(a.getXml().equals(b.getXml()), "fixture needs the same XML map key");
        check(a.hasStyle() != b.hasStyle(), "fixture style distinction");
        mergeStyled(target, source, !styledTarget);
        if (target instanceof SpecStringPool && !styledTarget) {
            check(target.size() == 2, "styled spec must reach existing copy failure, not match plain");
            return;
        }
        int plain = 0, styled = 0;
        Iterator<T> iterator = target.getAll(a.getXml());
        while (iterator.hasNext()) {
            if (iterator.next().hasStyle()) styled++; else plain++;
        }
        check(plain == 1 && styled == 1, "styled/plain XML-key collision merged");
    }

    private static <T extends StringItem> void styledRefs(StringPool<T> target,
            StringPool<T> source, boolean equal) {
        T a = styled(target), b = styled(source);
        refs(a, equal ? 1 : 2);
        refs(b, 1);
        int before = target.size();
        boolean oldMatch = a.compareTo(b) == 0;
        check(oldMatch == equal, "styled comparison fixture");
        mergeStyled(target, source, !oldMatch);
        check(target.size() == before + (oldMatch ? 0 : 1), "styled reference behavior changed");
        check(b.hasStyle() && "<b>hello</b>".equals(b.getXml()), "source style changed");
    }

    private static void styles() {
        for (boolean direction : new boolean[]{true, false}) {
            styles(new TableStringPool(true), new TableStringPool(false), direction);
            styles(new SpecStringPool(false), new SpecStringPool(true), direction);
            styledRefs(new TableStringPool(true), new TableStringPool(false), direction);
            styledRefs(new SpecStringPool(false), new SpecStringPool(true), direction);
        }
        System.out.println("PASS styled/plain same XML key both directions; styled equal/unequal refs keep old behavior");
    }

    private static <T extends StringItem> void nulls(StringPool<T> target,
            StringPool<T> source, int mode, boolean equalRefs) {
        target.ensureStringLinkUnlockedInternal();
        source.ensureStringLinkUnlockedInternal();
        T a = target.createNewString(mode == 3 ? "flagged" : "");
        T b = source.createNewString(mode == 3 ? "flagged" : "");
        if (mode == 0 || mode == 1) a.set((String) null);
        if (mode == 0 || mode == 2) b.set((String) null);
        if (mode == 3) { a.setNull(true); b.setNull(true); }
        refs(a, equalRefs ? 1 : 2);
        refs(b, 1);
        boolean oldMatch = Objects.equals(a.getXml(), b.getXml()) && a.compareTo(b) == 0;
        target.merge(source);
        check(target.size() == (oldMatch ? 1 : 2), "null/empty boundary changed mode=" + mode);
        check(b.isNull() == (mode != 1), "source null flag changed");
        int size = target.size();
        target.merge(null);
        target.merge(target);
        check(target.size() == size, "null/self pool merge changed");
    }

    private static void boundaries() {
        for (int mode = 0; mode < 4; mode++) {
            for (boolean equal : new boolean[]{true, false}) {
                nulls(new TableStringPool(true), new TableStringPool(false), mode, equal);
                nulls(new SpecStringPool(false), new SpecStringPool(true), mode, equal);
            }
        }
        TypeStringPool a = new TypeStringPool(true, new IntegerItem());
        TypeStringPool b = new TypeStringPool(false, new IntegerItem());
        refs(a.createNewString("string"), 2);
        b.createNewString("padding");
        refs(b.createNewString("string"), 1);
        a.merge(b);
        check(a.size() == 3, "non-resource pool index-based behavior changed");
        System.out.println("PASS null/empty/flagged-null old comparison; null/self merge; TypeStringPool unchanged");
    }

    private static <T extends StringItem> void favourite(StringPool<T> target, StringPool<T> source) {
        target.ensureStringLinkUnlockedInternal();
        source.ensureStringLinkUnlockedInternal();
        T first = target.createNewString("duplicate"), second = target.createNewString("duplicate");
        refs(first, 1);
        refs(second, 2);
        refs(source.createNewString("duplicate"), 3);
        // The map sorts on insertion, not on later reference-count changes.
        T preferred = target.getString("duplicate");
        check(preferred == first || preferred == second, "missing preferred duplicate");
        T remaining = preferred == first ? second : first;
        target.merge(source);
        check(target.size() == 2 && target.getString("duplicate") == preferred, "merge changed preferred duplicate");
        target.removeString(preferred);
        check(target.getString("duplicate") == remaining, "removal did not expose remaining duplicate");
        target.merge(source);
        check(target.size() == 1 && target.getString("duplicate") == remaining, "merge after preferred removal");
    }

    private static void favourites() {
        favourite(new TableStringPool(true), new TableStringPool(false));
        favourite(new SpecStringPool(false), new SpecStringPool(true));
        System.out.println("PASS map preferred duplicate unchanged, including after removal");
    }

    private static TableBlock table(boolean utf8, boolean padding, String... qualifiers) {
        TableBlock table = new TableBlock();
        table.getStringPool().setUtf8(utf8);
        PackageBlock pkg = table.newPackage(0x7f, "test.merge");
        pkg.getSpecStringPool().setUtf8(utf8);
        pkg.getOrCreateSpecTypePair(1, "string");
        if (padding) {
            Entry base = pkg.getOrCreateEntry((byte) 1, (short) 1, "");
            base.setValueAsString("base-only value");
            base.setName("base_only");
        }
        for (String qualifier : qualifiers) {
            Entry entry = pkg.getOrCreateEntry((byte) 1, (short) 0, qualifier);
            entry.setValueAsString("caf\u00e9 \u4e2d\u6587 \ud83d\ude03");
            entry.setName("shared");
        }
        table.refresh();
        return table;
    }

    private static byte[] bytes(TableBlock table) {
        table.refresh();
        return table.getBytes();
    }

    private static void verifyTable(TableBlock table) {
        PackageBlock pkg = table.getPackageBlockById(0x7f);
        check(table.getStringPool().size() == 2 && pkg.getSpecStringPool().size() == 2,
                "full merge duplicated table/spec strings");
        int configs = 0;
        Iterator<?> configIterator = pkg.getResConfigs();
        while (configIterator.hasNext()) { configIterator.next(); configs++; }
        check(configs == 3, "unexpected config count");
        Entry base = pkg.getEntry("", "string", "base_only");
        check(base != null && "base-only value".equals(base.getValueAsString())
                && base.getResourceId() == 0x7f010001, "base-only resource changed");
        int entries = 0;
        Iterator<Entry> sharedEntries = pkg.getEntries("string", "shared");
        while (sharedEntries.hasNext()) { sharedEntries.next(); entries++; }
        check(entries == 3, "missing/extra shared configuration");
        for (String qualifier : new String[]{"", "en", "fr"}) {
            Entry entry = pkg.getEntry(qualifier, "string", "shared");
            check(entry != null && !entry.isNull() && entry.getResourceId() == 0x7f010000,
                    "missing shared resource " + qualifier);
            check("caf\u00e9 \u4e2d\u6587 \ud83d\ude03".equals(entry.getValueAsString()), "wrong value " + qualifier);
            check(entry.getResValue().getData() == 1 && entry.getSpecReference() == 1,
                    "wrong remapped table/spec index " + qualifier);
            check(entry.getSpecString() == pkg.getSpecStringPool().get(1), "wrong spec object");
        }
        check(table.getStringPool().get(1).getReferencesSize() == 3, "table references not remapped");
        check(pkg.getSpecStringPool().get(1).getReferencesSize() == 3, "spec references not remapped");
    }

    private static void fullTables() throws Exception {
        for (boolean left : new boolean[]{true, false}) {
            for (boolean right : new boolean[]{true, false}) {
                TableBlock target = table(left, true, "", "en"), source = table(right, false, "fr");
                byte[] original = bytes(source);
                Entry sourceEntry = source.getPackageBlockById(0x7f).getEntry("fr", "string", "shared");
                StringItem sourceString = source.getStringPool().get(0);
                StringItem sourceSpec = sourceEntry.getSpecString();
                check(sourceEntry.getResourceId() == 0x7f010000
                        && sourceEntry.getSpecReference() == 0 && sourceEntry.getResValue().getData() == 0,
                        "source stable ID/index fixture");
                check(target.getStringPool().get(1).getReferencesSize() == 2
                        && sourceString.getReferencesSize() == 1, "full table reference fixture");
                for (int repeat = 0; repeat < 3; repeat++) {
                    target.merge(source);
                    verifyTable(target);
                    TableBlock decoded = new TableBlock();
                    try (BlockReader reader = new BlockReader(bytes(target))) { decoded.readBytes(reader); }
                    verifyTable(decoded);
                    check(Arrays.equals(original, bytes(source)), "source table bytes changed");
                    check(sourceEntry.getSpecString() == sourceSpec && source.getStringPool().get(0) == sourceString,
                            "source object identity changed");
                    check(sourceString.getReferencesSize() == 1 && sourceSpec.getReferencesSize() == 1,
                            "source table references changed");
                }
            }
        }
        System.out.println("PASS TableBlock default/en + fr: remap, repeat, serialize/reload, source bytes/objects/references unchanged");
    }

    public static void main(String[] args) throws Exception {
        matrix();
        styles();
        boundaries();
        favourites();
        fullTables();
        System.out.println("PASS StringPoolMergeTest: " + checks + " checks");
    }
}
