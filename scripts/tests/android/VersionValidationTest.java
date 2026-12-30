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
                {"base-absent", "split-hex1", "false", "true"},
                {"base-lowhex7", "split-lowhex8", "false", "true"},
                {"base-major1", "split-lowhex7", "false", "false"},
                {"base-lowhex7", "split-major1", "false", "false"},
                {"base-lowabsent", "split-lowhex7", "false", "true"},
                {"base-lowabsent", "split-lowabsent", "false", "false"},
                {"base-lowzero", "split-lowhexzero", "false", "false"},
                {"base-lowhex7", "split-lowhex8", "true", "false"}
        };
        // Establish all binary fixture encodings before a validator failure can stop the run.
        java.util.Set<String> checked = new java.util.HashSet<>();
        for (String[] test : cases) for (int i = 0; i < 2; i++) {
            if (!checked.add(test[i])) continue;
            Object loaded = module.getMethod("loadApkFile", File.class, String.class).invoke(null,
                    copy(instrumentation, root, "version-" + test[i] + ".apk"), "oracle");
            try { assertLowEncoding(module, loaded, test[i]); }
            finally { ((java.io.Closeable) loaded).close(); }
        }
        for (String[] test : cases) {
            Object modules = bundle.getConstructor().newInstance();
            try {
                for (int i = 0; i < 2; i++) {
                    File apk = copy(instrumentation, root, "version-" + test[i] + ".apk");
                    Object loaded = module.getMethod("loadApkFile", File.class, String.class)
                            .invoke(null, apk, "module_" + i);
                    assertLowEncoding(module, loaded, test[i]);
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

    private static void assertLowEncoding(Class<?> module, Object loaded, String name) throws Exception {
        Object manifest = module.getMethod("getAndroidManifest").invoke(loaded);
        Object element = manifest.getClass().getMethod("getManifestElement").invoke(manifest);
        Object attribute = element.getClass().getMethod("searchAttributeByResourceId", int.class)
                .invoke(element, android.R.attr.versionCode);
        if (name.contains("lowabsent")) {
            if (attribute != null) throw new AssertionError("Expected absent low attribute: " + name);
            android.util.Log.i("VersionValidationTest", name + " low=absent");
            return;
        }
        String expectedType = name.contains("lowhex") ? "HEX" : "DEC";
        int expected = name.contains("lowhexzero") || name.contains("lowzero") ? 0
                : name.equals("split-low8") || name.equals("split-lowhex8") ? 8 : 7;
        if (attribute == null) throw new AssertionError("Missing low attribute: " + name);
        Object type = attribute.getClass().getMethod("getValueType").invoke(attribute);
        int data = (Integer) attribute.getClass().getMethod("getData").invoke(attribute);
        if (!expectedType.equals(type.toString()) || data != expected)
            throw new AssertionError("Wrong binary low oracle: " + name + " type=" + type + " data=" + data);
        android.util.Log.i("VersionValidationTest", name + " lowType=" + type + " lowData=" + data);
    }
}
