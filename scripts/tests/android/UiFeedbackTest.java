package dev.antisplit.regression;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Window-level checks. Does not click theme choices or change settings. */
public final class UiFeedbackTest {
    private interface Checked { void run() throws Exception; }
    private interface Probe { boolean ready() throws Exception; }
    private static final long WAIT_MS = 4000;

    private static void main(Checked action) throws Exception {
        Throwable[] failure = new Throwable[1];
        CountDownLatch done = new CountDownLatch(1);
        Handler handler = new Handler(Looper.getMainLooper());
        Runnable callback = () -> {
            try { action.run(); } catch (Throwable error) { failure[0] = error; }
            finally { done.countDown(); }
        };
        if (!handler.post(callback)) throw new AssertionError("Main dispatch rejected");
        if (!done.await(2, TimeUnit.SECONDS)) {
            handler.removeCallbacks(callback);
            throw new AssertionError("Main dispatch exceeded 2000 ms");
        }
        if (failure[0] instanceof Error) throw (Error) failure[0];
        if (failure[0] != null) throw new Exception("UiFeedback check failed", failure[0]);
    }

    private static void await(String label, Probe probe) throws Exception {
        long deadline = SystemClock.uptimeMillis() + WAIT_MS;
        do {
            boolean[] ready = {false};
            main(() -> ready[0] = probe.ready());
            if (ready[0]) return;
            long remaining = deadline - SystemClock.uptimeMillis();
            if (remaining > 0) Thread.sleep(Math.min(50, remaining));
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError(label + " not ready within " + WAIT_MS + " ms");
    }

    private static Object field(Object object, String name) throws Exception {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(object);
            } catch (NoSuchFieldException absent) { /* Try superclass. */ }
        }
        throw new NoSuchFieldException(name);
    }

    @SuppressWarnings("unchecked") private static List<View> roots() throws Exception {
        Class<?> type = Class.forName("android.view.WindowManagerGlobal");
        Method instance = type.getDeclaredMethod("getInstance");
        instance.setAccessible(true);
        return new ArrayList<>((List<View>) field(instance.invoke(null), "mViews"));
    }

    private static Dialog dialog(View root) throws Exception {
        Object callback = ((Window) field(root, "mWindow")).getCallback();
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

    private static int id(Activity activity, String name, String kind) {
        int value = activity.getResources().getIdentifier(name, kind, activity.getPackageName());
        if (value == 0) throw new AssertionError("Missing " + kind + "/" + name);
        return value;
    }

    private static TextView snackbar(View view, String message) {
        if (view instanceof TextView && message.contentEquals(((TextView) view).getText())
                && view.isAttachedToWindow() && view.isShown() && view.getId() != View.NO_ID
                && "snackbar_text".equals(view.getResources().getResourceEntryName(view.getId())))
            return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = snackbar(group.getChildAt(i), message);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void shown(View expectedRoot, String message) throws Exception {
        await("Snackbar: " + message, () -> {
            TextView found = snackbar(expectedRoot, message);
            if (found == null) return false;
            if (found.getRootView() != expectedRoot) throw new AssertionError("Wrong Snackbar root");
            for (View root : roots()) if (root != expectedRoot && snackbar(root, message) != null)
                throw new AssertionError("Snackbar also attached behind expected window");
            return true;
        });
    }

    // Use Material's own dismissal. Never remove a view or dismiss an unrelated bar.
    private static void dismiss(ClassLoader loader, View root, String message) throws Exception {
        main(() -> {
            Class<?> type = Class.forName("com.google.android.material.snackbar.SnackbarManager", true, loader);
            Method instance = type.getDeclaredMethod("getInstance");
            instance.setAccessible(true);
            Object record = field(instance.invoke(null), "currentSnackbar");
            if (record == null) return;
            Object callback = ((WeakReference<?>) field(record, "callback")).get();
            if (callback == null) return;
            Object bar = field(callback, "this$0");
            View barView = (View) bar.getClass().getMethod("getView").invoke(bar);
            if (barView.getRootView() == root && snackbar(barView, message) != null)
                bar.getClass().getMethod("dismiss").invoke(bar);
        });
        await("Snackbar dismissal: " + message, () -> snackbar(root, message) == null);
    }

    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new AssertionError("Worker required");
        ClassLoader loader = activity.getClassLoader();
        Class<?> feedback = Class.forName("com.abdurazaaqmohammed.utils.UiFeedback", true, loader);
        Method show = feedback.getMethod("show", Context.class, CharSequence.class);
        View[] activityRoot = new View[1];
        Dialog[] settingsDialog = new Dialog[1];
        Dialog[] tracked = new Dialog[1];
        List<View> baseline = new ArrayList<>();
        List<String> ownedMessages = new ArrayList<>();
        main(() -> { activityRoot[0] = activity.getWindow().getDecorView(); baseline.addAll(roots()); });
        try {
            String worker = "UiFeedback worker regression";
            ownedMessages.add(worker);
            show.invoke(null, activity, worker);
            shown(activityRoot[0], worker);
            dismiss(loader, activityRoot[0], worker);
            main(() -> {
                Object settings = activity.getClass().getMethod("getSettings").invoke(activity);
                Class<?> sheet = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.SettingsSheet", true, loader);
                Object instance = sheet.getConstructor(activity.getClass(), settings.getClass()).newInstance(activity, settings);
                sheet.getMethod("show").invoke(instance);
            });
            await("Settings window", () -> {
                for (View root : roots()) if (!baseline.contains(root)
                        && root.findViewById(id(activity, "themeDescription", "id")) != null) {
                    settingsDialog[0] = dialog(root);
                    return settingsDialog[0] != null && settingsDialog[0].isShowing();
                }
                return false;
            });
            View[] settingsRoot = new View[1];
            Object[] group = new Object[1];
            int[] selected = new int[1];
            String[] buttons = {"lightThemeButton", "darkThemeButton", "blackThemeButton", "systemThemeButton"};
            String[] descriptions = {"theme_light_description", "theme_dark_description", "theme_black_description", "theme_system_description"};
            main(() -> {
                settingsRoot[0] = settingsDialog[0].getWindow().getDecorView();
                group[0] = settingsRoot[0].findViewById(id(activity, "themeToggleGroup", "id"));
                selected[0] = (Integer) group[0].getClass().getMethod("getCheckedButtonId").invoke(group[0]);
                int index = -1;
                for (int i = 0; i < buttons.length; i++)
                    if (selected[0] == id(activity, buttons[i], "id")) index = i;
                if (index < 0) throw new AssertionError("No selected theme");
                TextView description = settingsRoot[0].findViewById(id(activity, "themeDescription", "id"));
                if (!activity.getString(id(activity, descriptions[index], "string")).contentEquals(description.getText()))
                    throw new AssertionError("Selected theme description mismatch");
            });
            for (int i = 0; i < buttons.length; i++) {
                final String button = buttons[i];
                String message = activity.getString(id(activity, descriptions[i], "string"));
                ownedMessages.add(message);
                main(() -> {
                    View target = settingsRoot[0].findViewById(id(activity, button, "id"));
                    if (!target.performLongClick()) throw new AssertionError("Long press not consumed: " + button);
                });
                shown(settingsRoot[0], message);
                main(() -> {
                    int current = (Integer) group[0].getClass().getMethod("getCheckedButtonId").invoke(group[0]);
                    if (current != selected[0] || !settingsDialog[0].isShowing())
                        throw new AssertionError("Long press changed theme: " + button);
                });
                dismiss(loader, settingsRoot[0], message);
            }
            main(() -> settingsDialog[0].dismiss());
            await("Settings dismissed", () -> !settingsRoot[0].isAttachedToWindow());
            main(() -> {
                Class<?> builder = Class.forName("com.google.android.material.dialog.MaterialAlertDialogBuilder", true, loader);
                Object instance = builder.getConstructor(Context.class).newInstance(activity);
                builder.getMethod("setMessage", CharSequence.class).invoke(instance, "UiFeedback regression dialog");
                tracked[0] = (Dialog) builder.getMethod("show").invoke(instance);
                feedback.getMethod("track", Dialog.class).invoke(null, tracked[0]);
            });
            View[] trackedRoot = new View[1];
            main(() -> trackedRoot[0] = tracked[0].getWindow().getDecorView());
            String onDialog = "UiFeedback tracked dialog regression";
            ownedMessages.add(onDialog);
            show.invoke(null, activity, onDialog);
            shown(trackedRoot[0], onDialog);
            dismiss(loader, trackedRoot[0], onDialog);
            main(() -> tracked[0].dismiss());
            await("Tracked dialog dismissed", () -> !trackedRoot[0].isAttachedToWindow());
            String back = "UiFeedback activity after dialog regression";
            ownedMessages.add(back);
            show.invoke(null, activity, back);
            shown(activityRoot[0], back);
            dismiss(loader, activityRoot[0], back);
            // Synthetic lifecycle owners leave the shared activity alive.
            int[] windowReads = {0};
            Activity[] invalid = new Activity[2];
            main(() -> {
                invalid[0] = new Activity() {
                    @Override public boolean isFinishing() { return true; }
                    @Override public Window getWindow() { windowReads[0]++; return null; }
                };
                invalid[1] = new Activity() {
                    @Override public boolean isDestroyed() { return true; }
                    @Override public Window getWindow() { windowReads[0]++; return null; }
                };
            });
            show.invoke(null, invalid[0], "UiFeedback finishing regression");
            show.invoke(null, invalid[1], "UiFeedback destroyed regression");
            main(() -> {
                if (windowReads[0] != 0) throw new AssertionError("Invalid activity window accessed");
                for (View root : roots())
                    if (snackbar(root, "UiFeedback finishing regression") != null
                            || snackbar(root, "UiFeedback destroyed regression") != null)
                        throw new AssertionError("Invalid activity displayed feedback");
            });
        } finally {
            try {
                for (String message : ownedMessages) {
                    List<View> current = new ArrayList<>();
                    main(() -> current.addAll(roots()));
                    for (View root : current) dismiss(loader, root, message);
                }
            } finally {
                main(() -> {
                    if (tracked[0] != null) tracked[0].dismiss();
                    if (settingsDialog[0] != null) settingsDialog[0].dismiss();
                });
            }
        }
    }
}
