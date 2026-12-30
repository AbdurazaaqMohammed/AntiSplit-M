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
            // Use only pre-fix APIs here: the negative control must fail on stacking.
            main(instrumentation, () -> {
                type.getMethod("show", Throwable.class).invoke(reporter[0], new java.util.zip.ZipException("first"));
                type.getMethod("show", Throwable.class).invoke(reporter[0], new SecurityException("latest"));
                type.getMethod("show", Throwable.class).invoke(reporter[0], new SecurityException("latest"));
            });
            instrumentation.waitForIdleSync();
            main(instrumentation, () -> {
                int shown = 0;
                for (View root : roots()) if (!baseline.contains(root)) {
                    Dialog current = dialog(root);
                    if (current != null && current.isShowing()) shown++;
                }
                if (shown != 1) throw new AssertionError("Queued burst stacked dialogs: " + shown);
                for (View root : roots()) if (!baseline.contains(root)) {
                    Dialog current = dialog(root);
                    if (current != null) current.dismiss();
                }
                type.getMethod("clear").invoke(reporter[0]);
            });
            instrumentation.waitForIdleSync();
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
            checkCoalescing(instrumentation, activity, type, reporter[0], fields, baseline);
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

    private static Dialog owned(Class<?> type, Object reporter) throws Exception {
        Field field = type.getDeclaredField("activeDialog");
        field.setAccessible(true);
        return (Dialog) field.get(reporter);
    }

    private static int resource(Activity activity, String owner, String kind, String name) throws Exception {
        return Class.forName(owner + ".R$" + kind, true, activity.getClassLoader()).getField(name).getInt(null);
    }

    private static String label(View view) {
        return view instanceof TextView ? ((TextView) view).getText().toString() : "<missing>";
    }

    private static void checkLabel(String part, String expected, String actual, int scenario) {
        if (!expected.equals(actual)) throw new AssertionError("Burst " + part + " mismatch: " + scenario
                + " expected=[" + expected + "] actual=[" + actual + "]");
    }

    private static void checkFirstContents(Activity activity, Dialog dialog, String hint,
            boolean oom, boolean saving, int scenario) throws Exception {
        String owner = "com.abdurazaaqmohammed.AntiSplit";
        String title = activity.getString(resource(activity, owner, "string", oom ? "out_of_memory_title"
                : saving ? "save_failed" : "merge_failed_title"));
        checkLabel("title", title, label(dialog.findViewById(resource(activity,
                "androidx.appcompat", "id", "alertTitle"))), scenario);
        checkLabel("first diagnostic", hint, label(dialog.findViewById(oom ? android.R.id.message
                : resource(activity, owner, "id", "errorD"))), scenario);
        Method getButton = dialog.getClass().getMethod("getButton", int.class);
        int[] buttons = {-1, -2, -3};
        String[] names = {"copy_log", "create_issue", "cancel"};
        for (int i = 0; i < buttons.length; i++) {
            View button = (View) getButton.invoke(dialog, buttons[i]);
            if (oom && i != 0) {
                if (button != null && button.getVisibility() == View.VISIBLE)
                    throw new AssertionError("Unexpected OOM action: " + buttons[i]);
                continue;
            }
            String expected = oom ? activity.getString(android.R.string.ok)
                    : activity.getString(resource(activity, owner, "string", names[i]));
            checkLabel("action " + buttons[i], expected, label(button), scenario);
            if (button.getVisibility() != View.VISIBLE)
                throw new AssertionError("Burst hid action: " + buttons[i]);
        }
    }

    private static void checkCoalescing(Instrumentation instrumentation, Activity activity,
            Class<?> type, Object reporter, TextView[] fields, List<View> baseline) throws Exception {
        Method show = type.getMethod("show", Throwable.class);
        Method save = type.getMethod("showSaveError", Throwable.class);
        Method clear = type.getMethod("clear");
        Method dispose = type.getMethod("dispose");
        Method diagnostic = type.getDeclaredMethod("diagnostic", Throwable.class, boolean.class);
        diagnostic.setAccessible(true);
        Handler handler = new Handler(Looper.getMainLooper());
        // Run each order with both queued and already-visible first presentations.
        for (int visible = 0; visible < 2; visible++) {
            for (int scenario = 0; scenario < 6; scenario++) {
                final int test = scenario;
                Throwable first = test == 3 ? new OutOfMemoryError("private first")
                        : new java.util.zip.ZipException("private first");
                Throwable latest = test == 2 ? new OutOfMemoryError("private latest")
                        : new SecurityException("private latest");
                Method firstMethod = test == 5 ? save : show;
                Method latestMethod = test == 4 ? save : show;
                Dialog[] original = new Dialog[1];
                Throwable[] captureFailure = new Throwable[1];
                Runnable capture = () -> {
                    try {
                        original[0] = owned(type, reporter);
                        if (original[0] == null || !original[0].isShowing())
                            throw new AssertionError("First report did not show: " + test);
                    } catch (Throwable error) { captureFailure[0] = error; }
                };
                if (visible != 0) {
                    main(instrumentation, () -> {
                        clear.invoke(reporter);
                        firstMethod.invoke(reporter, first);
                    });
                    instrumentation.waitForIdleSync();
                    main(instrumentation, capture::run);
                    main(instrumentation, () -> {
                        latestMethod.invoke(reporter, latest);
                        latestMethod.invoke(reporter, latest);
                    });
                } else {
                    // Enqueue the entire burst in one main-thread turn.
                    main(instrumentation, () -> {
                        clear.invoke(reporter);
                        firstMethod.invoke(reporter, first);
                        handler.post(capture);
                        latestMethod.invoke(reporter, latest);
                        latestMethod.invoke(reporter, latest);
                    });
                }
                instrumentation.waitForIdleSync();
                main(instrumentation, () -> {
                    if (captureFailure[0] != null) throw new AssertionError("Capture failed", captureFailure[0]);
                    if (owned(type, reporter) != original[0])
                        throw new AssertionError("Burst replaced first dialog identity: " + test);
                    if (!original[0].isShowing())
                        throw new AssertionError("Burst dismissed first dialog: " + test);
                    // Check semantic content after idle, not a pre-layout decor snapshot.
                    String firstHint = diagnostic.invoke(reporter, first, firstMethod == save).toString();
                    checkFirstContents(activity, original[0], firstHint,
                            first instanceof OutOfMemoryError, firstMethod == save, test);
                    String expected = diagnostic.invoke(reporter, latest, latestMethod == save).toString();
                    checkLabel("latest inline diagnostic", expected, fields[1].getText().toString(), test);
                    if (fields[1].getVisibility() != View.VISIBLE)
                        throw new AssertionError("Burst hid latest inline diagnostic: " + test);
                    int shown = 0;
                    for (View root : roots()) if (!baseline.contains(root)) shown++;
                    if (shown != 1) throw new AssertionError("Burst opened extra windows: " + shown);
                    type.getMethod("clearError").invoke(reporter);
                    if (!original[0].isShowing()) throw new AssertionError("clearError dismissed dialog");
                    // A late dismiss callback must not clear the next dialog's identity.
                    original[0].dismiss();
                    show.invoke(reporter, first);
                });
                instrumentation.waitForIdleSync();
                main(instrumentation, () -> {
                    Dialog fresh = owned(type, reporter);
                    if (fresh == null || fresh == original[0] || !fresh.isShowing())
                        throw new AssertionError("Dismiss did not allow a fresh report");
                    clear.invoke(reporter);
                    if (fresh.isShowing() || owned(type, reporter) != null || fields[1].length() != 0)
                        throw new AssertionError("Visible clear left owned state");
                });
            }
        }
        Dialog[] unrelated = new Dialog[1];
        main(instrumentation, () -> {
            unrelated[0] = new Dialog(activity);
            unrelated[0].show();
            show.invoke(reporter, new java.io.IOException("Fresh after clear"));
        });
        instrumentation.waitForIdleSync();
        try {
            main(instrumentation, () -> {
                Dialog fresh = owned(type, reporter);
                if (fresh == null || !fresh.isShowing()) throw new AssertionError("No fresh report after clear");
                clear.invoke(reporter);
                if (fresh.isShowing() || !unrelated[0].isShowing())
                    throw new AssertionError("Clear dismissed the wrong dialog");
                show.invoke(reporter, new java.io.IOException("Dispose visible"));
            });
            instrumentation.waitForIdleSync();
            main(instrumentation, () -> {
                Dialog fresh = owned(type, reporter);
                if (fresh == null || !fresh.isShowing()) throw new AssertionError("Dispose control missing");
                fields[0].setText("retained log");
                String inline = fields[1].getText().toString();
                dispose.invoke(reporter);
                if (fresh.isShowing() || owned(type, reporter) != null || !unrelated[0].isShowing()
                        || !"retained log".contentEquals(fields[0].getText())
                        || !inline.contentEquals(fields[1].getText()) || fields[1].getVisibility() != View.VISIBLE)
                    throw new AssertionError("Dispose did not retain fields or dismissed wrong dialog");
            });
            for (int scenario = 0; scenario < 3; scenario++) {
                final int test = scenario;
                String[] inline = new String[1];
                main(instrumentation, () -> {
                    if (test == 0) show.invoke(reporter, new java.io.IOException("Queued dispose"));
                    else if (test == 1) show.invoke(reporter, new OutOfMemoryError("Queued dispose"));
                    else type.getMethod("show", CharSequence.class).invoke(reporter, "queued dispose");
                    fields[1].setText("retained error");
                    fields[1].setVisibility(View.VISIBLE);
                    inline[0] = fields[1].getText().toString();
                    dispose.invoke(reporter);
                });
                instrumentation.waitForIdleSync();
                main(instrumentation, () -> {
                    if (owned(type, reporter) != null || !inline[0].contentEquals(fields[1].getText())
                            || fields[1].getVisibility() != View.VISIBLE
                            || !"retained log".contentEquals(fields[0].getText()))
                        throw new AssertionError("Queued dispose changed retained state: " + test);
                    for (View root : roots()) if (!baseline.contains(root)
                            && root != unrelated[0].getWindow().getDecorView())
                        throw new AssertionError("Queued dispose opened a later window: " + test);
                });
            }
        } finally {
            main(instrumentation, () -> unrelated[0].dismiss());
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
