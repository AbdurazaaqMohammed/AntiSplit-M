package com.reandroid.archive.writer;

import com.reandroid.archive.*;
import com.reandroid.archive.block.*;
import com.reandroid.archive.io.*;
import java.io.*;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.*;

/** Host-only tests. Run with -Xmx32m; the large fixture expands to 48 MiB. */
public class NativeStoreTest {
    private static final String NAME = "lib/arm64-v8a/test.so";
    private static int checks;
    private static File dir;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    public static void main(String[] args) throws Exception {
        dir = Files.createTempDirectory("native-store-").toFile();
        try {
            for (boolean descriptor : new boolean[]{false, true}) {
                for (DataDescriptorFactory factory : new DataDescriptorFactory[]{
                        DataDescriptorFactory.NO_ACTION, DataDescriptorFactory.NONE,
                        DataDescriptorFactory.FOR_ALL, DataDescriptorFactory.FOR_STORED,
                        DataDescriptorFactory.FOR_DEFLATED}) {
                    conversion(descriptor, factory);
                }
            }
            failures();
            synthetic();
            fallbacks();
            large();
            System.out.println("PASS NativeStoreTest: " + checks + " checks");
        } finally {
            // Only files created in this test's private directory.
            for (File file : dir.listFiles()) Files.delete(file.toPath());
            Files.delete(dir.toPath());
        }
    }
    private static byte[] payload() {
        byte[] bytes = new byte[200123];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)(i * 17);
        return bytes;
    }
    private static File fixture(boolean dd) throws Exception {
        File file = new File(dir, "input.zip");
        ByteInputSource source = new ByteInputSource(payload(), NAME);
        ApkFileWriter writer = new ApkFileWriter(file, new InputSource[]{source});
        writer.setDataDescriptorFactory(dd ? DataDescriptorFactory.FOR_ALL : DataDescriptorFactory.NONE);
        writer.write();
        return file;
    }
    private static ArchiveFileEntrySource source(ArchiveFile archive) {
        return (ArchiveFileEntrySource)archive.getInputSources()[0];
    }
    private static void conversion(boolean dd, DataDescriptorFactory factory) throws Exception {
        File input = fixture(dd), output = new File(dir, "output.zip");
        try (ArchiveFile archive = new ArchiveFile(input)) {
            ArchiveFileEntrySource original = source(archive);
            long crc = original.getArchiveEntry().getCrc();
            long size = original.getArchiveEntry().getSize();
            InputSource renamed = new RenamedInputSource<>(NAME,
                    new RenamedInputSource<>("intermediate", original));
            renamed.setMethod(Archive.STORED);
            ApkFileWriter writer = new ApkFileWriter(output, new InputSource[]{renamed});
            writer.setDataDescriptorFactory(factory);
            FileOutputSource out = writer.buildOutputEntries()[0];
            out.makeBuffer(null, null); // Eligible sources must not touch the temporary buffer.
            out.writeApk(writer.getZipOutput(), writer.getZipAligner());
            LocalFileHeader header = out.getLocalFileHeader();
            check(header.getMethod() == Archive.STORED && header.getSize() == size &&
                    header.getCompressedSize() == size && header.getCrc() == crc, "metadata");
            check(header.getFileOffset() % 16384 == 0, "16 KiB alignment");
            boolean expected = factory == DataDescriptorFactory.FOR_ALL ||
                    factory == DataDescriptorFactory.FOR_STORED ||
                    factory == DataDescriptorFactory.NO_ACTION && dd;
            check(header.hasDataDescriptor() == expected, "descriptor factory sees STORED");
            check(original.getArchiveEntry().getMethod() == Archive.DEFLATED, "input header unchanged");
            writer.close();
            try (RandomAccessFile file = new RandomAccessFile(output, "r")) {
                file.seek(header.getFileOffset());
                byte[] actual = new byte[(int)size];
                file.readFully(actual);
                check(Arrays.equals(payload(), actual), "direct inflated bytes");
            }
            // Exercise central directory generation and public ZIP interoperability.
            ApkFileWriter full = new ApkFileWriter(output, new InputSource[]{renamed});
            full.setDataDescriptorFactory(factory);
            full.write();
            try (ZipFile zip = new ZipFile(output)) {
                ZipEntry entry = zip.getEntry(NAME);
                check(entry.getMethod() == Archive.STORED && entry.getSize() == size &&
                        entry.getCompressedSize() == size && entry.getCrc() == crc, "central metadata");
                check(Arrays.equals(payload(), read(zip.getInputStream(entry))), "zip bytes");
            }
        }
    }
    private static byte[] read(InputStream stream) throws IOException {
        try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[8192];
            int count;
            while ((count = input.read(bytes)) != -1) output.write(bytes, 0, count);
            return output.toByteArray();
        }
    }
    private static void failures() throws Exception {
        for (int mode = 0; mode < 8; mode++) {
            File input = fixture(false), output = new File(dir, "output.zip");
            try (ArchiveFile archive = new ArchiveFile(input)) {
                ArchiveFileEntrySource source = source(archive);
                ArchiveEntry entry = source.getArchiveEntry();
                source.setMethod(Archive.STORED);
                if (mode == 0) entry.setCrc(entry.getCrc() ^ 1);
                if (mode == 1) entry.setSize(entry.getSize() - 1);
                if (mode == 2) entry.setSize(entry.getSize() + 1);
                if (mode == 3) entry.setCompressedSize(entry.getCompressedSize() - 1);
                if (mode == 4) {
                    try (RandomAccessFile file = new RandomAccessFile(input, "rw")) {
                        file.seek(entry.getFileOffset()); file.write(7); // Reserved DEFLATE block type.
                    }
                }
                if (mode == 5) {
                    try (RandomAccessFile file = new RandomAccessFile(input, "rw")) {
                        file.setLength(entry.getFileOffset() + entry.getCompressedSize() - 2);
                    }
                }
                if (mode == 7) entry.setCompressedSize(entry.getCompressedSize() + 1);
                ApkFileWriter writer = new ApkFileWriter(output, new InputSource[]{source});
                if (mode == 6) writer.setDataDescriptorFactory(header -> {
                    DataDescriptorFactory.NONE.createDataDescriptor(header);
                    Thread.currentThread().interrupt();
                });
                try {
                    writer.write();
                    throw new AssertionError("Expected failure " + mode);
                } catch (IOException expected) {
                    check(mode != 6 || expected instanceof InterruptedIOException ||
                            expected instanceof java.nio.channels.ClosedByInterruptException, "cancellation type");
                } finally {
                    Thread.interrupted();
                }
                check(!writer.getZipOutput().isOpen(), "failed output closed");
                check(dir.list((d, name) -> name.startsWith("apk-writer-")).length == 0, "temp cleaned");
            }
        }
    }
    private static void fallbacks() throws Exception {
        File input = fixture(false), output = new File(dir, "output.zip");
        try (ArchiveFile archive = new ArchiveFile(input)) {
            ArchiveFileEntrySource base = source(archive);
            // Unchanged method still uses the original compressed slice.
            ArchiveOutputSource raw = new ArchiveOutputSource(base);
            raw.makeBuffer(null, null);
            EntryBuffer buffer = raw.makeFromEntry();
            check(buffer.getZipFileInput() == base.getZipSource() &&
                    buffer.getLength() == base.getArchiveEntry().getCompressedSize(), "raw-copy unchanged");
            ApkFileWriter copy = new ApkFileWriter(output, new InputSource[]{base});
            copy.write();
            try (ArchiveFile copied = new ArchiveFile(output)) {
                ArchiveFileEntrySource target = source(copied);
                check(target.getArchiveEntry().getMethod() == Archive.DEFLATED, "raw method");
                check(Arrays.equals(read(base.getZipSource().getInputStream(base.getArchiveEntry().getFileOffset(),
                        base.getArchiveEntry().getCompressedSize())), read(target.getZipSource().getInputStream(
                        target.getArchiveEntry().getFileOffset(), target.getArchiveEntry().getCompressedSize()))), "raw bytes");
            }
            byte[] changed = {9, 8, 7};
            InputSource transformed = new RenamedInputSource<InputSource>(NAME, base) {
                @Override public long write(OutputStream out) throws IOException { out.write(changed); return changed.length; }
            };
            transformed.setMethod(Archive.STORED);
            new ApkFileWriter(output, new InputSource[]{transformed}).write();
            try (ZipFile zip = new ZipFile(output)) {
                check(Arrays.equals(changed, read(zip.getInputStream(zip.getEntry(NAME)))), "transforming rename fallback");
            }
            ArchiveFileEntrySource subclass = new ArchiveFileEntrySource(base.getZipSource(), base.getArchiveEntry()) {
                @Override public long write(OutputStream out) throws IOException { out.write(changed); return changed.length; }
            };
            subclass.setMethod(Archive.STORED);
            new ApkFileWriter(output, new InputSource[]{subclass}).write();
            try (ZipFile zip = new ZipFile(output)) {
                check(Arrays.equals(changed, read(zip.getInputStream(zip.getEntry(NAME)))), "archive subclass fallback");
            }
            base.setMethod(Archive.STORED);
            ApkByteWriter bytes = new ApkByteWriter(new InputSource[]{base});
            bytes.write();
            verifyStream(bytes.toByteArray());
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            new ApkStreamWriter(result, new InputSource[]{base}).write();
            verifyStream(result.toByteArray());
            ByteInputSource plain = new ByteInputSource(changed, NAME);
            plain.setMethod(Archive.STORED);
            new ApkFileWriter(output, new InputSource[]{plain}).write();
            try (ZipFile zip = new ZipFile(output)) {
                check(Arrays.equals(changed, read(zip.getInputStream(zip.getEntry(NAME)))), "byte source fallback");
            }
        }
    }
    private static void synthetic() throws Exception {
        // Final empty fixed-Huffman block. Dropping its last zero byte must not
        // let the nowrap sentinel repair a truncated archived stream.
        for (int mode = 0; mode < 5; mode++) {
            final int testMode = mode;
            final boolean[] closed = {false};
            byte[] compressed = mode == 0 ? new byte[]{3, 0} :
                    mode == 1 ? new byte[]{3} : new byte[]{3, 0, 0};
            File file = new File(dir, "synthetic.bin");
            Files.write(file.toPath(), compressed);
            LocalFileHeader header = new LocalFileHeader(NAME);
            header.setMethod(Archive.DEFLATED);
            header.setSize(0);
            header.setCrc(0);
            header.setCompressedSize(compressed.length);
            try (ZipFileInput input = new ZipFileInput(file) {
                @Override public InputStream getInputStream(long offset, long length) {
                    return new ByteArrayInputStream(compressed) {
                        @Override public int read(byte[] bytes, int off, int len) {
                            if (testMode == 3) return 0;
                            return super.read(bytes, off, len);
                        }
                        @Override public void close() { closed[0] = true; }
                    };
                }
            }) {
                ArchiveFileEntrySource source = new ArchiveFileEntrySource(input, new ArchiveEntry(header));
                source.setMethod(Archive.STORED);
                ArchiveOutputSource out = new ArchiveOutputSource(source);
                out.makeBuffer(null, null);
                try (ZipFileOutput output = new ZipFileOutput(new File(dir, "synthetic-output.bin")) {
                    @Override public FileChannelOutputStream getOutputStream() throws IOException {
                        if (testMode == 4) throw new IOException("injected output failure");
                        return super.getOutputStream();
                    }
                }) {
                    try {
                        out.writeApk(output, ZipAligner.apkAligner());
                        check(mode == 0, "synthetic failure expected");
                    } catch (IOException expected) {
                        check(mode != 0, "valid empty raw DEFLATE");
                        if (mode == 4) check("injected output failure".equals(expected.getMessage()),
                                "injected output error propagated");
                    }
                    check(mode == 4 || output.isOpen(), "entry writer does not close output");
                }
                check(mode == 4 || closed[0], "bounded input closed on success/failure");
            }
        }
    }
    private static void verifyStream(byte[] bytes) throws Exception {
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            check(input.getNextEntry().getMethod() == Archive.STORED, "byte/stream method");
            check(Arrays.equals(payload(), read(input)), "byte/stream bytes");
        }
    }
    private static void large() throws Exception {
        File input = new File(dir, "large.zip"), output = new File(dir, "output.zip");
        long length = 48L * 1024 * 1024;
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(input))) {
            zip.putNextEntry(new ZipEntry(NAME));
            byte[] block = new byte[65536];
            for (long count = 0; count < length; count += block.length) zip.write(block);
            zip.closeEntry();
        }
        try (ArchiveFile archive = new ArchiveFile(input)) {
            ArchiveFileEntrySource source = source(archive);
            source.setMethod(Archive.STORED);
            new ApkFileWriter(output, new InputSource[]{source}).write();
            try (ZipFile zip = new ZipFile(output); InputStream stream = zip.getInputStream(zip.getEntry(NAME))) {
                byte[] block = new byte[65536]; long count = 0; int read;
                while ((read = stream.read(block)) != -1) count += read;
                check(count == length, "48 MiB entry under low heap");
            }
        }
    }
}
