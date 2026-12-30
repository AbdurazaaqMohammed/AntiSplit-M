import com.reandroid.apk.ApkBundle;
import com.reandroid.apk.ApkModule;
import com.reandroid.app.AndroidManifest;
import com.reandroid.archive.ByteInputSource;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.TypeBlock;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlElement;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ValueType;
import com.reandroid.xml.StyleDocument;

import java.io.File;

/** Compare the app's consuming merge with the copy path, including a serialized reload. */
public class BundleWriteTest {
    private static final String PKG = "dev.antisplit.bundle";
    private static final String SPLITS = "com.android.vending.splits";
    private static final String PATH = "res/xml/shared.xml";
    private static final byte[] MARKER = {12, 34, 56};

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void value(TypeBlock type, int index, String name, String text) {
        Entry entry = type.getOrCreateEntry(index);
        entry.setValueAsString(text);
        entry.setName(name);
    }

    private static ApkModule module(boolean split, int packages, boolean shared) {
        ApkModule module = new ApkModule();
        module.setLoadDefaultFramework(false);
        module.setModuleName(split ? "config.fr" : "base");
        AndroidManifestBlock manifest = new AndroidManifestBlock();
        manifest.setPackageName(PKG);
        manifest.setVersionCode(1);
        if (split) manifest.setSplit("config.fr", true);
        manifest.getOrCreateApplicationElement();
        module.setManifest(manifest);
        if (shared && !split) {
            ResXmlElement meta = manifest.getOrCreateNamedElement(AndroidManifest.PATH_APPLICATION_META_DATA, SPLITS);
            meta.getOrCreateAndroidAttribute(AndroidManifest.NAME_resource, AndroidManifest.ID_resource)
                    .setTypeAndData(ValueType.REFERENCE, 0x7f020000);
            module.add(new ByteInputSource(MARKER, PATH));
        }
        if (packages == 0) return module;
        TableBlock table = new TableBlock();
        table.getStringPool().setUtf8(split);
        for (int i = 0; i < packages; i++) {
            PackageBlock pkg = table.newPackage(127 + i, i == 0 ? PKG : PKG + ".other");
            pkg.getOrCreateSpecTypePair(1, "string");
            TypeBlock type = pkg.getOrCreateTypeBlock((byte) 1, split ? "fr" : "");
            if (!split && i == 0) {
                Entry title = type.getOrCreateEntry(2);
                title.setValueAsString(StyleDocument.create("<b>Title</b>"));
                title.setName("title");
            }
            value(type, 0, "label", split ? "bonjour" : "hello");
            value(type, 1, "common", "caf\u00e9");
            if (shared && i == 0) {
                pkg.getOrCreateSpecTypePair(2, "xml");
                TypeBlock xml = pkg.getOrCreateTypeBlock((byte) 2, split ? "fr" : "");
                value(xml, 0, "splits", PATH);
                value(xml, 1, "unrelated", PATH);
            }
        }
        table.refresh();
        module.setTableBlock(table);
        return module;
    }

    private static void scenario(boolean fast, int packages, boolean shared) throws Exception {
        File apk = File.createTempFile("bundle-write-", ".apk");
        try (ApkBundle bundle = new ApkBundle()) {
            ApkModule base = module(false, packages, shared);
            TableBlock original = base.getTableBlock();
            if (fast && packages == 1) {
                original.getStringPool().getHeaderBlock().setSorted(true);
                original.pickOne().getSpecStringPool().getHeaderBlock().setSorted(true);
                original.pickOne().getTypeStringPool().getHeaderBlock().setSorted(true);
            }
            bundle.addModule(module(true, 1, shared));
            bundle.addModule(base);
            try (ApkModule merged = fast ? bundle.mergeForWrite(true) : bundle.mergeModules(true)) {
                TableBlock table = merged.getTableBlock();
                check((table == original) == (fast && packages == 1), "transfer policy");
                check(!base.hasTableBlock() && !base.hasAndroidManifest(), "base not released");
                check(table.getApkFile() == merged, "wrong owner");
                check(merged.getAndroidManifest().getTableBlock() == table, "manifest not linked");
                merged.writeApk(apk);
            }
            try (ApkModule reloaded = ApkModule.loadApkFile(apk)) {
                reloaded.setLoadDefaultFramework(false);
                AndroidManifestBlock manifest = reloaded.getAndroidManifest();
                check(PKG.equals(manifest.getPackageName()) && !manifest.isSplit(), "base manifest");
                check(manifest.getNamedElement(AndroidManifest.PATH_APPLICATION_META_DATA, SPLITS) == null,
                        "split metadata remains");
                TableBlock table = reloaded.getTableBlock();
                check(table.getPackageArray().size() == Math.max(1, packages), "package count");
                PackageBlock pkg = table.getPackageBlockById(127);
                if (fast && packages == 1) {
                    check(!table.getStringPool().getHeaderBlock().isSorted()
                            && !pkg.getSpecStringPool().getHeaderBlock().isSorted()
                            && !pkg.getTypeStringPool().getHeaderBlock().isSorted(), "stale sorted flags");
                }
                if (shared) {
                    check(reloaded.containsFile(PATH), "shared XML deleted");
                    try (java.io.InputStream input = reloaded.getInputSource(PATH).openStream()) {
                        for (byte expected : MARKER) check(input.read() == (expected & 255), "shared XML changed");
                        check(input.read() == -1, "shared XML grew");
                    }
                }
                for (String locale : packages == 0 ? new String[]{"fr"} : new String[]{"", "fr"}) {
                    TypeBlock type = pkg.getSpecTypePair(1).getTypeBlock(locale);
                    Entry entry = type.getEntry((short) 0);
                    check(entry.getResourceId() == 0x7f010000 && "label".equals(entry.getName()), "label ID/name");
                    check((locale.isEmpty() ? "hello" : "bonjour").equals(entry.getValueAsString()), "label value");
                    check("caf\u00e9".equals(type.getEntry((short) 1).getValueAsString()), "common value");
                    if (locale.isEmpty()) {
                        Entry title = type.getEntry((short) 2);
                        check("<b>Title</b>".equals(title.getResValue().getDataAsPoolString().getXml()),
                                "base style changed");
                    }
                    if (shared) {
                        Entry other = pkg.getSpecTypePair(2).getTypeBlock(locale).getEntry((short) 1);
                        check(PATH.equals(other.getValueAsString()), "unrelated XML resource changed");
                    }
                }
            }
            System.out.println("PASS fast=" + fast + " basePackages=" + packages + " sharedXml=" + shared);
        } finally {
            if (!apk.delete()) throw new AssertionError("cannot delete " + apk);
        }
    }

    public static void main(String[] args) throws Exception {
        scenario(false, 1, false);
        scenario(true, 1, false);
        scenario(true, 0, false);
        scenario(true, 2, false);
        scenario(true, 1, true);
        scenario(false, 1, true);
    }
}
