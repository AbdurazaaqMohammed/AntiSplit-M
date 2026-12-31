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
import android.widget.AutoCompleteTextView;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Window-level checks. Restore temporary settings before closing the sheet. */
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

    private static void expect(Object model, String name, Object expected) throws Exception {
        Object actual = field(model, name);
        if (!Objects.equals(expected, actual))
            throw new AssertionError(name + ": expected " + expected + ", got " + actual);
    }

    // AutoCompleteTextView replaces the text before notifying the sheet's listener.
    private static void choose(AutoCompleteTextView menu, int position, String label) {
        if (!label.equals(menu.getAdapter().getItem(position)))
            throw new AssertionError("Wrong dropdown choice at " + position + ": " + label);
        menu.setText(label, false);
        menu.getOnItemClickListener().onItemClick(null, null, position, menu.getAdapter().getItemId(position));
    }

    private static EditText editor(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText found = editor(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void checkSettings(Activity activity, View root) throws Exception {
        Object[] model = new Object[1];
        Map<String, Object> original = new LinkedHashMap<>();
        Dialog[] folder = new Dialog[1];
        AutoCompleteTextView[] save = new AutoCompleteTextView[1];
        String ask = activity.getString(id(activity, "ask", "string"));
        String next = activity.getString(id(activity, "same", "string"));
        String pick = activity.getString(id(activity, "pick_folder", "string"));
        String cache = activity.getCacheDir().getAbsolutePath();
        try {
            main(() -> {
                Object settings = activity.getClass().getMethod("getSettings").invoke(activity);
                model[0] = settings;
                String[] names = {"logEnabled", "signApk", "force", "checkForUpdates", "showDialog",
                        "selectSplitsForDevice", "suffix", "compressionLevel", "saveMode", "outputFolder"};
                for (String name : names) original.put(name, field(settings, name));
                String[] switches = {"logToggle", "signToggle", "forceToggle", "updateToggle",
                        "showDialogToggle", "selectSplitsForDeviceToggle"};
                CompoundButton[] controls = new CompoundButton[switches.length];
                for (int i = 0; i < switches.length; i++) {
                    controls[i] = root.findViewById(id(activity, switches[i], "id"));
                    expect(settings, names[i], controls[i].isChecked());
                }
                View manual = root.findViewById(id(activity, "checkUpdateNow", "id"));
                for (int i = 0; i < 4; i++) {
                    for (int click = 0; click < 2; click++) {
                        boolean target = !controls[i].isChecked();
                        controls[i].performClick();
                        expect(settings, names[i], target);
                        if (controls[i].isChecked() != target) throw new AssertionError(switches[i]);
                        if (i == 3 && manual.getVisibility() != (target ? View.GONE : View.VISIBLE))
                            throw new AssertionError("Manual update visibility");
                    }
                }
                for (int active : new int[]{4, 5, 4}) {
                    if (!controls[active].isChecked()) controls[active].performClick();
                    for (int i = 4; i <= 5; i++) {
                        expect(settings, names[i], i == active);
                        if (controls[i].isChecked() != (i == active)) throw new AssertionError(switches[i]);
                    }
                }
                EditText suffix = root.findViewById(id(activity, "suffixInput", "id"));
                expect(settings, "suffix", suffix.getText().toString());
                suffix.setText("_ui_test");
                expect(settings, "suffix", "_ui_test");
                AutoCompleteTextView compression = root.findViewById(id(activity, "auto_complete_tv2", "id"));
                for (int level = 0; level <= 9; level++) {
                    choose(compression, level + 1, Integer.toString(level));
                    expect(settings, "compressionLevel", level);
                }
                choose(compression, 0, activity.getString(id(activity, "default_c", "string")));
                expect(settings, "compressionLevel", -1);
                save[0] = root.findViewById(id(activity, "auto_complete_tv", "id"));
                choose(save[0], 1, next);
                expect(settings, "saveMode", 1);
                choose(save[0], 0, ask);
                expect(settings, "saveMode", 0);
            });
            for (boolean cancel : new boolean[]{true, false}) {
                List<View> before = new ArrayList<>();
                main(() -> {
                    before.addAll(roots());
                    choose(save[0], 2, pick);
                });
                await("Output folder dialog", () -> {
                    for (View view : roots()) if (!before.contains(view) && editor(view) != null
                            && view.findViewById(android.R.id.button1) != null) {
                        folder[0] = dialog(view);
                        return folder[0] != null && folder[0].isShowing();
                    }
                    return false;
                });
                main(() -> {
                    View window = folder[0].getWindow().getDecorView();
                    EditText input = editor(window);
                    View ok = window.findViewById(android.R.id.button1);
                    if (!ask.contentEquals(save[0].getText())) throw new AssertionError("Pending save mode");
                    if (!cancel) {
                        input.setText("");
                        ok.performClick();
                        if (!folder[0].isShowing()) throw new AssertionError("Accepted empty folder");
                        ArrayList<View> errors = new ArrayList<>();
                        window.findViewsWithText(errors, activity.getString(id(activity, "no_filepath", "string")),
                                View.FIND_VIEWS_WITH_TEXT);
                        if (errors.isEmpty()) throw new AssertionError("Missing output folder error");
                        expect(model[0], "saveMode", 0);
                        expect(model[0], "outputFolder", original.get("outputFolder"));
                    }
                    input.setText(cache);
                    if (cancel) window.findViewById(android.R.id.button2).performClick();
                    else ok.performClick();
                });
                await("Output folder dismissal", () -> !folder[0].isShowing()
                        && (cancel ? ask : pick).contentEquals(save[0].getText()));
                main(() -> {
                    expect(model[0], "saveMode", cancel ? 0 : 2);
                    expect(model[0], "outputFolder", cancel ? original.get("outputFolder") : cache);
                });
            }
        } finally {
            main(() -> {
                if (folder[0] != null) folder[0].dismiss();
                for (Map.Entry<String, Object> entry : original.entrySet())
                    model[0].getClass().getField(entry.getKey()).set(model[0], entry.getValue());
            });
        }
    }

    private static Dialog openChild(View button, int contentId) throws Exception {
        List<View> before = new ArrayList<>();
        Dialog[] result = new Dialog[1];
        main(() -> {
            before.addAll(roots());
            button.performClick();
        });
        await("Child dialog", () -> {
            for (View root : roots()) if (!before.contains(root) && root.findViewById(contentId) != null) {
                result[0] = dialog(root);
                return result[0] != null && result[0].isShowing();
            }
            return false;
        });
        return result[0];
    }

    private static void checkAbout(Activity activity, View sheet) throws Exception {
        int libraries = id(activity, "aboutLibs", "id");
        Dialog about = openChild(sheet.findViewById(id(activity, "abt", "id")), libraries);
        try {
            ViewGroup rows = about.findViewById(libraries);
            if (rows.getChildCount() != 7) throw new AssertionError("Missing library credits");
            for (int i = 0; i < rows.getChildCount(); i++) {
                View row = rows.getChildAt(i);
                Dialog license = openChild(row, android.R.id.message);
                try {
                    main(() -> {
                        TextView label = row.findViewById(id(activity, "aboutLibLicense", "id"));
                        String name = label.getText().toString();
                        String text = ((TextView) license.findViewById(android.R.id.message)).getText().toString();
                        String marker = name.equals("Apache-2.0") ? "END OF TERMS AND CONDITIONS"
                                : name.equals("GPL-3.0") ? "How to Apply These Terms to Your New Programs"
                                : "Copyright (c) 2010 Ben Gruver";
                        if (!text.startsWith(name) || !text.contains(marker) || text.length() < 4000)
                            throw new AssertionError("Missing license text: " + name);
                    });
                } finally { main(license::dismiss); }
            }
        } finally { main(about::dismiss); }
    }

    static Dialog openSettings(Activity activity) throws Exception {
        Dialog[] result = new Dialog[1];
        List<View> baseline = new ArrayList<>();
        main(() -> {
            baseline.addAll(roots());
            View toolbar = activity.findViewById(id(activity, "toolbar", "id"));
            android.view.Menu menu = (android.view.Menu) toolbar.getClass().getMethod("getMenu").invoke(toolbar);
            menu.performIdentifierAction(id(activity, "settingsButton", "id"), 0);
        });
        await("Settings window", () -> {
            for (View root : roots()) if (!baseline.contains(root)
                    && root.findViewById(id(activity, "themeDescription", "id")) != null) {
                result[0] = dialog(root);
                return result[0] != null && result[0].isShowing();
            }
            return false;
        });
        return result[0];
    }

    static void storageDenied(Instrumentation instrumentation, Activity activity) throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager())
            throw new AssertionError("Requires Android 11+ with all-files access disabled");
        android.content.IntentFilter filter = new android.content.IntentFilter(
                android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
        filter.addDataScheme("package");
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(filter,
                new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true);
        Dialog sheet = openSettings(activity);
        try {
            AutoCompleteTextView save = sheet.findViewById(id(activity, "auto_complete_tv", "id"));
            String ask = activity.getString(id(activity, "ask", "string"));
            String next = activity.getString(id(activity, "same", "string"));
            main(() -> {
                choose(save, 0, ask);
                choose(save, 1, next);
                expect(field(activity, "settings"), "saveMode", 0);
                if (field(activity, "onStorageGranted") == null || !ask.contentEquals(save.getText()))
                    throw new AssertionError("Pending storage choice committed too early");
            });
            await("Storage permission result", () -> monitor.getHits() == 1 && field(activity, "onStorageGranted") == null);
            main(() -> {
                expect(field(activity, "settings"), "saveMode", 0);
                if (!ask.contentEquals(save.getText())) throw new AssertionError("Selection changed on denial");
            });
        } finally {
            instrumentation.removeMonitor(monitor);
            main(sheet::dismiss);
        }
    }

    static android.widget.ListView openLanguages(Activity activity) throws Exception {
        Dialog sheet = openSettings(activity);
        return openList(() -> sheet.findViewById(id(activity, "langPicker", "id")).performClick());
    }

    private static android.widget.ListView openList(Checked action) throws Exception {
        List<View> before = new ArrayList<>();
        android.widget.ListView[] list = new android.widget.ListView[1];
        main(() -> {
            before.addAll(roots());
            action.run();
        });
        await("Choice list", () -> {
            for (View root : roots()) if (!before.contains(root)) {
                Dialog picker = dialog(root);
                if (picker == null || !picker.isShowing()) continue;
                list[0] = (android.widget.ListView) picker.getClass().getMethod("getListView").invoke(picker);
                if (list[0] != null && list[0].getChildCount() > 0) return true;
            }
            return false;
        });
        return list[0];
    }

    static void selectSplits(Activity activity, android.net.Uri uri, boolean includeEnglish) throws Exception {
        android.widget.ListView list = openList(() -> {
            Method select = activity.getClass().getDeclaredMethod("handleSelection", List.class);
            select.setAccessible(true);
            select.invoke(activity, java.util.Collections.singletonList(uri));
        });
        main(() -> {
            int base = list.getCount() - 2;
            int english = base + 1;
            if (!"base.apk".equals(list.getItemAtPosition(base)) || !list.isItemChecked(base)
                    || !"config.en.apk".equals(list.getItemAtPosition(english)) || list.isItemChecked(english))
                throw new AssertionError("Expected only base.apk selected");
            if (includeEnglish) list.performItemClick(list.getChildAt(english - list.getFirstVisiblePosition()),
                    english, list.getItemIdAtPosition(english));
            Dialog picker = dialog(list.getRootView());
            picker.findViewById(android.R.id.button1).performClick();
        });
        await("Split confirmation", () -> !list.isAttachedToWindow());
    }

    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new AssertionError("Worker required");
        ClassLoader loader = activity.getClassLoader();
        Class<?> feedback = Class.forName("com.abdurazaaqmohammed.utils.UiFeedback", true, loader);
        Method show = feedback.getMethod("show", Context.class, CharSequence.class);
        View[] activityRoot = new View[1];
        Dialog[] settingsDialog = new Dialog[1];
        Dialog[] tracked = new Dialog[1];
        List<String> ownedMessages = new ArrayList<>();
        main(() -> activityRoot[0] = activity.getWindow().getDecorView());
        try {
            String worker = "UiFeedback worker regression";
            ownedMessages.add(worker);
            show.invoke(null, activity, worker);
            shown(activityRoot[0], worker);
            dismiss(loader, activityRoot[0], worker);
            settingsDialog[0] = openSettings(activity);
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
            checkSettings(activity, settingsRoot[0]);
            checkAbout(activity, settingsRoot[0]);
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
