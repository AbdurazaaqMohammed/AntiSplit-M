package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Isolated settings checks. No settings screens or production preferences are used. */
public final class StorageSettingsTest {
    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        ClassLoader loader = activity.getClassLoader();
        Class<?> helper = Class.forName(
                "com.abdurazaaqmohammed.AntiSplit.main.StoragePermissionRequest", true, loader);
        Class<?> launcher = Class.forName(helper.getName() + "$Launcher", true, loader);
        Method launch = helper.getDeclaredMethod("launch", String.class, int.class, launcher);
        launch.setAccessible(true);
        // Primary success, primary denial, fallback success, missing fallback, denied fallback.
        for (int scenario = 0; scenario < 5; scenario++) {
            final int test = scenario;
            List<Intent> attempts = new ArrayList<>();
            Object proxy = Proxy.newProxyInstance(loader, new Class<?>[]{launcher}, (object, method, args) -> {
                if (!method.getName().equals("launch")) throw new AssertionError("Unexpected launcher method");
                Intent intent = (Intent) args[0];
                int index = attempts.size();
                attempts.add(intent);
                if (!Integer.valueOf(731).equals(args[1])) throw new AssertionError("Request code changed");
                String expected = index == 0 ? Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
                        : Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION;
                if (!expected.equals(intent.getAction()) || index > 1)
                    throw new AssertionError("Wrong settings action or extra fallback");
                if (index == 0 ? ! ("package:" + activity.getPackageName()).equals(intent.getDataString())
                        : intent.getData() != null)
                    throw new AssertionError("Wrong settings destination");
                if (index == 0 && test == 1) throw new SecurityException("Denied primary");
                if (index == 0 && test >= 2) throw new ActivityNotFoundException("Missing primary");
                if (index == 1 && test == 3) throw new ActivityNotFoundException("Missing fallback");
                if (index == 1 && test == 4) throw new SecurityException("Denied fallback");
                return null;
            });
            boolean result = (Boolean) launch.invoke(null, activity.getPackageName(), 731, proxy);
            if (result != (test == 0 || test == 2) || attempts.size() != (test < 2 ? 1 : 2))
                throw new AssertionError("Wrong storage permission outcome: " + test);
        }

        String name = "storage-regression-" + UUID.randomUUID();
        SharedPreferences prefs = activity.getSharedPreferences(name, Context.MODE_PRIVATE);
        Context isolated = new ContextWrapper(activity) {
            @Override public SharedPreferences getSharedPreferences(String ignored, int mode) { return prefs; }
        };
        File root = new File(activity.getCacheDir(), name);
        File file = new File(root, "file");
        File directory = new File(root, "directory");
        File missing = new File(root, "missing");
        try {
            if (!root.mkdir() || !directory.mkdir()) throw new AssertionError("Cannot create storage fixtures");
            try (FileOutputStream out = new FileOutputStream(file)) { out.write(1); }
            Class<?> settings = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.AppSettings", true, loader);
            Method load = settings.getMethod("load", Context.class);
            Object defaults = load.invoke(null, isolated);
            String defaultFolder = (String) settings.getField("outputFolder").get(defaults);
            checkNumbers(load, isolated, prefs, directory);
            for (String code : new String[]{"---", "device", "unsupported", "zh-rCN", "pt-PT"}) {
                prefs.edit().clear().putString("lang", code).putInt("saveMode", 2).apply();
                String expected = code.equals("zh-rCN") || code.equals("pt-PT") ? code : null;
                expect(load.invoke(null, isolated), "language", expected, "saveMode", 0);
                if (!Objects.equals(expected, settings.getMethod("savedLanguage", Context.class).invoke(null, isolated)))
                    throw new AssertionError("Wrong startup language for " + code);
            }
            prefs.edit().clear().putBoolean("showDialog", true)
                    .putBoolean("selectSplitsForDevice", true).apply();
            expect(load.invoke(null, isolated), "showDialog", true, "selectSplitsForDevice", false);

            prefs.edit().clear().putInt("saveMode", 1).putString("outputFolder", file.getPath()).apply();
            expect(load.invoke(null, isolated), "saveMode", 1, "outputFolder", file.getPath());
            prefs.edit().putInt("saveMode", 2).putString("outputFolder", "relative/output").apply();
            expect(load.invoke(null, isolated), "saveMode", 0, "outputFolder", defaultFolder);
            checkRoundTrip(load, isolated, prefs, directory, defaults);
            for (File path : new File[]{file, directory, missing}) {
                if (!prefs.edit().clear().putInt("saveMode", 2).putString("outputFolder", path.getPath()).commit())
                    throw new AssertionError("Cannot write isolated preferences");
                Object loaded = load.invoke(null, isolated);
                if (!path.getPath().equals(settings.getField("outputFolder").get(loaded))
                        || settings.getField("saveMode").getInt(loaded) != (path == file ? 0 : 2))
                    throw new AssertionError("Wrong output folder handling: " + path.getName());
                if (prefs.getInt("saveMode", -1) != 2
                        || !path.getPath().equals(prefs.getString("outputFolder", null)))
                    throw new AssertionError("Loading settings modified stored preferences");
            }
        } finally {
            try {
                if (!prefs.edit().clear().commit()) throw new AssertionError("Cannot clear isolated preferences");
                if (android.os.Build.VERSION.SDK_INT >= 24) activity.deleteSharedPreferences(name);
            } finally {
                file.delete();
                directory.delete();
                root.delete();
            }
        }
    }

    private static void checkNumbers(Method load, Context isolated, SharedPreferences prefs, File directory)
            throws Exception {
        // Stored save, sort and compression values, then their expected values.
        for (int[] row : new int[][]{
                {-1, -1, -2, 0, 0, -1},
                {3, 3, 10, 0, 0, -1},
                {0, 0, -1, 0, 0, -1},
                {1, 1, 0, 1, 1, 0},
                {2, 2, 9, 2, 2, 9}}) {
            prefs.edit().clear().putString("outputFolder", directory.getPath())
                    .putInt("saveMode", row[0]).putInt("sortMode", row[1])
                    .putInt("compressionLevel", row[2]).apply();
            expect(load.invoke(null, isolated), "saveMode", row[3], "sortMode", row[4],
                    "compressionLevel", row[5]);
        }
    }

    private static void checkRoundTrip(Method load, Context isolated, SharedPreferences prefs,
                                       File directory, Object defaults) throws Exception {
        Class<?> settings = defaults.getClass();
        Method save = settings.getMethod("save", Context.class);
        // Resolve the current build's theme ID without compiling against app resources.
        prefs.edit().clear().putString("appearance", "black").apply();
        Object options = load.invoke(null, isolated);
        prefs.edit().clear().apply();
        Object[] expected = {
                "systemTheme", false, "theme", settings.getField("theme").get(options),
                "language", "fr", "checkForUpdates", false, "signApk", false, "force", true,
                "showDialog", false, "selectSplitsForDevice", true, "logEnabled", false,
                "saveMode", 2, "sortMode", 1, "compressionLevel", 6, "suffix", "_test",
                "lastVersionChecked", "1.2.3", "outputFolder", directory.getPath()
        };
        for (int i = 0; i < expected.length; i += 2)
            settings.getField((String) expected[i]).set(options, expected[i + 1]);
        save.invoke(options, isolated);
        Object loaded = load.invoke(null, isolated);
        expect(loaded, expected);
        if (!"black".equals(prefs.getString("appearance", null)))
            throw new AssertionError("Black theme was not saved");

        settings.getField("language").set(loaded, null);
        settings.getField("systemTheme").setBoolean(loaded, true);
        settings.getField("showDialog").setBoolean(loaded, true);
        settings.getField("selectSplitsForDevice").setBoolean(loaded, false);
        save.invoke(loaded, isolated);
        expect(load.invoke(null, isolated), "language", null, "systemTheme", true,
                "theme", settings.getField("theme").get(defaults),
                "showDialog", true, "selectSplitsForDevice", false);
        if (prefs.contains("lang") || !"system".equals(prefs.getString("appearance", null)))
            throw new AssertionError("Language or theme did not reset to system defaults");
    }

    private static void expect(Object loaded, Object... fields) throws Exception {
        for (int i = 0; i < fields.length; i += 2) {
            String field = (String) fields[i];
            Object actual = loaded.getClass().getField(field).get(loaded);
            if (!Objects.equals(fields[i + 1], actual))
                throw new AssertionError(field + ": expected " + fields[i + 1] + ", got " + actual);
        }
    }
}
