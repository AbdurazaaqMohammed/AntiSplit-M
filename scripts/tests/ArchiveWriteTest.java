import com.reandroid.archive.*;
import com.reandroid.archive.block.CentralEntryHeader;
import com.reandroid.archive.block.LocalFileHeader;
import com.reandroid.archive.io.ZipFileInput;
import com.reandroid.archive.io.ZipFileOutput;
import com.reandroid.archive.writer.ApkFileWriter;
import com.reandroid.archive.writer.ZipAligner;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

public final class ArchiveWriteTest {
    private static void centralRecords() throws IOException {
        CentralEntryHeader.DirectoryWriter writer = new CentralEntryHeader.DirectoryWriter();
        ByteArrayOutputStream expected = new ByteArrayOutputStream(), actual = new ByteArrayOutputStream();
        ZipAligner aligner = ZipAligner.apkAligner();
        for (int i = 0; i < 24; i++) {
            String name = i % 3 == 0 ? "lib/x86_64/demo.so" : "assets/\u00e9\u4e2d\ud83d\ude03/" + i;
            if (i == 7 || i == 8) name = new String(new char[249 + i]).replace('\0', 'x');
            LocalFileHeader header = new LocalFileHeader(name);
            header.setVersionMadeBy(10 + i);
            header.setMethod(i % 2 == 0 ? ZipEntry.STORED : ZipEntry.DEFLATED);
            header.setDosTime(0x51412345L + i);
            header.setCrc(0xf0000000L + i);
            header.setSize(1000 + i);
            header.setCompressedSize(i % 2 == 0 ? 1000 + i : 20 + i);
            header.setHasDataDescriptor(i % 4 < 2);
            if (i == 12) header.getDataDescriptor().setSize(0xffffffffL);
            if (i == 13) header.getDataDescriptor().setCompressedSize(0xffffffffL);
            if (i == 14) header.getGeneralPurposeFlag().initDefault();
            long offset = i % 5 == 4 ? 0x100000001L : 0x80000000L + i;
            aligner.align(offset, header);
            header.setFileOffset(offset + header.countBytes());
            checkLocalCopy(header);
            CentralEntryHeader.fromLocalFileHeader(header).writeBytes(expected);
            writer.write(actual, header);
            if (!Arrays.equals(expected.toByteArray(), actual.toByteArray()))
                throw new AssertionError("Central record differs at " + i);
        }
        System.out.println("PASS central directory parity: Unicode, versions, padding, descriptors, offsets and ZIP64 fallback");
    }

    private static void checkLocalCopy(LocalFileHeader header) {
        // Reproduce the field-by-field copy independently of the ZIP32 fast path.
        LocalFileHeader expected = new LocalFileHeader(header.getFileName());
        expected.setSignature(ZipSignature.LOCAL_FILE);
        expected.getGeneralPurposeFlag().setValue(header.getGeneralPurposeFlag().getValue());
        expected.setCompressedSize(header.getCompressedSize());
        expected.setSize(header.getSize());
        expected.setCrc(header.getCrc());
        expected.setDosTime(header.getDosTime());
        expected.setVersionMadeBy(header.getVersionMadeBy());
        expected.setMethod(header.getMethod());
        expected.updateDataDescriptor();
        LocalFileHeader actual = header.copy();
        if (!Arrays.equals(expected.getBytes(), actual.getBytes())) throw new AssertionError("local fields");
        if (header.hasDataDescriptor() && (actual.getDataDescriptor() == header.getDataDescriptor()
                || !Arrays.equals(expected.getDataDescriptor().getBytes(), actual.getDataDescriptor().getBytes())))
            throw new AssertionError("descriptor copy");
    }

    public static void main(String[] args) throws Exception {
        centralRecords();
        File dir = Files.createTempDirectory("as-write").toFile();
        File zip = new File(dir, "test.apk"), out = new File(dir, "output.apk");
        try {
            Random random = new Random(35);
            byte[] bytes = new byte[512 * 1024 + 79];
            random.nextBytes(bytes);
            ByteInputSource a = new ByteInputSource(bytes, "assets/data");
            ByteInputSource b = new ByteInputSource(bytes, "lib/arm64-v8a/test.so");
            a.setMethod(ZipEntry.DEFLATED);
            b.setMethod(ZipEntry.STORED);
            new ApkFileWriter(zip, new InputSource[]{a, b}).write();
            try (ArchiveFile archive = new ArchiveFile(zip)) {
                InputSource[] sources = archive.getInputSources();
                // Mixed producers can have different extraction versions per entry.
                ((com.reandroid.archive.io.ArchiveFileEntrySource) sources[1])
                        .getArchiveEntry().getLocalFileHeader().setVersionMadeBy(20);
                ApkFileWriter rewrite = new ApkFileWriter(out, sources);
                rewrite.setArchiveInfo(null);
                rewrite.write();
            }
            try (ArchiveFile archive = new ArchiveFile(out)) {
                Iterator<ArchiveEntry> entries = archive.getFiles();
                entries.next();
                ArchiveEntry lib = entries.next();
                if (lib.getCentralEntryHeader().getVersionExtract() != 20)
                    throw new AssertionError("Central directory lost local extraction version");
                if (!lib.getName().equals(b.getName()) || lib.getMethod() != ZipEntry.STORED
                        || lib.getFileOffset() % 16384 != 0)
                    throw new AssertionError("Native library not 16 KiB aligned: " + lib.getFileOffset());
                System.out.println("PASS native library aligned at " + lib.getFileOffset());
            }
            try (ZipFile file = new ZipFile(out)) {
                for (String name : new String[]{a.getName(), b.getName()}) {
                    try (DataInputStream stream = new DataInputStream(file.getInputStream(file.getEntry(name)))) {
                        byte[] copy = new byte[bytes.length];
                        stream.readFully(copy);
                        if (stream.read() != -1 || !Arrays.equals(bytes, copy)) throw new AssertionError(name);
                    }
                }
            }
            try (ZipFileInput input = new ZipFileInput(zip); ZipFileOutput output = new ZipFileOutput(out)) {
                output.getOutputStream().write(1);
                output.position(0);
                output.getOutputStream().write(2);
                if (output.position() != 1) throw new AssertionError("seek");
                try {
                    output.write(input, zip.length() - 2, 3);
                    throw new AssertionError("expected EOF");
                } catch (EOFException expected) { }
            }
            InputSource broken = new ByteInputSource(bytes, "broken") {
                @Override public long write(OutputStream stream) throws IOException {
                    stream.write(bytes);
                    throw new IOException("simulated failure");
                }
            };
            broken.setMethod(ZipEntry.DEFLATED);
            ApkFileWriter writer = new ApkFileWriter(out, new InputSource[]{broken});
            try {
                writer.write();
                throw new AssertionError("expected failure");
            } catch (IOException expected) {
                if (!"simulated failure".equals(expected.getMessage())) throw expected;
            }
            if (writer.getZipOutput().isOpen() || dir.list().length != 2) throw new AssertionError("leak");
            System.out.println("PASS stored + deflated, cross-buffer rewrite, seek, truncated slice, failed writer cleanup");
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }
}
