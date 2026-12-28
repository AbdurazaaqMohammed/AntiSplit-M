import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.util.*;
import java.util.zip.*;

/** Standalone app_process benchmark. Synthetic, valid STORED APK-like ZIPs. */
public final class AsWriterBench {
    static { System.loadLibrary("aswriter"); }
    static final int BUFFER = 256 * 1024;
    static native void nativeBatch(String input, String output, byte[] headers,
            int[] headerOffsets, long[] offsets, long[] lengths, byte[] trailer) throws IOException;
    static final class Plan {
        String input; byte[][] headers; byte[] packed, trailer;
        int[] headerOffsets; long[] offsets, lengths;
        ByteBuffer[] views;
    }
    static void le(OutputStream out, long n, int count) throws IOException {
        for (int i = 0; i < count; i++) out.write((int)(n >>> (8 * i)) & 255);
    }
    static byte[] local(byte[] name, long size, long crc) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        le(b, 0x04034b50, 4); le(b, 20, 2); le(b, 0, 2); le(b, 0, 2);
        le(b, 0, 2); le(b, 33, 2); le(b, crc, 4); le(b, size, 4); le(b, size, 4);
        le(b, name.length, 2); le(b, 0, 2); b.write(name); return b.toByteArray();
    }
    static void central(OutputStream b, byte[] name, long size, long crc, long offset) throws IOException {
        le(b, 0x02014b50, 4); le(b, 20, 2); le(b, 20, 2); le(b, 0, 2); le(b, 0, 2);
        le(b, 0, 2); le(b, 33, 2); le(b, crc, 4); le(b, size, 4); le(b, size, 4);
        le(b, name.length, 2); le(b, 0, 2); le(b, 0, 2); le(b, 0, 2); le(b, 0, 2);
        le(b, 0, 4); le(b, offset, 4); b.write(name);
    }
    static byte[] trailer(byte[] cd, int count, long offset) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(); b.write(cd);
        le(b, 0x06054b50, 4); le(b, 0, 2); le(b, 0, 2); le(b, count, 2); le(b, count, 2);
        le(b, cd.length, 4); le(b, offset, 4); le(b, 0, 2); return b.toByteArray();
    }
    static Plan prepare(File dir, String label, int count, int min, int span) throws Exception {
        Plan p = new Plan(); p.input = new File(dir, label + "-input.apk").getPath();
        p.headers = new byte[count][]; p.offsets = new long[count]; p.lengths = new long[count];
        long[] srcOffsets = new long[count], sizes = new long[count], crcs = new long[count];
        byte[][] names = new byte[count][]; byte[][] locals = new byte[count][];
        Random rng = new Random(731); long pos = 0;
        ByteArrayOutputStream cd = new ByteArrayOutputStream();
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(p.input), BUFFER)) {
            for (int i = 0; i < count; i++) {
                names[i] = String.format(Locale.ROOT, "assets/item-%05d.bin", i).getBytes("UTF-8");
                byte[] data = new byte[min + rng.nextInt(span)]; rng.nextBytes(data);
                CRC32 crc = new CRC32(); crc.update(data); crcs[i] = crc.getValue(); sizes[i] = data.length;
                locals[i] = local(names[i], sizes[i], crcs[i]);
                central(cd, names[i], sizes[i], crcs[i], pos);
                out.write(locals[i]); srcOffsets[i] = pos + locals[i].length; out.write(data);
                pos += locals[i].length + data.length;
            }
            out.write(trailer(cd.toByteArray(), count, pos));
        }
        cd.reset(); pos = 0; ByteArrayOutputStream packed = new ByteArrayOutputStream();
        p.headerOffsets = new int[count + 1]; p.views = new ByteBuffer[count];
        // Reverse source order: unchanged data, non-sequential source offsets.
        for (int i = 0; i < count; i++) {
            int j = count - 1 - i; p.headers[i] = locals[j]; p.views[i] = ByteBuffer.wrap(locals[j]);
            p.headerOffsets[i] = packed.size(); packed.write(locals[j]);
            p.offsets[i] = srcOffsets[j]; p.lengths[i] = sizes[j];
            central(cd, names[j], sizes[j], crcs[j], pos); pos += locals[j].length + sizes[j];
        }
        p.headerOffsets[count] = packed.size(); p.packed = packed.toByteArray();
        p.trailer = trailer(cd.toByteArray(), count, pos); return p;
    }
    static void writeAll(FileChannel out, ByteBuffer b) throws IOException {
        while (b.hasRemaining()) if (out.write(b) <= 0) throw new IOException("write stalled");
    }
    static void transfer(Plan p, File target) throws IOException {
        try (FileInputStream fi = new FileInputStream(p.input); FileOutputStream fo = new FileOutputStream(target)) {
            FileChannel in = fi.getChannel(), out = fo.getChannel();
            for (int i = 0; i < p.offsets.length; i++) {
                p.views[i].rewind(); writeAll(out, p.views[i]); in.position(p.offsets[i]);
                long pos = out.position(), done = 0;
                while (done < p.lengths[i]) {
                    long n = out.transferFrom(in, pos + done, p.lengths[i] - done);
                    if (n <= 0) throw new IOException("transfer stalled"); done += n;
                }
                out.position(pos + done);
            }
            writeAll(out, ByteBuffer.wrap(p.trailer));
        }
    }
    static final class JavaBatch {
        final byte[] buffer = new byte[BUFFER]; int used;
        void append(OutputStream out, byte[] bytes) throws IOException {
            int at = 0;
            while (at < bytes.length) {
                int n = Math.min(buffer.length - used, bytes.length - at);
                System.arraycopy(bytes, at, buffer, used, n); used += n; at += n; flushFull(out);
            }
        }
        void flushFull(OutputStream out) throws IOException {
            if (used == buffer.length) { out.write(buffer, 0, used); used = 0; }
        }
        void run(Plan p, File target) throws IOException {
            used = 0;
            try (RandomAccessFile in = new RandomAccessFile(p.input, "r"); OutputStream out = new FileOutputStream(target)) {
                for (int i = 0; i < p.offsets.length; i++) {
                    append(out, p.headers[i]); in.seek(p.offsets[i]); long left = p.lengths[i];
                    while (left > 0) {
                        int n = in.read(buffer, used, (int)Math.min(left, buffer.length - used));
                        if (n <= 0) throw new EOFException(); left -= n; used += n; flushFull(out);
                    }
                }
                append(out, p.trailer); if (used > 0) out.write(buffer, 0, used);
            }
        }
    }
    static void identical(File a, File b) throws IOException {
        try (InputStream x = new BufferedInputStream(new FileInputStream(a)); InputStream y = new BufferedInputStream(new FileInputStream(b))) {
            if (a.length() != b.length()) throw new IOException("length mismatch");
            int v; while ((v = x.read()) != -1) if (v != y.read()) throw new IOException("byte mismatch");
        }
    }
    static void verifyZip(File f, int count) throws IOException {
        byte[] b = new byte[BUFFER]; int n = 0;
        try (ZipFile zip = new ZipFile(f)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement(); CRC32 crc = new CRC32(); long size = 0;
                try (InputStream in = zip.getInputStream(e)) { int k; while ((k = in.read(b)) != -1) {crc.update(b, 0, k); size += k;} }
                if (crc.getValue() != e.getCrc() || size != e.getSize()) throw new IOException("bad ZIP entry"); n++;
            }
        }
        if (n != count) throw new IOException("entry count mismatch");
    }
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]); if (!dir.isDirectory()) throw new IOException("missing directory");
        int warmups = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        int trials = args.length > 2 ? Integer.parseInt(args[2]) : 9;
        System.out.println("BUFFER=" + BUFFER + " warmups=" + warmups + " trials=" + trials + " force=false reverseOrder=true");
        for (int scenario = 0; scenario < 2; scenario++) {
            String label = scenario == 0 ? "small" : "large";
            Plan p = prepare(dir, label, scenario == 0 ? 12000 : 128, scenario == 0 ? 256 : 262144, scenario == 0 ? 1793 : 786433);
            String[] methods = {"transfer", "java", "jni"}; File[] outputs = new File[3];
            double[][] times = new double[3][trials]; JavaBatch batch = new JavaBatch();
            for (int i = 0; i < 3; i++) outputs[i] = new File(dir, label + "-" + methods[i] + ".apk");
            for (int round = -warmups; round < trials; round++) {
                for (int step = 0; step < 3; step++) {
                    int m = Math.floorMod(round + warmups + step, 3);
                    long start = System.nanoTime();
                    if (m == 0) transfer(p, outputs[m]); else if (m == 1) batch.run(p, outputs[m]);
                    else nativeBatch(p.input, outputs[m].getPath(), p.packed, p.headerOffsets, p.offsets, p.lengths, p.trailer);
                    double ms = (System.nanoTime() - start) / 1e6;
                    if (round >= 0) { times[m][round] = ms; System.out.printf(Locale.ROOT, "trial,%s,%d,%s,%.3f%n", label, round, methods[m], ms); }
                }
                // All validation is outside the measured interval, after every round.
                identical(outputs[0], outputs[1]); identical(outputs[0], outputs[2]);
            }
            verifyZip(new File(p.input), p.offsets.length); for (File f : outputs) verifyZip(f, p.offsets.length);
            for (int m = 0; m < 3; m++) {
                Arrays.sort(times[m]); double median = times[m][trials / 2];
                System.out.printf(Locale.ROOT, "summary,%s,%s,bytes=%d,median_ms=%.3f,min_ms=%.3f,max_ms=%.3f%n", label, methods[m], outputs[m].length(), median, times[m][0], times[m][trials - 1]);
            }
            System.out.println("verified," + label + ",identical-every-round,ZIP-CRC-all-entries");
        }
    }
}
