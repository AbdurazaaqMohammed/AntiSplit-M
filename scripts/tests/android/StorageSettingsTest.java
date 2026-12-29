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
}
