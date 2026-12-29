package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipFile;
import java.util.zip.ZipEntry;

/** Standalone instrumentation. Package a valid split archive as assets/Sample.apks. */
public final class MergeBatchTest extends Instrumentation {
    private Activity activity;
    private File output;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    private static Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }

    private File fixture(String name, boolean valid) throws Exception {
        File file = new File(output.getParentFile(), name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            if (valid) {
                try (InputStream in = getContext().getAssets().open("Sample.apks")) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                }
            } else out.write(new byte[]{1, 2, 3});
        }
        return file;
    }

    private void merge(File... inputs) throws Exception {
        List<Uri> uris = new ArrayList<>();
        for (File input : inputs) uris.add(Uri.fromFile(input));
        mergeUris(uris);
    }

    private void mergeUris(List<Uri> uris) throws Exception {
        runOnMainSync(() -> {
            try {
                Object merger = field(activity, "merger");
                merger.getClass().getMethod("mergeSelection", List.class).invoke(merger, uris);
            } catch (Exception error) { throw new RuntimeException(error); }
        });
        long deadline = android.os.SystemClock.uptimeMillis() + 60000;
        boolean[] busy = {true};
        do {
            waitForIdleSync();
            runOnMainSync(() -> {
                try {
                    busy[0] = (Boolean) field(activity, "merging") || field(activity, "activeSave") != null;
                } catch (Exception error) { throw new RuntimeException(error); }
            });
            if (!busy[0]) return;
            android.os.SystemClock.sleep(100);
        } while (android.os.SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Merge/save did not finish");
    }

    private void checkStatus(String name) {
        runOnMainSync(() -> {
            int expected = activity.getResources().getIdentifier(name, "string", activity.getPackageName());
            TextView status = activity.findViewById(activity.getResources().getIdentifier(
                    "mergeStatus", "id", activity.getPackageName()));
            if (!status.getText().toString().equals(activity.getString(expected)))
                throw new AssertionError("Wrong status: " + status.getText());
        });
    }

    private void checkOutputs(int count) throws Exception {
        File[] files = output.listFiles();
        if (files == null || files.length != count)
            throw new AssertionError("Expected " + count + " outputs: " + Arrays.toString(files));
        for (File file : files) {
            if (!file.getName().endsWith(".apk") || file.getName().getBytes("UTF-8").length > 240)
                throw new AssertionError("Invalid output name: " + file);
            try (ZipFile zip = new ZipFile(file)) {
                if (zip.getEntry("AndroidManifest.xml") == null) throw new AssertionError("Missing manifest");
                ZipEntry library = zip.getEntry("lib/x86_64/libregression.so");
                if (library == null || library.getMethod() != ZipEntry.STORED
                        || library.getSize() != 256 * 1024) throw new AssertionError("Native library metadata");
                try (InputStream in = zip.getInputStream(library)) {
                    for (int i = 0; i < 256 * 1024; i++)
                        if (in.read() != i % 251) throw new AssertionError("Native library payload");
                    if (in.read() != -1) throw new AssertionError("Native library size");
                }
            }
            checkResourceValues(file);
        }
    }

    private void checkResourceValues(File file) throws Exception {
        android.content.pm.PackageManager manager = activity.getPackageManager();
        android.content.pm.PackageInfo info = manager.getPackageArchiveInfo(file.getPath(), 0);
        if (info == null || info.applicationInfo == null) throw new AssertionError("Unreadable APK");
        info.applicationInfo.sourceDir = file.getPath();
        info.applicationInfo.publicSourceDir = file.getPath();
        android.content.res.Resources base = manager.getResourcesForApplication(info.applicationInfo);
        for (String language : new String[]{"de", "en", "fr"}) {
            android.content.res.Configuration config = new android.content.res.Configuration(base.getConfiguration());
            config.setLocale(new java.util.Locale(language));
            android.content.res.Resources resources = new android.content.res.Resources(
                    base.getAssets(), base.getDisplayMetrics(), config);
            for (int i = 0; i < 8; i++) {
                int id = 0x7f010000 + i;
                if (!("shared_" + i).equals(resources.getResourceEntryName(id))
                        || !("shared-value-" + i % 2).equals(resources.getString(id)))
                    throw new AssertionError("Resource changed: " + language + ":" + i);
            }
            String marker = language.equals("de") ? "default-marker" : language + "-marker";
            if (!marker.equals(resources.getString(0x7f010008)))
                throw new AssertionError("Missing locale configuration: " + language);
            for (int i = 0; i < 8; i++) {
                int id = 0x7f020000 + i;
                if (!("sparse_" + i).equals(resources.getResourceEntryName(id))
                        || !("sparse-value-" + i).equals(resources.getString(id)))
                    throw new AssertionError("Sparse resource changed: " + language + ":" + i);
            }
        }
    }

    private void report(String message) {
        Bundle result = new Bundle();
        result.putString("stream", message + "\n");
        sendStatus(0, result);
    }

    private File[] standalone(File archive) throws Exception {
        File[] files = {new File(output.getParentFile(), "base.apk"),
                new File(output.getParentFile(), "config.en.apk")};
        try (ZipFile zip = new ZipFile(archive)) {
            byte[] buffer = new byte[8192];
            for (File file : files) {
                ZipEntry entry = zip.getEntry(file.getName());
                if (entry == null) throw new AssertionError("Missing fixture " + file);
                try (InputStream in = zip.getInputStream(entry);
                     FileOutputStream out = new FileOutputStream(file)) {
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                }
            }
        }
        return files;
    }

    private List<Uri> providerUris(File[] files) throws Exception {
        ClassLoader loader = activity.getClassLoader();
        Class<?> provider = Class.forName("androidx.core.content.FileProvider", true, loader);
        Class<?> input = Class.forName("com.abdurazaaqmohammed.utils.ApkInput", true, loader);
        List<Uri> uris = new ArrayList<>();
        for (int i = 0; i < files.length; i++) {
            Uri uri = (Uri) provider.getMethod("getUriForFile", android.content.Context.class,
                    String.class, File.class).invoke(null, activity,
                    activity.getPackageName() + ".fileprovider", files[i]);
            // A file, not a directory: any cache copy would fail here.
            Object module = input.getMethod("open", android.content.Context.class, Uri.class,
                    File.class, String.class).invoke(null, activity, uri, files[i], "provider_" + i);
            ((java.io.Closeable) module).close();
            uris.add(uri);
        }
        return uris;
    }

    private File latestOutput() {
        File latest = null;
        for (File file : output.listFiles())
            if (latest == null || file.lastModified() > latest.lastModified()) latest = file;
        if (latest == null) throw new AssertionError("No output");
        return latest;
    }

    private void samePayloads(File expected, File actual) throws Exception {
        try (ZipFile before = new ZipFile(expected); ZipFile after = new ZipFile(actual)) {
            int count = 0;
            java.util.Enumeration<? extends ZipEntry> entries = before.entries();
            while (entries.hasMoreElements()) {
                ZipEntry a = entries.nextElement();
                if (a.getName().startsWith("META-INF/")) continue;
                ZipEntry b = after.getEntry(a.getName());
                if (b == null || a.getSize() != b.getSize() || a.getCrc() != b.getCrc())
                    throw new AssertionError("Changed output payload: " + a.getName());
                try (InputStream x = before.getInputStream(a); InputStream y = after.getInputStream(b)) {
                    int value;
                    while ((value = x.read()) != -1)
                        if (value != y.read()) throw new AssertionError(a.getName());
                    if (y.read() != -1) throw new AssertionError(a.getName());
                }
                count++;
            }
            entries = after.entries();
            while (entries.hasMoreElements())
                if (!entries.nextElement().getName().startsWith("META-INF/")) count--;
            if (count != 0) throw new AssertionError("Different payload entry count");
        }
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        Object settings = null;
        Object[] previous = null;
        String[] keys = {"saveMode", "outputFolder", "signApk", "suffix", "selectSplitsForDevice"};
        int code = Activity.RESULT_CANCELED;
        try {
            Intent launch = new Intent().setClassName(getTargetContext().getPackageName(),
                    "com.abdurazaaqmohammed.AntiSplit.main.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = startActivitySync(launch);
            waitForIdleSync();
            settings = field(activity, "settings");
            previous = new Object[keys.length];
            for (int i = 0; i < keys.length; i++) previous[i] = field(settings, keys[i]);
            File root = new File(activity.getFilesDir(), "batch-regression-" + System.currentTimeMillis());
            output = new File(root, "outputs");
            if (!output.mkdirs()) throw new AssertionError("Cannot create test folder");
            set(settings, "saveMode", 2);
            set(settings, "outputFolder", output.getPath());
            set(settings, "signApk", true);
            set(settings, "selectSplitsForDevice", false);
            set(settings, "suffix", "_antisplit");
            File first = fixture("First.apks", true);
            File bad = fixture("Broken.apks", false);
            File last = fixture("Last.apks", true);
            merge(first, bad, last);
            checkOutputs(2);
            checkStatus("expressive_finished_errors");
            report("PASS valid-broken-valid: both valid APKs saved; error status retained");
            merge(bad, first);
            checkOutputs(3);
            checkStatus("expressive_finished_errors");
            report("PASS broken-valid: later APK saved with a collision-safe name");
            StringBuilder suffix = new StringBuilder();
            for (int i = 0; i < 100; i++) suffix.append("\u754c\ud83d\ude00");
            set(settings, "suffix", suffix.toString());
            merge(first, first);
            checkOutputs(5);
            checkStatus("apk_saved");
            report("PASS long multibyte suffix: both APKs saved with distinct bounded names");
            File archiveOutput = latestOutput();
            set(settings, "suffix", "_antisplit");
            File[] apks = standalone(first);
            merge(apks);
            checkOutputs(6);
            checkStatus("apk_saved");
            samePayloads(archiveOutput, latestOutput());
            report("PASS selected file APKs: signed merge saved");
            List<Uri> content = providerUris(apks);
            mergeUris(content);
            checkOutputs(7);
            checkStatus("apk_saved");
            samePayloads(archiveOutput, latestOutput());
            report("PASS selected content APKs: direct provider open without cache; signed merge saved");
            report("PASS Android resource resolution: shared strings and default/en/fr locale markers");
            report("OUTPUT_DIRECTORY=" + output.getPath());
            result.putString("stream", "PASS all merge/save integration checks\n");
            code = Activity.RESULT_OK;
        } catch (Throwable error) {
            result.putString("stream", android.util.Log.getStackTraceString(error));
        } finally {
            try {
                if (settings != null && previous != null)
                    for (int i = 0; i < keys.length; i++) set(settings, keys[i], previous[i]);
                if (activity != null) runOnMainSync(activity::finish);
            } catch (Exception error) { result.putString("cleanup", error.toString()); }
            finish(code, result);
        }
    }
}
