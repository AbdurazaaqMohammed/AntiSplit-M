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
            }
        }
    }

    private void report(String message) {
        Bundle result = new Bundle();
        result.putString("stream", message + "\n");
        sendStatus(0, result);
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
