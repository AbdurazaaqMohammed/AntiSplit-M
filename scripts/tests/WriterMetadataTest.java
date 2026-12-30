import com.reandroid.apk.UncompressedFiles;
import com.reandroid.archive.*;
import com.reandroid.utils.StringsUtil;
import java.io.File;
import java.util.Arrays;
import java.util.zip.ZipEntry;

/** Host regression for APK entry order and compression policy. */
public final class WriterMetadataTest {
    public static void main(String[] args) {
        entryOrder();
        pathParts();
        aliases();
        compression();
        System.out.println("PASS all writer metadata checks");
    }

    private static void pathParts() {
        for (String path : new String[]{null, "", "/", "//", "a", "a//", "//a", "//a///b/", "A/b/\u4e2d/\ud83d\ude03"}) {
            for (boolean skip : new boolean[]{true, false}) {
                String[] expected = StringsUtil.split(path, new char[]{'/'}, skip);
                if (!Arrays.equals(expected, StringsUtil.split(path, '/', skip))) {
                    throw new AssertionError("path parts: " + path);
                }
            }
        }
        String plain = "assets/icon.png";
        if (StringsUtil.toLowercase(plain) != plain
                || !"a/\u00c9/icon.png".equals(StringsUtil.toLowercase("A/\u00c9/Icon.PNG"))) {
            throw new AssertionError("ASCII case folding");
        }
        System.out.println("PASS path segments, empty and repeated separators, ASCII case folding");
    }

    private static void aliases() {
        InputSource file = source("assets\\images\\icon.png");
        InputSource lib = source("lib/arm64-v8a/libdemo.so");
        if (!"assets/images/icon.png".equals(file.getAlias())
                || !"assets/.icon".equals(ArchiveUtil.sanitizePath("../assets/.icon"))
                || !".hidden".equals(ArchiveUtil.sanitizePath("/.hidden"))
                || ArchiveUtil.sanitizePath("..") != null) {
            throw new AssertionError("path normalization");
        }
        ZipEntryMap entries = new ZipEntryMap();
        entries.add(file);
        entries.add(lib);
        entries.autoSortApkFiles();
        order(entries, lib, file);
        file.setAlias("AndroidManifest.xml");
        entries.autoSortApkFiles();
        order(entries, file, lib);
        System.out.println("PASS normalized archive names and updated alias order after renaming");
    }

    private static void entryOrder() {
        ZipEntryMap entries = new ZipEntryMap();
        InputSource ten = source("classes10.dex");
        InputSource two = source("classes2.dex");
        InputSource manifest = source("AndroidManifest.xml");
        entries.add(ten);
        entries.add(two);
        entries.add(manifest);
        entries.autoSortApkFiles();
        order(entries, manifest, two, ten);

        manifest.setSort(9);
        order(entries, two, ten, manifest);
        InputSource asset = source("assets/a");
        asset.setSort(0);
        entries.add(asset);
        order(entries, asset, two, ten, manifest);
        // Equal indexes retain the current order, not alias order.
        two.setSort(0);
        order(entries, asset, two, ten, manifest);
        System.out.println("PASS APK order, late sort changes, additions and ties");
    }

    private static void order(ZipEntryMap entries, InputSource... expected) {
        InputSource[] actual = entries.toArray(true);
        if (!Arrays.equals(expected, actual)) {
            throw new AssertionError("Expected " + Arrays.toString(expected) + ", got " + Arrays.toString(actual));
        }
    }

    private static void compression() {
        UncompressedFiles policy = new UncompressedFiles();
        policy.addPath(" ///assets" + File.separator + "one ");
        policy.addPath("assets/two");
        policy.setResRawDir("res/raw/");
        policy.addExtension(".png");
        policy.addExtension("mp3");
        InputSource alias = source("old/one");
        alias.setAlias("assets/one");
        InputSource original = source(" //assets" + File.separator + "two ");
        original.setAlias("new/two");
        InputSource raw = source("res/raw/data");
        InputSource image = source("assets/icon.png");
        InputSource audio = source("music/song.mp3");
        audio.setAlias("music/song.bin");
        InputSource miss = source("res/rawish/icon.png.txt");
        miss.setMethod(ZipEntry.STORED);
        ZipEntryMap entries = new ZipEntryMap();
        entries.addAll(new InputSource[]{alias, original, raw, image, audio, miss});
        policy.apply(entries);
        methods(ZipEntry.STORED, alias, original, raw, image, audio);
        methods(ZipEntry.DEFLATED, miss);

        policy.clearPaths();
        policy.apply(entries);
        methods(ZipEntry.DEFLATED, alias, original);
        methods(ZipEntry.STORED, raw, image, audio);
        policy.clearExtensions();
        policy.setResRawDir(null);
        policy.apply(entries);
        methods(ZipEntry.DEFLATED, entries.toArray());
        System.out.println("PASS normalized paths, aliases, original names, raw directory, extensions and clearing");
    }

    private static InputSource source(String name) {
        return new ByteInputSource(new byte[0], name);
    }

    private static void methods(int expected, InputSource... sources) {
        for (InputSource source : sources) {
            if (source.getMethod() != expected) {
                throw new AssertionError(source.getAlias() + ": expected method " + expected + ", got " + source.getMethod());
            }
        }
    }
}
