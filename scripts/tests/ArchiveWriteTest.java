import com.reandroid.archive.*;
import com.reandroid.archive.io.ZipFileInput;
import com.reandroid.archive.io.ZipFileOutput;
import com.reandroid.archive.writer.ApkFileWriter;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

public final class ArchiveWriteTest {
    public static void main(String[] args) throws Exception {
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
