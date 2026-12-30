import com.abdurazaaqmohammed.utils.SplitArchive;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipOutputStream;

/** Host-only regression tests. No Android SDK or test framework is needed. */
public final class SplitArchiveTest {
    private static final long LARGE_SIZE = 96L * 1024 * 1024;
    private static Path root;
    private static int passed;

    public static void main(String[] args) throws Exception {
        root = Files.createTempDirectory("split-archive-test-");
        try {
            run("nested, uppercase, stored/deflated, same leaf, safe paths", SplitArchiveTest::entries);
            run("exact-path exclusions", SplitArchiveTest::exclusions);
            run("all excluded", SplitArchiveTest::allExcluded);
            run("2048 exclusions use one snapshot", SplitArchiveTest::countedExclusions);
            run("cancel removes incomplete module", SplitArchiveTest::cancelled);
            run("malformed stored CRC", () -> malformedCrc(ZipEntry.STORED));
            run("malformed deflated CRC", () -> malformedCrc(ZipEntry.DEFLATED));
            run("truncated end-of-central-directory", SplitArchiveTest::truncatedContainer);
            run("corrupt compressed payload removes partial module", SplitArchiveTest::corruptPayload);
            run("standalone APK", SplitArchiveTest::standalone);
            run("empty archive", SplitArchiveTest::emptyArchive);
            run("archive without APKs", SplitArchiveTest::noApks);
            run("empty APK and partial-file cleanup", SplitArchiveTest::emptyApk);
            run("2048 APK boundary and non-APK entries", SplitArchiveTest::entryLimitAccepted);
            run("2049 APKs rejected repeatedly", SplitArchiveTest::entryLimitRejected);
            run("exact duplicate APK names rejected", SplitArchiveTest::duplicateNames);
            run("96 MiB bounded streaming", SplitArchiveTest::large);
            System.out.println("PASS: " + passed + " tests; max heap="
                    + Runtime.getRuntime().maxMemory() + " bytes");
        } finally {
            // Delete only this test run's unique temporary directory.
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator)
                    Files.delete(path);
            }
        }
    }

    private static void entries() throws Exception {
        Path zip = archive("entries.zip", new String[]{"nested/base.apk", "other/base.apk",
                "UPPER.APK", "../escape.apk", "ignored.txt", "directory.apk/"},
                new int[]{ZipEntry.STORED, ZipEntry.DEFLATED, ZipEntry.DEFLATED,
                        ZipEntry.STORED, ZipEntry.DEFLATED, ZipEntry.STORED},
                new long[]{17, 31, 43, 59, 5, 0});
        Path output = output("entries-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            List<String> expected = Arrays.asList("nested/base.apk", "other/base.apk",
                    "UPPER.APK", "../escape.apk");
            check(archive.names().equals(expected), "entry names/order");
            archive.names().clear();
            check(archive.names().equals(expected), "names must be a defensive copy");
            archive.extract(output.toFile(), null);
        }
        checkFiles(output, 17, 31, 43, 59);
        check(!Files.exists(root.resolve("escape.apk")), "untrusted path escaped output");
    }

    private static Path exclusionsArchive(String name) throws Exception {
        return archive(name, new String[]{"first/base.apk", "second/base.apk", "third.APK"},
                new int[]{ZipEntry.STORED, ZipEntry.DEFLATED, ZipEntry.DEFLATED},
                new long[]{11, 23, 37});
    }

    private static void exclusions() throws Exception {
        Path zip = exclusionsArchive("exclusions.zip");
        Path output = output("exclusions-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            archive.extract(output.toFile(), Arrays.asList("first/base.apk", "base.apk", "missing.apk"));
        }
        checkFiles(output, 23, 37);
        Path none = output("empty-exclusions-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            archive.extract(none.toFile(), Collections.emptyList());
        }
        checkFiles(none, 11, 23, 37);
        List<String> mutable = new ArrayList<>(Arrays.asList("FIRST/base.apk", "second\\base.apk",
                "base.apk", "third.apk", null, "first/base.apk", "first/base.apk"));
        List<String> original = new ArrayList<>(mutable);
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            Path exact = output("mutable-exclusions-out");
            archive.extract(exact.toFile(), mutable);
            checkFiles(exact, 23, 37);
            check(mutable.equals(original), "exclusion input modified");
            mutable.clear();
            mutable.add("second/base.apk");
            Path changed = output("changed-exclusions-out");
            archive.extract(changed.toFile(), mutable);
            checkFiles(changed, 11, 37);
            check(mutable.equals(Collections.singletonList("second/base.apk")), "mutable input modified");
        }
    }

    private static final class CountingExclusions extends AbstractList<String> {
        private final List<String> names;
        int reads;
        int containsCalls;

        CountingExclusions(List<String> names) { this.names = new ArrayList<>(names); }
        @Override public int size() { return names.size(); }
        @Override public String get(int index) { reads++; return names.get(index); }
        @Override public boolean contains(Object name) {
            containsCalls++;
            return super.contains(name);
        }
    }

    private static void countedExclusions() throws Exception {
        Path zip = countedArchive("excluded-2048.zip", 2048);
        Path output = output("excluded-2048-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            List<String> original = archive.names();
            CountingExclusions excluded = new CountingExclusions(original);
            expectProblem(SplitArchive.Problem.NO_SELECTION,
                    () -> archive.extract(output.toFile(), excluded));
            checkFiles(output);
            System.out.println("  exclusions: contains=" + excluded.containsCalls + ", reads=" + excluded.reads);
            check(excluded.containsCalls == 0, "per-entry original list contains: " + excluded.containsCalls);
            check(excluded.reads == 2048, "exclusion list must be copied once: " + excluded.reads);
            check(excluded.names.equals(original), "counting exclusion input modified");
            check(archive.names().equals(original), "archive names modified");
        }
    }

    private static void allExcluded() throws Exception {
        Path zip = exclusionsArchive("all-excluded.zip");
        Path output = output("all-excluded-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            expectProblem(SplitArchive.Problem.NO_SELECTION,
                    () -> archive.extract(output.toFile(), archive.names()));
        }
        checkFiles(output);
    }

    private static void cancelled() throws Exception {
        Path zip = exclusionsArchive("cancel.zip");
        Path output = output("cancel-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            Thread.currentThread().interrupt();
            try {
                archive.extract(output.toFile(), null);
                throw new AssertionError("ignored interruption");
            } catch (java.io.InterruptedIOException expected) {
                check(Thread.currentThread().isInterrupted(), "lost cancellation signal");
            } finally {
                Thread.interrupted();
            }
            checkFiles(output);
            archive.extract(output.toFile(), null);
            checkFiles(output, 11, 23, 37);
        }
    }

    private static void malformedCrc(int method) throws Exception {
        Path zip = archive("bad-crc-" + method + ".zip", new String[]{"base.apk"},
                new int[]{method}, new long[]{4096});
        boolean patched = false;
        try (RandomAccessFile file = new RandomAccessFile(zip.toFile(), "rw")) {
            // Flip only the central-directory CRC. Keep compressed payloads valid.
            for (long position = 0; position + 20 <= file.length(); position++) {
                file.seek(position);
                if (file.readInt() == 0x504b0102) {
                    file.seek(position + 16);
                    int value = file.read();
                    file.seek(position + 16);
                    file.write(value ^ 1);
                    patched = true;
                    break;
                }
            }
        }
        check(patched, "central directory not found");
        Path output = output("bad-crc-" + method + "-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            try {
                archive.extract(output.toFile(), null);
                throw new AssertionError("malformed CRC accepted");
            } catch (ZipException expected) {
                checkFiles(output);
            }
        }
    }

    private static void truncatedContainer() throws Exception {
        Path zip = archive("truncated-container.zip", new String[]{"base.apk"},
                new int[]{ZipEntry.DEFLATED}, new long[]{4096});
        try (RandomAccessFile file = new RandomAccessFile(zip.toFile(), "rw")) {
            // This builder writes no ZIP comment. Remove half of the final EOCD record.
            long end = file.length() - 22;
            file.seek(end);
            check(file.readInt() == 0x504b0506, "expected terminal EOCD");
            file.seek(end + 20);
            check(readU16(file) == 0, "unexpected ZIP comment");
            file.setLength(end + 11);
        }
        try (SplitArchive ignored = new SplitArchive(zip.toFile())) {
            throw new AssertionError("truncated container accepted");
        } catch (IOException expected) { /* Constructor must reject missing EOCD bytes. */ }
    }

    private static int readU16(RandomAccessFile file) throws IOException {
        return file.readUnsignedByte() | (file.readUnsignedByte() << 8);
    }

    private static long readU32(RandomAccessFile file) throws IOException {
        return (long) readU16(file) | ((long) readU16(file) << 16);
    }

    private static void corruptPayload() throws Exception {
        Path zip = archive("corrupt-payload.zip", new String[]{"first.apk", "broken.apk"},
                new int[]{ZipEntry.STORED, ZipEntry.DEFLATED}, new long[]{17, 4096});
        try (RandomAccessFile file = new RandomAccessFile(zip.toFile(), "rw")) {
            long end = file.length() - 22;
            file.seek(end);
            check(file.readInt() == 0x504b0506, "expected EOCD for payload fixture");
            file.seek(end + 16);
            long central = readU32(file);
            long record = central;
            for (int index = 0; index < 2; index++) {
                file.seek(record);
                check(file.readInt() == 0x504b0102, "expected central header");
                file.seek(record + 28);
                int nameLength = readU16(file), extraLength = readU16(file), commentLength = readU16(file);
                if (index == 0) { record += 46 + nameLength + extraLength + commentLength; continue; }
                file.seek(record + 10);
                check(readU16(file) == ZipEntry.DEFLATED, "expected compressed second entry");
                file.seek(record + 20);
                long compressedSize = readU32(file);
                file.seek(record + 42);
                long local = readU32(file);
                file.seek(record + 46);
                byte[] name = new byte[nameLength];
                file.readFully(name);
                check(new String(name, java.nio.charset.StandardCharsets.UTF_8).equals("broken.apk"), "wrong payload entry");
                file.seek(local);
                check(file.readInt() == 0x504b0304, "expected local header");
                file.seek(local + 26);
                int localNameLength = readU16(file), localExtraLength = readU16(file);
                long payload = local + 30 + localNameLength + localExtraLength;
                check(compressedSize > 0 && payload + compressedSize <= central, "invalid compressed payload bounds");
                file.seek(payload);
                int first = file.readUnsignedByte();
                file.seek(payload);
                // DEFLATE BTYPE=3 is reserved: force an invalid first block, not a random mutation.
                file.write((first & ~6) | 6);
            }
        }
        Path output = output("corrupt-payload-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            check(archive.names().equals(Arrays.asList("first.apk", "broken.apk")), "central directory changed");
            try {
                archive.extract(output.toFile(), null);
                throw new AssertionError("corrupt compressed payload accepted");
            } catch (IOException expected) {
                // Extraction is per module, not transactional: the completed first module remains.
                checkFiles(output, 17);
                check(!Files.exists(output.resolve("module_1.apk")), "partial corrupt module retained");
            }
        }
    }

    private static void standalone() throws Exception {
        Path zip = archive("standalone.apk", new String[]{"AndroidManifest.xml", "nested.apk"},
                new int[]{ZipEntry.DEFLATED, ZipEntry.STORED}, new long[]{17, 19});
        expectOpenProblem(zip, SplitArchive.Problem.SINGLE_APK);
    }

    private static void emptyArchive() throws Exception {
        Path zip = archive("empty.zip", new String[0], new int[0], new long[0]);
        expectOpenProblem(zip, SplitArchive.Problem.NO_APKS);
    }

    private static void noApks() throws Exception {
        Path zip = archive("no-apks.zip", new String[]{"readme.txt"},
                new int[]{ZipEntry.DEFLATED}, new long[]{9});
        expectOpenProblem(zip, SplitArchive.Problem.NO_APKS);
    }

    private static void emptyApk() throws Exception {
        Path zip = archive("empty-apk.zip", new String[]{"base.apk"},
                new int[]{ZipEntry.STORED}, new long[]{0});
        Path output = output("empty-apk-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            try {
                archive.extract(output.toFile(), null);
                throw new AssertionError("empty APK accepted");
            } catch (ZipException expected) {
                checkFiles(output);
            }
        }
    }

    private static void large() throws Exception {
        check(Runtime.getRuntime().maxMemory() <= 24L * 1024 * 1024,
                "run this suite with -Xmx24m");
        Path zip = archive("large.zip", new String[]{"nested/large.APK"},
                new int[]{ZipEntry.DEFLATED}, new long[]{LARGE_SIZE});
        Path output = output("large-out");
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            archive.extract(output.toFile(), null);
        }
        checkFiles(output, LARGE_SIZE);
        System.out.println("  streamed and verified " + LARGE_SIZE + " uncompressed bytes");
    }

    private static Path countedArchive(String name, int count) throws Exception {
        String[] names = new String[count + 3];
        int[] methods = new int[names.length];
        long[] sizes = new long[names.length];
        for (int i = 0; i < count; i++) {
            names[i] = "nested/module_" + i + ".apk";
            methods[i] = ZipEntry.STORED;
            sizes[i] = 1;
        }
        names[count] = "metadata.json";
        names[count + 1] = "notes.txt";
        names[count + 2] = "directory.apk/";
        Arrays.fill(methods, count, methods.length, ZipEntry.STORED);
        return archive(name, names, methods, sizes);
    }

    private static void entryLimitAccepted() throws Exception {
        Path zip = countedArchive("limit-2048.zip", 2048);
        try (SplitArchive archive = new SplitArchive(zip.toFile())) {
            List<String> names = archive.names();
            check(names.size() == 2048, "non-APK entries counted toward limit");
            for (int i = 0; i < names.size(); i++)
                check(names.get(i).equals("nested/module_" + i + ".apk"), "boundary entry order: " + i);
        }
    }

    private static void entryLimitRejected() throws Exception {
        Path zip = countedArchive("limit-2049.zip", 2049);
        for (int attempt = 0; attempt < 8; attempt++)
            expectOpenProblem(zip, SplitArchive.Problem.TOO_MANY);
        moveAndDelete(zip);
        // A bounded reopen/cleanup check, not a claim about descriptor counts.
        entryLimitAccepted();
    }

    private static void duplicateNames() throws Exception {
        Path zip = archive("duplicate.zip", new String[]{"same/a.apk", "same/b.apk"},
                new int[]{ZipEntry.STORED, ZipEntry.STORED}, new long[]{17, 31});
        byte[] second = "same/b.apk".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] first = "same/a.apk".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int local = 0, central = 0;
        try (RandomAccessFile file = new RandomAccessFile(zip.toFile(), "rw")) {
            // Patch only filename fields in the second local and central headers.
            for (long offset = 0; offset + 46 + second.length <= file.length(); offset++) {
                file.seek(offset);
                int signature = file.readInt();
                int header = signature == 0x504b0304 ? 30 : signature == 0x504b0102 ? 46 : 0;
                if (header == 0) continue;
                file.seek(offset + (header == 30 ? 26 : 28));
                int length = file.readUnsignedByte() | (file.readUnsignedByte() << 8);
                if (length != second.length) continue;
                byte[] name = new byte[length];
                file.seek(offset + header);
                file.readFully(name);
                if (!Arrays.equals(name, second)) continue;
                file.seek(offset + header);
                file.write(first);
                if (header == 30) local++; else central++;
            }
        }
        check(local == 1 && central == 1, "duplicate filename header patch count");
        // Read local records sequentially: ZipFile.getInputStream may look up
        // duplicate names instead of preserving the enumerated entry identity.
        try (java.util.zip.ZipInputStream verify = new java.util.zip.ZipInputStream(Files.newInputStream(zip))) {
            for (long size : new long[]{17, 31}) {
                ZipEntry entry = verify.getNextEntry();
                check(entry != null, "missing duplicate fixture entry");
                check(entry.getName().equals("same/a.apk"), "duplicate fixture name");
                CRC32 crc = new CRC32();
                long bytes = 0;
                int value;
                while ((value = verify.read()) != -1) { crc.update(value); bytes++; }
                verify.closeEntry();
                check(bytes == size && crc.getValue() == expectedCrc(size), "duplicate fixture payload");
            }
            check(verify.getNextEntry() == null, "extra duplicate fixture entry");
        }
        for (int attempt = 0; attempt < 8; attempt++) {
            try (SplitArchive ignored = new SplitArchive(zip.toFile())) {
                throw new AssertionError("duplicate APK names accepted");
            } catch (ZipException expected) { /* Exact duplicate names must fail at construction. */ }
        }
        moveAndDelete(zip);
        entryLimitAccepted();
    }

    private static void moveAndDelete(Path path) throws IOException {
        Path moved = path.resolveSibling(path.getFileName() + ".closed");
        Files.move(path, moved);
        Files.delete(moved);
        check(!Files.exists(path) && !Files.exists(moved), "failed-constructor fixture cleanup");
    }

    private static Path archive(String name, String[] names, int[] methods, long[] sizes)
            throws IOException {
        Path path = root.resolve(name);
        byte[] buffer = pattern();
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (int i = 0; i < names.length; i++) {
                ZipEntry entry = new ZipEntry(names[i]);
                entry.setMethod(methods[i]);
                if (methods[i] == ZipEntry.STORED) {
                    entry.setSize(sizes[i]);
                    entry.setCrc(expectedCrc(sizes[i]));
                }
                zip.putNextEntry(entry);
                long remaining = sizes[i];
                while (remaining > 0) {
                    int length = (int) Math.min(buffer.length, remaining);
                    zip.write(buffer, 0, length);
                    remaining -= length;
                }
                zip.closeEntry();
            }
        }
        return path;
    }

    private static byte[] pattern() {
        byte[] buffer = new byte[64 * 1024];
        for (int i = 0; i < buffer.length; i++) buffer[i] = (byte) (i * 31 + i / 251);
        return buffer;
    }

    private static long expectedCrc(long size) {
        CRC32 crc = new CRC32();
        byte[] buffer = pattern();
        while (size > 0) {
            int length = (int) Math.min(buffer.length, size);
            crc.update(buffer, 0, length);
            size -= length;
        }
        return crc.getValue();
    }

    private static void checkFiles(Path directory, long... sizes) throws IOException {
        try (Stream<Path> paths = Files.list(directory)) {
            check(paths.count() == sizes.length, "unexpected output file count: " + directory);
        }
        byte[] buffer = new byte[64 * 1024];
        for (int i = 0; i < sizes.length; i++) {
            Path path = directory.resolve("module_" + i + ".apk");
            check(Files.size(path) == sizes[i], "wrong output size: " + path);
            CRC32 actual = new CRC32();
            try (InputStream in = Files.newInputStream(path)) {
                int count;
                while ((count = in.read(buffer)) != -1) actual.update(buffer, 0, count);
            }
            check(actual.getValue() == expectedCrc(sizes[i]), "wrong output bytes: " + path);
        }
    }

    private static Path output(String name) throws IOException {
        return Files.createDirectory(root.resolve(name));
    }

    private static void expectOpenProblem(Path zip, SplitArchive.Problem problem) throws Exception {
        expectProblem(problem, () -> {
            try (SplitArchive ignored = new SplitArchive(zip.toFile())) {
                throw new AssertionError("archive unexpectedly accepted");
            }
        });
    }

    private static void expectProblem(SplitArchive.Problem problem, Checked action) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected " + problem);
        } catch (SplitArchive.Failure error) {
            check(error.problem == problem, "expected " + problem + ", got " + error.problem);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void run(String name, Checked test) throws Exception {
        test.run();
        passed++;
        System.out.println("PASS " + name);
    }

    private interface Checked { void run() throws Exception; }
}
