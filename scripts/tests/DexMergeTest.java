import com.reandroid.apk.ApkModule;
import com.reandroid.apk.DexFileInputSource;
import com.reandroid.archive.*;
import com.reandroid.archive.io.ArchiveFileEntrySource;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

/** Host regression for DEX alias policy and archive-backed raw copies. */
public final class DexMergeTest {
    private static final int STORED = ZipEntry.STORED, DEFLATED = ZipEntry.DEFLATED;

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("dex-merge-").toFile();
        try {
            mixedSequential(dir);
            wrapperMethods(dir);
            gapsAndEmpty(dir);
            System.out.println("PASS all DEX merge checks");
        } finally {
            for (File file : Objects.requireNonNull(dir.listFiles())) {
                if (!file.delete()) throw new IOException("Cannot delete " + file);
            }
            if (!dir.delete()) throw new IOException("Cannot delete " + dir);
        }
    }

    private static void mixedSequential(File dir) throws Exception {
        File baseFile = fixture(dir, "base", new String[]{"classes.dex"}, new int[]{STORED});
        File firstFile = fixture(dir, "first", new String[]{"classes.dex", "classes2.dex", "classes3.dex"},
                new int[]{STORED, DEFLATED, STORED});
        File secondFile = fixture(dir, "second", new String[]{"classes.dex", "classes2.dex", "classes5.dex"},
                new int[]{DEFLATED, STORED, DEFLATED});
        byte[] baseBytes = Files.readAllBytes(baseFile.toPath());
        byte[] firstBytes = Files.readAllBytes(firstFile.toPath());
        byte[] secondBytes = Files.readAllBytes(secondFile.toPath());
        try (ApkModule base = guarded(baseFile); ApkModule first = guarded(firstFile);
             ApkModule second = guarded(secondFile)) {
            String firstPolicy = first.getUncompressedFiles().toJson().toString();
            String secondPolicy = second.getUncompressedFiles().toJson().toString();
            base.merge(first);
            check(firstPolicy.equals(first.getUncompressedFiles().toJson().toString()), "first policy changed");
            // First final classes2/classes3 aliases overlap incoming original aliases.
            checkPolicy(base, new String[]{"classes.dex", "classes2.dex", "classes3.dex", "classes4.dex"},
                    new int[]{STORED, STORED, DEFLATED, STORED});
            File intermediate = new File(dir, "intermediate.apk");
            base.writeApk(intermediate);
            base.merge(second);
            check(secondPolicy.equals(second.getUncompressedFiles().toJson().toString()), "second policy changed");
            // Second original classes2 must not clear the first merge's stored policy.
            // Original classes5 must not mark the renamed deflated classes5 as stored.
            String[] names = {"classes.dex", "classes2.dex", "classes3.dex", "classes4.dex",
                    "classes5.dex", "classes6.dex", "classes7.dex"};
            int[] methods = {STORED, STORED, DEFLATED, STORED, DEFLATED, STORED, DEFLATED};
            checkPolicy(base, names, methods);
            File output = new File(dir, "merged.apk");
            base.writeApk(output);
            File[] originals = {baseFile, firstFile, firstFile, firstFile, secondFile, secondFile, secondFile};
            String[] originalNames = {"classes.dex", "classes.dex", "classes2.dex", "classes3.dex",
                    "classes.dex", "classes2.dex", "classes5.dex"};
            for (int i = 0; i < names.length; i++) {
                compareEntry(originals[i], originalNames[i], output, names[i], methods[i]);
            }
            check(Arrays.equals(baseBytes, Files.readAllBytes(baseFile.toPath())), "base archive changed");
            check(Arrays.equals(firstBytes, Files.readAllBytes(firstFile.toPath())), "first archive changed");
            check(Arrays.equals(secondBytes, Files.readAllBytes(secondFile.toPath())), "second archive changed");
        }
        System.out.println("PASS mixed methods, sequential alias collisions, unchanged source bytes, guarded raw copies");
    }

    private static void wrapperMethods(File dir) throws Exception {
        byte[][] payloads = {{1, 2, 3, 4}, {9, 8, 7, 6, 5}};
        String[] originals = {"classes.dex", "classes2.dex"};
        String[] renamed = {"classes2.dex", "classes3.dex"};
        int[] methods = {STORED, DEFLATED};
        ZipEntryMap entries = new ZipEntryMap();
        for (int i = 0; i < methods.length; i++) {
            ByteInputSource wrapped = new ByteInputSource(payloads[i], originals[i]);
            wrapped.setMethod(methods[1 - i]);
            DexFileInputSource wrapper = new DexFileInputSource(originals[i], wrapped);
            wrapper.setMethod(methods[i]);
            entries.add(wrapper);
        }
        try (ApkModule incoming = new ApkModule("wrappers", entries);
             ApkModule output = new ApkModule("output", new ZipEntryMap())) {
            ByteInputSource base = new ByteInputSource(new byte[]{0}, "classes.dex");
            base.setMethod(DEFLATED);
            output.getZipEntryMap().add(base);
            String policy = incoming.getUncompressedFiles().toJson().toString();
            output.merge(incoming);
            check(policy.equals(incoming.getUncompressedFiles().toJson().toString()), "wrapper policy changed");
            checkPolicy(output, renamed, methods);
            File result = new File(dir, "wrappers.apk");
            output.writeApk(result);
            checkPolicy(output, renamed, methods);
            try (ZipFile zip = new ZipFile(result)) {
                for (int i = 0; i < methods.length; i++) {
                    ZipEntry entry = zip.getEntry(renamed[i]);
                    check(entry != null && entry.getMethod() == methods[i], "written wrapper method");
                    try (InputStream input = zip.getInputStream(entry)) {
                        check(Arrays.equals(payloads[i], readAll(input)), "written wrapper payload");
                    }
                    DexFileInputSource original = (DexFileInputSource) entries.getInputSource(originals[i]);
                    check(original.getMethod() == methods[i], "incoming wrapper method changed");
                    check(original.getInputSource().getMethod() == methods[1 - i], "wrapped method changed");
                }
            }
        }
        System.out.println("PASS differing wrapper methods, final policy, written methods/payloads, incoming policy retained");
    }

    private static void gapsAndEmpty(File dir) throws Exception {
        CountingModule output = new CountingModule();
        ZipEntryMap resources = new ZipEntryMap();
        resources.add(new ByteInputSource(new byte[]{42}, "assets/resource.txt"));
        try (ApkModule incoming = new ApkModule("resources", resources)) {
            output.merge(incoming);
            check(output.scans == 0, "resource-only merge scanned output DEX");
            check(output.getZipEntryMap().getInputSource("assets/resource.txt") != null, "resource not merged");
        }
        File dex = fixture(dir, "single", new String[]{"classes.dex"}, new int[]{DEFLATED});
        try (ApkModule incoming = guarded(dex)) {
            output.merge(incoming);
            checkPolicy(output, new String[]{"classes.dex"}, new int[]{DEFLATED});
            // Insert a gap after the first merge: numbering must read current output state.
            ByteInputSource ninth = new ByteInputSource(new byte[]{9}, "classes9.dex");
            ninth.setMethod(STORED);
            output.getZipEntryMap().add(ninth);
            output.getUncompressedFiles().addPath(ninth);
            output.merge(incoming);
            checkPolicy(output, new String[]{"classes.dex", "classes9.dex", "classes10.dex"},
                    new int[]{DEFLATED, STORED, DEFLATED});
            check(output.listDexFiles().size() == 3, "gap was filled or DEX overwritten");
            File result = new File(dir, "gaps.apk");
            output.writeApk(result);
            compareEntry(dex, "classes.dex", result, "classes10.dex", DEFLATED);
        }
        CountingModule populated = new CountingModule();
        populated.getZipEntryMap().add(new ByteInputSource(new byte[]{0}, "classes.dex"));
        try (ApkModule resourcesOnly = new ApkModule("empty", new ZipEntryMap())) {
            populated.merge(resourcesOnly);
            check(populated.scans == 0, "empty incoming scanned populated output");
        }
        System.out.println("PASS empty output naming, numbering gaps without cache, resource-only early return");
    }

    private static File fixture(File dir, String id, String[] names, int[] methods) throws IOException {
        File file = new File(dir, id + ".apk");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            zip.setLevel(Deflater.BEST_SPEED);
            for (int i = 0; i < names.length; i++) {
                byte[] data = new byte[96 * 1024 + i];
                new Random(id.hashCode() + i).nextBytes(data);
                for (int j = 512; j < data.length; j++) data[j] = data[j % 512];
                ZipEntry entry = new ZipEntry(names[i]);
                entry.setMethod(methods[i]);
                if (methods[i] == STORED) {
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    entry.setSize(data.length);
                    entry.setCrc(crc.getValue());
                }
                zip.putNextEntry(entry);
                zip.write(data);
                zip.closeEntry();
            }
        }
        return file;
    }

    private static ApkModule guarded(File file) throws IOException {
        ArchiveFile archive = new ArchiveFile(file);
        ZipEntryMap entries = new ZipEntryMap();
        for (InputSource source : archive.getInputSources()) {
            ArchiveFileEntrySource original = (ArchiveFileEntrySource) source;
            entries.add(new ArchiveFileEntrySource(original.getZipSource(), original.getArchiveEntry()) {
                @Override public InputStream openStream() { throw new AssertionError("DEX inflated: " + getAlias()); }
                @Override public long write(OutputStream out) { throw new AssertionError("DEX recompressed: " + getAlias()); }
            });
        }
        ApkModule module = new ApkModule(file.getName(), entries);
        module.setCloseable(archive);
        return module;
    }

    private static void checkPolicy(ApkModule module, String[] names, int[] methods) {
        for (int i = 0; i < names.length; i++) {
            InputSource source = module.getZipEntryMap().getInputSource(names[i]);
            check(source != null && source.getMethod() == methods[i], "method before write: " + names[i]);
            check(module.getUncompressedFiles().containsPath(names[i]) == (methods[i] == STORED),
                    "final alias policy: " + names[i]);
        }
    }

    private static void compareEntry(File source, String oldName, File output, String newName, int method)
            throws IOException {
        try (ZipFile before = new ZipFile(source); ZipFile after = new ZipFile(output)) {
            ZipEntry a = before.getEntry(oldName), b = after.getEntry(newName);
            check(b != null && b.getMethod() == method, "written method: " + newName);
            check(a.getCrc() == b.getCrc() && a.getSize() == b.getSize(), "metadata: " + newName);
            try (InputStream x = before.getInputStream(a); InputStream y = after.getInputStream(b)) {
                check(Arrays.equals(readAll(x), readAll(y)), "payload: " + newName);
            }
        }
        check(Arrays.equals(raw(source, oldName), raw(output, newName)), "raw data changed: " + newName);
    }

    private static byte[] raw(File file, String name) throws IOException {
        try (ArchiveFile archive = new ArchiveFile(file); RandomAccessFile input = new RandomAccessFile(file, "r")) {
            Iterator<ArchiveEntry> entries = archive.getFiles();
            while (entries.hasNext()) {
                ArchiveEntry entry = entries.next();
                if (name.equals(entry.getName())) {
                    byte[] data = new byte[(int) entry.getDataSize()];
                    input.seek(entry.getFileOffset());
                    input.readFully(data);
                    return data;
                }
            }
        }
        throw new AssertionError("Missing " + name);
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) out.write(buffer, 0, count);
        return out.toByteArray();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class CountingModule extends ApkModule {
        int scans;
        CountingModule() { super("output", new ZipEntryMap()); }
        @Override public List<DexFileInputSource> listDexFiles() {
            scans++;
            return super.listDexFiles();
        }
    }
}
