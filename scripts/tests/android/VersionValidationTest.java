package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;

/** Calls compatibility validation only; never runs signing or protection detection. */
public final class VersionValidationTest {
    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    public static File run(Instrumentation instrumentation, Activity activity, File root) throws Exception {
        ClassLoader loader = activity.getClassLoader();
        Class<?> module = Class.forName("com.reandroid.apk.ApkModule", true, loader);
        Class<?> bundle = Class.forName("com.reandroid.apk.ApkBundle", true, loader);
        Class<?> merger = Class.forName("com.reandroid.Merger", true, loader);
        Object validator = merger.getConstructor(File.class,
                Class.forName("com.abdurazaaqmohammed.utils.DeviceSpecsUtil", true, loader),
                Activity.class, android.content.res.Resources.class,
                Class.forName("com.abdurazaaqmohammed.AntiSplit.main.MyAPKLogger", true, loader), int.class)
                .newInstance(root, field(activity, "deviceSpecs"), activity, activity.getResources(), field(activity, "logger"), 0);
        Method validate = merger.getDeclaredMethod("validateModules", bundle, boolean.class);
        validate.setAccessible(true);
        String[][] cases = {
                {"base-major1", "split-major2", "false", "true"},
                {"base-absent", "split-zero", "false", "false"},
                {"base-major1", "split-major1", "false", "false"},
                {"base-major1", "split-low8", "false", "true"},
                {"base-major1", "split-major2", "true", "false"},
                {"base-major1", "base-major1", "true", "true"},
                {"base-absent", "split-unnamespaced", "false", "false"},
                {"base-highbit", "split-highbit", "false", "false"},
                {"base-highbit", "split-major1", "false", "true"},
                {"base-major1", "split-hex1", "false", "false"},
                {"base-absent", "split-hex1", "false", "true"}
        };
        for (String[] test : cases) {
            Object modules = bundle.getConstructor().newInstance();
            try {
                for (int i = 0; i < 2; i++) {
                    File apk = copy(instrumentation, root, "version-" + test[i] + ".apk");
                    Object loaded = module.getMethod("loadApkFile", File.class, String.class)
                            .invoke(null, apk, "module_" + i);
                    bundle.getMethod("addModule", module).invoke(modules, loaded);
                }
                Throwable failure = null;
                try { validate.invoke(validator, modules, Boolean.parseBoolean(test[2])); }
                catch (InvocationTargetException error) { failure = error.getCause(); }
                if (Boolean.parseBoolean(test[3])) {
                    if (failure == null || !failure.getClass().getName().equals("com.abdurazaaqmohammed.utils.SplitArchive$Failure")
                            || !"MIXED".equals(failure.getClass().getField("problem").get(failure).toString()))
                        throw new AssertionError("Expected MIXED: " + java.util.Arrays.toString(test), failure);
                } else if (failure != null) throw new AssertionError("Unexpected validation rejection: " + java.util.Arrays.toString(test), failure);
            } finally { ((java.io.Closeable) modules).close(); }
        }
        return copy(instrumentation, root, "MajorMismatch.apks");
    }

    private static File copy(Instrumentation instrumentation, File root, String name) throws Exception {
        File file = new File(root, name);
        // A duplicate-split case opens the same fixture twice. Do not rewrite an open APK.
        if (file.isFile()) return file;
        try (InputStream in = instrumentation.getContext().getAssets().open(name);
             FileOutputStream out = new FileOutputStream(file)) {
            byte[] bytes = new byte[8192];
            int n;
            while ((n = in.read(bytes)) != -1) out.write(bytes, 0, n);
        }
        return file;
    }
}
