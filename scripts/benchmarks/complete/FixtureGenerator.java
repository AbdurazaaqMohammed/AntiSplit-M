import com.reandroid.arsc.chunk.*;
import com.reandroid.arsc.value.Entry;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

/** Host only. Uses the existing compiled, vendored ARSC implementation. */
public final class FixtureGenerator {
    static final String PKG = "dev.antisplit.completefixture";
    static byte[] read(ZipFile z, String name) throws IOException {
        ZipEntry e = z.getEntry(name);
        if (e == null) throw new IOException("Missing " + name);
        try (InputStream in = z.getInputStream(e); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[32768]; int n;
            while ((n = in.read(b)) != -1) out.write(b, 0, n);
            return out.toByteArray();
        }
    }
    static byte[] table(boolean split) {
        TableBlock t = new TableBlock();
        t.getStringPool().setUtf8(!split);
        PackageBlock p = t.newPackage(127, PKG);
        p.getOrCreateSpecTypePair(1, "string");
        for (String locale : split ? new String[]{"fr"} : new String[]{"", "en"}) {
            TypeBlock type = p.getOrCreateTypeBlock((byte)1, locale);
            for (int i = 0; i <= 3000; i++) {
                // Keep matching IDs, but give the split fewer shared-value references.
                if (split && i >= 2000 && i < 3000) continue;
                Entry e = type.getOrCreateEntry(i);
                e.setValueAsString(i == 3000 ? "marker-" + (locale.isEmpty() ? "default" : locale)
                        : (split ? "fr-value-" : "shared-value-") + (i % 1000) + " café 中文");
                e.setName(i == 3000 ? "locale_marker" : "item_" + i);
            }
        }
        t.refresh();
        byte[] serialized = t.getBytes();
        TableBlock loaded = new TableBlock();
        try (com.reandroid.arsc.io.BlockReader reader = new com.reandroid.arsc.io.BlockReader(serialized)) {
            loaded.readBytes(reader);
        } catch (IOException failure) { throw new IllegalStateException("Fixture round trip failed", failure); }
        PackageBlock copy = loaded.getPackageArray().getPackageBlockById(127);
        for (String locale : split ? new String[]{"fr"} : new String[]{"", "en"}) {
            TypeBlock type = copy.getSpecTypePair(1).getTypeBlock(locale);
            if (type == null) throw new AssertionError("Missing fixture configuration " + locale);
            for (int i = 0; i <= 3000; i++) {
                if (split && i >= 2000 && i < 3000) continue;
                Entry e = type.getEntry((short) i);
                String name = i == 3000 ? "locale_marker" : "item_" + i;
                String value = i == 3000 ? "marker-" + (locale.isEmpty() ? "default" : locale)
                        : (split ? "fr-value-" : "shared-value-") + (i % 1000) + " café 中文";
                if (e == null || !name.equals(e.getName()) || !value.equals(e.getValueAsString()))
                    throw new AssertionError("Fixture resource " + locale + ":" + i);
            }
        }
        return serialized;
    }
    static void entry(ZipOutputStream out, String name, byte[] bytes, int method) throws IOException {
        ZipEntry e = new ZipEntry(name); e.setTime(0); e.setMethod(method);
        if (method == ZipEntry.STORED) {
            CRC32 crc = new CRC32(); crc.update(bytes);
            e.setSize(bytes.length); e.setCompressedSize(bytes.length); e.setCrc(crc.getValue());
        }
        out.putNextEntry(e); out.write(bytes); out.closeEntry();
    }
    static byte[] apk(byte[] manifest, byte[] table, byte[] dex, byte[] nativeBytes) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            entry(z, "AndroidManifest.xml", manifest, ZipEntry.DEFLATED);
            entry(z, "resources.arsc", table, ZipEntry.STORED);
            if (dex != null) entry(z, "classes.dex", dex, ZipEntry.STORED);
            if (nativeBytes != null) entry(z, "lib/x86_64/libbenchmark.so", nativeBytes, ZipEntry.DEFLATED);
        }
        return b.toByteArray();
    }
    static String hash(byte[] b) throws Exception {
        StringBuilder s = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x & 255));
        return s.toString();
    }
    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[3]); Files.createDirectories(dir);
        byte[] dex, bm, sm;
        try (ZipFile z = new ZipFile(args[2])) { dex = read(z, "classes.dex"); }
        try (ZipFile z = new ZipFile(args[0])) { bm = read(z, "AndroidManifest.xml"); }
        try (ZipFile z = new ZipFile(args[1])) { sm = read(z, "AndroidManifest.xml"); }
        byte[] nativeBytes = new byte[8 * 1024 * 1024];
        new Random(0x4153504cL).nextBytes(nativeBytes);
        for (int i = 0; i < nativeBytes.length; i++) if (i % 4096 < 3072) nativeBytes[i] = (byte)(i % 251);
        byte[] base = apk(bm, table(false), dex, null), split = apk(sm, table(true), null, nativeBytes);
        Files.write(dir.resolve("base.apk"), base); Files.write(dir.resolve("config.fr.apk"), split);
        Files.write(dir.resolve("fixed.dex"), dex);
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(dir.resolve("fixture.apks")))) {
            entry(z, "base.apk", base, ZipEntry.DEFLATED); entry(z, "config.fr.apk", split, ZipEntry.DEFLATED);
        }
        try (ZipFile z = new ZipFile(dir.resolve("base.apk").toFile())) {
            if (z.getEntry("classes.dex").getMethod() != ZipEntry.STORED) throw new AssertionError("DEX method");
        }
        try (ZipFile z = new ZipFile(dir.resolve("config.fr.apk").toFile())) {
            if (z.getEntry("lib/x86_64/libbenchmark.so").getMethod() != ZipEntry.DEFLATED) throw new AssertionError("native method");
        }
        for (String name : new String[]{"fixed.dex", "base.apk", "config.fr.apk", "fixture.apks"})
            System.out.println(name + " sha256=" + hash(Files.readAllBytes(dir.resolve(name))));
        System.out.println("Synthetic native payload is not executable. Copied DEX does not imply installability.");
    }
}
