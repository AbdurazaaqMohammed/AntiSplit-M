package dev.antisplit.regression;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/** Isolated presentation checks. No browser or clipboard actions are performed. */
public final class ErrorPresentationTest {
    private interface Checked { void run() throws Exception; }

    private static void main(Instrumentation instrumentation, Checked action) throws Exception {
        Throwable[] failure = new Throwable[1];
        instrumentation.runOnMainSync(() -> {
            try { action.run(); } catch (Throwable error) { failure[0] = error; }
        });
        if (failure[0] instanceof Error) throw (Error) failure[0];
        if (failure[0] != null) throw new Exception("Error presentation check failed", failure[0]);
    }

    @SuppressWarnings("unchecked") private static List<View> roots() throws Exception {
        Class<?> type = Class.forName("android.view.WindowManagerGlobal");
        Method instance = type.getDeclaredMethod("getInstance");
        instance.setAccessible(true);
        Field views = type.getDeclaredField("mViews");
        views.setAccessible(true);
        return new ArrayList<>((List<View>) views.get(instance.invoke(null)));
    }

    private static Dialog dialog(View root) throws Exception {
        for (Class<?> type = root.getClass(); type != null; type = type.getSuperclass()) {
            Field field;
            try { field = type.getDeclaredField("mWindow"); }
            catch (NoSuchFieldException absent) { continue; }
            field.setAccessible(true);
            Object callback = ((Window) field.get(root)).getCallback();
            for (int depth = 0; callback != null && !(callback instanceof Dialog) && depth < 8; depth++) {
                Method wrapped;
                try { wrapped = callback.getClass().getMethod("getWrapped"); }
                catch (NoSuchMethodException absent) { break; }
                wrapped.setAccessible(true);
                Object next = wrapped.invoke(callback);
                if (next == callback) break;
                callback = next;
            }
            return callback instanceof Dialog ? (Dialog) callback : null;
        }
        return null;
    }

    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        ClassLoader loader = activity.getClassLoader();
        Class<?> type = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.ErrorReporter", true, loader);
        Object[] reporter = new Object[1];
        TextView[] fields = new TextView[2];
        List<View> baseline = new ArrayList<>();
        instrumentation.waitForIdleSync();
        main(instrumentation, () -> {
            fields[0] = new TextView(activity);
            fields[1] = new TextView(activity);
            reporter[0] = type.getConstructor(Activity.class, Handler.class,
                    android.content.res.Resources.class, TextView.class, TextView.class)
                    .newInstance(activity, new Handler(Looper.getMainLooper()), activity.getResources(), fields[0], fields[1]);
            baseline.addAll(roots());
        });
        try {
            for (int scenario = 0; scenario < 3; scenario++) {
                final int test = scenario;
                main(instrumentation, () -> {
                    fields[0].setText("test log");
                    if (test == 1) type.getMethod("show", CharSequence.class).invoke(reporter[0], "queued test message");
                    else type.getMethod("show", Throwable.class).invoke(reporter[0], test == 2
                            ? new OutOfMemoryError("Injected presentation only") : new java.io.IOException("Injected report"));
                    type.getMethod("clear").invoke(reporter[0]);
                });
                instrumentation.waitForIdleSync();
                main(instrumentation, () -> {
                    if (fields[0].length() != 0 || fields[1].length() != 0 || fields[1].getVisibility() != View.GONE)
                        throw new AssertionError("Cleared error fields changed after queued presentation: " + test);
                    for (View root : roots()) if (!baseline.contains(root))
                        throw new AssertionError("Cleared report opened a window: " + test);
                });
            }
            main(instrumentation, () -> type.getMethod("show", Throwable.class)
                    .invoke(reporter[0], new java.io.IOException("Uncleared control")));
            instrumentation.waitForIdleSync();
            main(instrumentation, () -> {
                int shown = 0;
                for (View root : roots()) if (!baseline.contains(root)) {
                    Dialog dialog = dialog(root);
                    if (dialog == null || !dialog.isShowing()) throw new AssertionError("Control did not show a dialog");
                    shown++;
                }
                if (shown != 1 || fields[1].length() == 0) throw new AssertionError("Uncleared report control failed");
            });
            main(instrumentation, () -> checkIssueLaunch(loader, type));
        } finally {
            main(instrumentation, () -> {
                type.getMethod("clear").invoke(reporter[0]);
                // Only windows added by this isolated reporter are owned by this test.
                for (View root : roots()) if (!baseline.contains(root)) {
                    Dialog dialog = dialog(root);
                    if (dialog != null) dialog.dismiss();
                }
            });
            instrumentation.waitForIdleSync();
        }
    }

    private static void checkIssueLaunch(ClassLoader loader, Class<?> type) throws Exception {
        Class<?> launcher = Class.forName(type.getName() + "$Launcher", true, loader);
        Method launch = type.getDeclaredMethod("launchIssue", Uri.class, launcher, Runnable.class);
        launch.setAccessible(true);
        Uri uri = Uri.parse("https://example.invalid/issue?body=test%20report");
        for (int scenario = 0; scenario < 3; scenario++) {
            final int test = scenario;
            int[] counts = new int[2];
            Object proxy = Proxy.newProxyInstance(loader, new Class<?>[]{launcher}, (object, method, args) -> {
                if (!method.getName().equals("launch")) throw new AssertionError("Unexpected issue launcher method");
                counts[0]++;
                Intent intent = (Intent) args[0];
                if (!Intent.ACTION_VIEW.equals(intent.getAction()) || !uri.equals(intent.getData()))
                    throw new AssertionError("Issue launch changed action or URI");
                if (test == 1) throw new ActivityNotFoundException("Injected missing browser");
                if (test == 2) throw new SecurityException("Injected browser denial");
                return null;
            });
            launch.invoke(null, uri, proxy, (Runnable) () -> counts[1]++);
            if (counts[0] != 1 || counts[1] != (test == 0 ? 0 : 1))
                throw new AssertionError("Issue launch/fallback count: " + test);
        }
    }
}
