import com.reandroid.arsc.io.BlockReader;
import com.reandroid.common.FileChannelInputStream;
import java.io.*;
import com.reandroid.archive.ArchiveFile;
import com.reandroid.archive.io.ArchiveEntrySource;
import com.reandroid.archive.io.OwnedInflaterInputStream;
import com.reandroid.apk.ApkModule;
import com.reandroid.arsc.chunk.TableBlock;
import java.util.Arrays;
import java.util.zip.*;

/** Run with -Xmx24m: growing a byte array and cloning it cannot fit. */
public final class ResourceReadTest {
    public static void main(String[] args) throws Exception {
        ResourceInflationChecks.run();
        File file = File.createTempFile("resources", ".arsc");
        int length = 14 * 1024 * 1024;
        try {
            try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
                out.seek(length - 1);
                out.write(27);
            }
            try (FileChannelInputStream in = new FileChannelInputStream(file);
                 BlockReader reader = new BlockReader(in)) {
                if (reader.length() != length || reader.getBuffer()[length - 1] != 27)
                    throw new AssertionError("incomplete resource table");
            }
            System.out.println("PASS 14 MiB stored table, heap limit=" + Runtime.getRuntime().maxMemory());
            InputStream shortReads = new ByteArrayInputStream(new byte[]{1,2,3}) {
                @Override public int read(byte[] b, int off, int len) {
                    return super.read(b, off, Math.min(1, len));
                }
            };
            if (new BlockReader(shortReads, 3).getBuffer()[2] != 3) throw new AssertionError();
            try {
                new BlockReader(shortReads, 1);
                throw new AssertionError("missing EOF");
            } catch (EOFException expected) { }
            try (FileChannelInputStream in = new FileChannelInputStream(file, Integer.MAX_VALUE, 8192)) {
                new BlockReader(in);
                throw new AssertionError("missing bounds check");
            } catch (EOFException expected) { }
            System.out.println("PASS partial reads, premature EOF and oversized slice");
        } finally { file.delete(); }
    }
}

final class ResourceInflationChecks {
    private static int checks;
    private interface Action { void run() throws Exception; }

    static void run() throws Exception {
        byte[] payload = {1, 2, 3, 4};
        byte[] compressed = compress(payload);
        check(Arrays.equals(read(compressed, 4), payload), "exact inflation");
        check(read(compress(new byte[0]), 0).length == 0, "empty inflation");
        problem(() -> read(compressed, 5), "Truncated", "early EOF");
        problem(() -> read(compressed, 3), "exceeds declared", "overrun");
        problem(() -> read(Arrays.copyOf(compressed, compressed.length - 1), 4),
                null, "missing deflate terminator");
        problem(() -> read(new byte[]{7, 7, 7}, 4), null, "invalid deflate");
        problem(() -> OwnedInflaterInputStream.checkedTableLength(Long.MAX_VALUE),
                "safe heap budget", "oversized metadata");
        problem(() -> OwnedInflaterInputStream.checkedTableLength(-1),
                "safe heap budget", "negative metadata");
        TrackingInput rejected = new TrackingInput(compressed);
        problem(() -> OwnedInflaterInputStream.readTable(rejected, Long.MAX_VALUE),
                "smaller APK", "actionable budget rejection");
        check(rejected.closed, "rejected allocation closes input");
        TrackingInput failed = new TrackingInput(compressed);
        problem(() -> OwnedInflaterInputStream.readTable(OwnedInflaterInputStream.open(failed), 2),
                "exceeds declared", "failed read closes inflater stream");
        check(failed.closed, "failure closes compressed source");
        TrackingInput success = new TrackingInput(compressed);
        OwnedInflaterInputStream owned = OwnedInflaterInputStream.open(success);
        OwnedInflaterInputStream.readTable(owned, 4);
        owned.close();
        check(success.closed, "successful close and repeated close");
        TrackingInput closeFailure = new TrackingInput(compressed) {
            public void close() throws IOException { super.close(); throw new IOException("close failure"); }
        };
        OwnedInflaterInputStream brokenClose = OwnedInflaterInputStream.open(closeFailure);
        problem(brokenClose::close, "close failure", "close failure propagated");
        brokenClose.close();
        File zip = File.createTempFile("resource-read-", ".zip");
        try {
            module(zip, ZipEntry.DEFLATED);
            module(zip, ZipEntry.STORED);
            // Generate in chunks. Do not retain an uncompressed fixture copy.
            final int size = 5 * 1024 * 1024;
            try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
                out.putNextEntry(new ZipEntry("resources.arsc"));
                byte[] chunk = new byte[8192];
                Arrays.fill(chunk, (byte) 37);
                for (int n = 0; n < size; n += chunk.length) out.write(chunk);
                out.closeEntry();
            }
            try (ArchiveFile archive = new ArchiveFile(zip)) {
                ArchiveEntrySource<?> source = (ArchiveEntrySource<?>) archive.getEntrySource("resources.arsc");
                byte[] bytes = OwnedInflaterInputStream.readTable(source.openStream(), source.getArchiveEntry().getSize());
                try (BlockReader reader = new BlockReader(bytes)) {
                    check(reader.getBuffer() == bytes, "BlockReader uses exact array without cloning");
                    check(bytes.length == size && bytes[0] == 37 && bytes[size - 1] == 37,
                            "5 MiB inflation under 24 MiB heap");
                }
                source.getArchiveEntry().setSize(Long.MAX_VALUE);
                ApkModule module = new ApkModule(archive.createZipEntryMap());
                problem(() -> load(module), "safe heap budget", "module rejects forged size before inflation");
            }
        } finally {
            java.nio.file.Files.deleteIfExists(zip.toPath());
        }
        System.out.println("PASS: " + checks + " inflation checks; max heap=" + Runtime.getRuntime().maxMemory());
    }

    private static void load(ApkModule module) throws Exception {
        java.lang.reflect.Method method = ApkModule.class.getDeclaredMethod("loadTableBlock");
        method.setAccessible(true);
        try { method.invoke(module); }
        catch (java.lang.reflect.InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw (Error) cause;
        }
    }
    private static void module(File zip, int method) throws Exception {
        TableBlock fixture = new TableBlock();
        fixture.refresh();
        byte[] table = fixture.getBytes();
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            ZipEntry entry = new ZipEntry("resources.arsc");
            entry.setMethod(method);
            if (method == ZipEntry.STORED) {
                entry.setSize(table.length);
                CRC32 crc = new CRC32();
                crc.update(table);
                entry.setCrc(crc.getValue());
            }
            out.putNextEntry(entry);
            out.write(table);
            out.closeEntry();
        }
        try (ArchiveFile archive = new ArchiveFile(zip)) {
            ApkModule module = new ApkModule(archive.createZipEntryMap());
            load(module);
            check(true, "module table parse method=" + method);
            File rewritten = File.createTempFile("table-output", ".apk");
            try {
                module.writeApk(rewritten);
                try (ArchiveFile result = new ArchiveFile(rewritten)) {
                    com.reandroid.archive.ArchiveEntry entry = result.getFiles().next();
                    check("resources.arsc".equals(entry.getName()) && entry.getMethod() == ZipEntry.STORED
                            && entry.getFileOffset() % 4 == 0, "Android 11 resource table layout, input method=" + method);
                }
            } finally { rewritten.delete(); }
            try (InputStream input = archive.openInputStream(archive.iterator().next())) {
                check(input.read() == (table[0] & 255), "Archive inflater method=" + method);
            }
            if (method == ZipEntry.DEFLATED) {
                ArchiveEntrySource<?> source = (ArchiveEntrySource<?>) archive.getEntrySource("resources.arsc");
                source.getArchiveEntry().setSize(table.length + 1);
                problem(() -> load(new ApkModule(archive.createZipEntryMap())), "Truncated", "module verifies size");
                source.getArchiveEntry().setSize(table.length - 1);
                problem(() -> load(new ApkModule(archive.createZipEntryMap())), "exceeds declared", "module rejects overrun");
            }
        }
    }
    private static byte[] read(byte[] compressed, long size) throws IOException {
        return OwnedInflaterInputStream.readTable(
                OwnedInflaterInputStream.open(new ByteArrayInputStream(compressed)), size);
    }
    private static byte[] compress(byte[] bytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try {
            try (DeflaterOutputStream stream = new DeflaterOutputStream(out, deflater)) { stream.write(bytes); }
            return out.toByteArray();
        } finally { deflater.end(); }
    }
    private static class TrackingInput extends ByteArrayInputStream {
        boolean closed;
        TrackingInput(byte[] bytes) { super(bytes); }
        public void close() throws IOException { closed = true; super.close(); }
    }
    private static void problem(Action action, String text, String name) throws Exception {
        try { action.run(); } catch (IOException expected) {
            check(text == null || expected.getMessage().contains(text), name + ": " + expected);
            return;
        }
        throw new AssertionError(name + " did not fail");
    }
    private static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        checks++;
    }
}
