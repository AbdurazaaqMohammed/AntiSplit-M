package dev.antisplit.completebench;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.content.res.*;
import android.net.Uri;
import android.os.Bundle;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.zip.*;

/** Android-only harness: no production classes on its compile classpath. */
public final class CompleteMergeInstrumentation extends Instrumentation {
    private Bundle args;
    private final StringBuilder report = new StringBuilder();
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); args = arguments; start(); }
    private void line(String s) { report.append(s).append('\n'); }
    private static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(o);
    }
    private static void require(boolean b, String message) { if (!b) throw new AssertionError(message); }
    private static byte[] bytes(InputStream input) throws IOException {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[32768]; int n; while ((n = in.read(b)) != -1) out.write(b, 0, n); return out.toByteArray();
        }
    }
    private static void delete(File f) throws IOException {
        if (f.isDirectory()) { File[] children = f.listFiles(); if (children == null) throw new IOException("list " + f); for (File c : children) delete(c); }
        if (f.exists() && !f.delete()) throw new IOException("delete " + f);
    }
    private static void verify(Activity activity, File output, byte[] dex, byte[] nativeBytes) throws Exception {
        try (ZipFile z = new ZipFile(output)) {
            require(z.getEntry("AndroidManifest.xml") != null, "manifest missing");
            require(z.getEntry("resources.arsc") != null, "resources missing");
            ZipEntry lib = z.getEntry("lib/x86_64/libbenchmark.so");
            require(lib != null && lib.getMethod() == ZipEntry.STORED, "native not STORED");
            require(Arrays.equals(nativeBytes, bytes(z.getInputStream(lib))), "native bytes differ");
            require(Arrays.equals(dex, bytes(z.getInputStream(z.getEntry("classes.dex")))), "DEX bytes differ");
        }
        PackageManager pm = activity.getPackageManager();
        PackageInfo info = pm.getPackageArchiveInfo(output.getAbsolutePath(), 0);
        require(info != null && "dev.antisplit.completefixture".equals(info.packageName), "archive package");
        info.applicationInfo.sourceDir = output.getAbsolutePath(); info.applicationInfo.publicSourceDir = output.getAbsolutePath();
        Resources res = pm.getResourcesForApplication(info.applicationInfo);
        for (String locale : new String[]{"", "en", "fr"}) {
            Configuration config = new Configuration(res.getConfiguration());
            config.setLocale(locale.isEmpty() ? Locale.ROOT : new Locale(locale));
            Resources localized = new Resources(res.getAssets(), res.getDisplayMetrics(), config);
            for (int i = 0; i <= 3000; i++) {
                int id = 0x7f010000 + i;
                String name = i == 3000 ? "locale_marker" : "item_" + i;
                require(name.equals(localized.getResourceEntryName(id)), "resource name " + i);
                String expected = i == 3000 ? "marker-" + (locale.isEmpty() ? "default" : locale)
                        : (locale.equals("fr") && i < 2000 ? "fr-value-" : "shared-value-") + (i % 1000) + " café 中文";
                require(expected.equals(localized.getString(id)), "resource value " + locale + ":" + i);
            }
        }
    }
    @Override public void onStart() {
        Bundle result = new Bundle(); File scratch = null; boolean pass = false;
        try {
            int warmups = Integer.parseInt(args.getString("warmups", "2")), trials = Integer.parseInt(args.getString("trials", "5"));
            require(warmups >= 0 && trials > 0, "round counts");
            Intent intent = new Intent(Intent.ACTION_MAIN).setClassName(getTargetContext().getPackageName(),
                    "com.abdurazaaqmohammed.AntiSplit.main.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Activity activity = startActivitySync(intent); waitForIdleSync();
            Object settings = field(activity, "settings"), specs = field(activity, "deviceSpecs"), logger = field(activity, "logger");
            int compression = (Integer)field(settings, "compressionLevel");
            line("compressionLevel=" + compression + " logEnabled=" + field(settings, "logEnabled")
                    + " checkForUpdates=" + field(settings, "checkForUpdates") + " sign=true force=false");
            line("Startup update checks retain the user's setting and can run concurrently; launch is outside timing.");
            scratch = new File(activity.getFilesDir(), "complete-merge-" + UUID.randomUUID());
            require(scratch.mkdir(), "scratch mkdir"); line("SCRATCH_DIR=" + scratch.getAbsolutePath());
            File input = new File(scratch, "fixture.apks");
            try (InputStream in = getContext().getAssets().open("fixture.apks"); OutputStream out = new FileOutputStream(input)) {
                byte[] b = new byte[32768]; int n; while ((n = in.read(b)) != -1) out.write(b, 0, n);
            }
            byte[] dex, nativeBytes;
            try (ZipFile outer = new ZipFile(input)) {
                File split = new File(scratch, "verify-split.apk"), base = new File(scratch, "verify-base.apk");
                try (OutputStream out = new FileOutputStream(split)) { out.write(bytes(outer.getInputStream(outer.getEntry("config.fr.apk")))); }
                try (OutputStream out = new FileOutputStream(base)) { out.write(bytes(outer.getInputStream(outer.getEntry("base.apk")))); }
                try (ZipFile z = new ZipFile(base)) { dex = bytes(z.getInputStream(z.getEntry("classes.dex"))); }
                try (ZipFile z = new ZipFile(split)) { nativeBytes = bytes(z.getInputStream(z.getEntry("lib/x86_64/libbenchmark.so"))); }
                delete(base); delete(split);
            }
            ClassLoader loader = activity.getClassLoader(); Class<?> mergerClass = loader.loadClass("com.reandroid.Merger");
            Constructor<?> constructor = mergerClass.getConstructor(File.class, loader.loadClass("com.abdurazaaqmohammed.utils.DeviceSpecsUtil"),
                    Activity.class, Resources.class, loader.loadClass("com.abdurazaaqmohammed.AntiSplit.main.MyAPKLogger"), int.class);
            Method run = mergerClass.getMethod("run", Uri.class, List.class, boolean.class, boolean.class);
            double[] samples = new double[trials]; File last = null;
            for (int round = -warmups; round < trials; round++) {
                specs.getClass().getMethod("release").invoke(specs);
                File work = new File(scratch, "round-" + (round + warmups)); require(work.mkdir(), "empty work mkdir");
                Object merger = constructor.newInstance(work, specs, activity, activity.getResources(), logger, compression);
                Uri uri = Uri.fromFile(input); List<String> excluded = Collections.emptyList();
                long start = System.nanoTime();
                File output = (File)run.invoke(merger, uri, excluded, true, false);
                double ms = (System.nanoTime() - start) / 1000000.0;
                require(output != null && mergerClass.getMethod("getSignedApkUri").invoke(merger) != null, "signing failed");
                verify(activity, output, dex, nativeBytes);
                line("round=" + round + " run_ms=" + ms + " output_bytes=" + output.length());
                if (round >= 0) samples[round] = ms;
                if (round == trials - 1) {
                    last = new File(scratch, "representative.apk"); require(output.renameTo(last), "retain output");
                }
                delete(work);
            }
            specs.getClass().getMethod("release").invoke(specs); delete(input);
            line("samples_ms=" + Arrays.toString(samples)); Arrays.sort(samples);
            line("median_ms=" + ((samples[(trials - 1) / 2] + samples[trials / 2]) / 2) + " output_bytes=" + last.length());
            line("OUTPUT_FILE=" + last.getAbsolutePath()); line("PASS complete merge benchmark"); pass = true;
        } catch (Throwable error) {
            StringWriter sw = new StringWriter(); error.printStackTrace(new PrintWriter(sw)); line(sw.toString());
        } finally {
            if (!pass && scratch != null) try { delete(scratch); } catch (IOException e) { line("Cleanup failed: " + e); }
            result.putString("stream", report.toString()); finish(pass ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
        }
    }
}
