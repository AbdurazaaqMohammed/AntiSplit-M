import com.reandroid.archive.ArchiveFile;
import com.reandroid.archive.InputSource;
import com.reandroid.archive.writer.ApkFileWriter;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Run with the built AntiSplit APK on the app_process classpath. */
public final class ProductionWriterBench {
    public static void main(String[] args) throws Exception {
        File input = new File(args[0]), output = new File(args[1]);
        long[] times = new long[7];
        try (ArchiveFile archive = new ArchiveFile(input)) {
            InputSource[] sources = archive.getInputSources();
            Collections.reverse(Arrays.asList(sources));
            for (int i = -3; i < times.length; i++) {
                long start = System.nanoTime();
                new ApkFileWriter(output, sources).write();
                long elapsed = (System.nanoTime() - start) / 1000000;
                if (i >= 0) times[i] = elapsed;
            }
            System.out.println("writer ms " + Arrays.toString(times));
            Arrays.sort(times);
            System.out.println("entries=" + sources.length + " median ms=" + times[times.length/2]);
        }
        try (ZipFile before = new ZipFile(input); ZipFile after = new ZipFile(output)) {
            if (before.size() != after.size()) throw new AssertionError("count");
            byte[] buf = new byte[65536];
            Enumeration<? extends ZipEntry> entries = before.entries();
            while (entries.hasMoreElements()) {
                ZipEntry expected = entries.nextElement(), entry = after.getEntry(expected.getName());
                CRC32 crc = new CRC32(); long length = 0;
                try (InputStream stream = after.getInputStream(entry)) {
                    int n;
                    while ((n = stream.read(buf)) != -1) { crc.update(buf, 0, n); length += n; }
                }
                if (crc.getValue() != expected.getCrc() || length != expected.getSize()
                        || entry.getCrc() != expected.getCrc()) throw new AssertionError(entry.getName());
            }
            System.out.println("Verified every output size and CRC");
        }
    }
}
