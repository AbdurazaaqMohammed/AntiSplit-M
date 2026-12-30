package dev.antisplit.regression;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.DialogInterface;
import android.net.Uri;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Button;
import android.widget.Checkable;
import android.widget.ListView;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Compiles against android.jar only. Uses synthetic names; opens no archive. */
public final class SplitPickerSelectionTest {
    private interface Checked { void run() throws Exception; }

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

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }

    private static void main(Instrumentation instrumentation, Checked action) throws Exception {
        Throwable[] failure = new Throwable[1];
        instrumentation.runOnMainSync(() -> {
            try { action.run(); } catch (Throwable error) { failure[0] = error; }
        });
        if (failure[0] instanceof Error) throw (Error) failure[0];
        if (failure[0] != null) throw new Exception("SplitPicker selection check failed", failure[0]);
    }

    private static ListView list(Dialog dialog) throws Exception {
        return (ListView) dialog.getClass().getMethod("getListView").invoke(dialog);
    }

    private static Button ok(Dialog dialog) throws Exception {
        return (Button) dialog.getClass().getMethod("getButton", int.class)
                .invoke(dialog, DialogInterface.BUTTON_POSITIVE);
    }

    private static Object picker(Activity activity, List<String> splits,
            java.lang.reflect.InvocationHandler callback) throws Exception {
        ClassLoader loader = activity.getClassLoader();
        Class<?> type = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.SplitPicker", true, loader);
        Class<?> listener = Class.forName(type.getName() + "$Listener", true, loader);
        Object picker = type.getConstructors()[0].newInstance(activity, null, Uri.EMPTY,
                Proxy.newProxyInstance(loader, new Class<?>[]{listener}, callback));
        Constructor<?> selection = Class.forName(
                "com.abdurazaaqmohammed.utils.DeviceSpecsUtil$Selection", true, loader)
                .getDeclaredConstructor(List.class, String.class, String.class, String.class);
        selection.setAccessible(true);
        set(picker, "selection", selection.newInstance(splits, "x86_64", "xxhdpi", "en"));
        return picker;
    }

    private static Dialog show(Object picker) throws Exception {
        Method show = picker.getClass().getDeclaredMethod("showDialog");
        show.setAccessible(true);
        Dialog dialog = (Dialog) show.invoke(picker);
        if (dialog == null || !dialog.isShowing()) throw new AssertionError("Picker not shown");
        return dialog;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void scenario(Instrumentation instrumentation, Activity activity,
            String label, String[] splits, int selected, boolean deviceHeader) throws Exception {
        String[] names = new String[splits.length + 2];
        names[0] = "SplitPicker selection regression: " + label;
        names[1] = "Device regression header";
        System.arraycopy(splits, 0, names, 2, splits.length);
        boolean[] checked = new boolean[names.length];
        Dialog[] owned = new Dialog[1];
        try {
            main(instrumentation, () -> {
                Object picker = picker(activity, Arrays.asList(splits),
                        (proxy, method, args) -> { throw new AssertionError("Unexpected selection callback"); });
                Class<?> groupType = Class.forName(picker.getClass().getName() + "$Group", true,
                        activity.getClassLoader());
                List groups = (List) field(picker, "groups");
                groups.add(Enum.valueOf((Class) groupType, "ALL"));
                groups.add(Enum.valueOf((Class) groupType, "DEVICE"));
                set(picker, "itemNames", names);
                set(picker, "checkedItems", checked);
                owned[0] = show(picker);
            });
            instrumentation.waitForIdleSync();
            main(instrumentation, () -> {
                Dialog shown = owned[0];
                ListView list = list(shown);
                if (!shown.isShowing() || !list.isShown() || list.getCount() != names.length)
                    throw new AssertionError(label + ": list not visible");
                for (int i = 0; i < names.length; i++) {
                    boolean expected = i == 0 ? splits.length == 1 && selected == 0
                            : i == 1 ? deviceHeader : i - 2 == selected;
                    if (!names[i].equals(list.getItemAtPosition(i))
                            || checked[i] != expected || list.isItemChecked(i) != expected)
                        throw new AssertionError(label + ": wrong check at " + names[i]);
                    View row = list.getChildAt(i - list.getFirstVisiblePosition());
                    if (row == null || !row.isShown() || !(row instanceof Checkable)
                            || ((Checkable) row).isChecked() != expected)
                        throw new AssertionError(label + ": visible row check differs at " + names[i]);
                }
                Button ok = ok(shown);
                if (!ok.isShown() || ok.isEnabled() != (selected >= 0))
                    throw new AssertionError(label + ": wrong OK state");
            });
        } finally {
            main(instrumentation, () -> { if (owned[0] != null) owned[0].dismiss(); });
            instrumentation.waitForIdleSync();
        }
    }

    private static int resource(Activity activity, String type, String name) {
        int id = activity.getResources().getIdentifier(name, type, activity.getPackageName());
        if (id == 0) throw new AssertionError("Missing resource: " + name);
        return id;
    }

    private static void count(Activity activity, Dialog dialog, int selected, int total) {
        TextView title = (TextView) dialog.findViewById(resource(activity, "id", "split_title"));
        String expected = activity.getString(resource(activity, "string", "split_selection_count"),
                activity.getString(resource(activity, "string", "select_splits")), selected, total);
        if (!title.isShown() || !expected.contentEquals(title.getText()))
            throw new AssertionError("Expected " + expected + ", got " + title.getText());
    }

    private static void search(Instrumentation instrumentation, Activity activity) throws Exception {
        List<String> splits = Arrays.asList("base.apk", "config.ar.apk", "config.de.apk",
                "config.es.apk", "config.fr.apk", "config.it.apk", "config.ja.apk", "config.ko.apk",
                "config.nl.apk", "config.pl.apk", "config.pt.apk", "config.tr.apk", "nested/CONFIG.en.apk");
        List<Object> callbacks = new ArrayList<>();
        Dialog[] owned = new Dialog[1];
        int searchId = resource(activity, "id", "split_search_field");
        int emptyId = resource(activity, "id", "split_no_results");
        try {
            main(instrumentation, () -> {
                Object picker = picker(activity, splits, (proxy, method, args) -> {
                    callbacks.add(args[0]);
                    callbacks.add(args[1]);
                    return null;
                });
                Method prepare = picker.getClass().getDeclaredMethod("prepareItems", List.class);
                prepare.setAccessible(true);
                prepare.invoke(picker, splits);
                owned[0] = show(picker);
            });
            instrumentation.waitForIdleSync();
            Dialog dialog = owned[0];
            CountDownLatch filtered = new CountDownLatch(1);
            main(instrumentation, () -> {
                ListView list = list(dialog);
                // ALL, DEVICE and LANGUAGE precede the files. Only base starts checked.
                if (list.getCount() != splits.size() + 3 || !list.isItemChecked(3)
                        || list.getCheckedItemCount() != 1) throw new AssertionError("Initial selection");
                count(activity, dialog, 1, splits.size());
                EditText input = (EditText) dialog.findViewById(searchId);
                if (!input.isShown()) throw new AssertionError("Search hidden");
                list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                    @Override public void onLayoutChange(View view, int l, int t, int r, int b,
                            int oldL, int oldT, int oldR, int oldB) {
                        view.removeOnLayoutChangeListener(this);
                        filtered.countDown();
                    }
                });
                input.setText("  config.EN  ");
            });
            if (!filtered.await(5, TimeUnit.SECONDS)) throw new AssertionError("Filter layout timed out");
            instrumentation.waitForIdleSync();
            main(instrumentation, () -> {
                ListView list = list(dialog);
                View row = list.getChildAt(0);
                if (list.getCount() != 1 || !splits.get(splits.size() - 1).equals(list.getItemAtPosition(0))
                        || !(row instanceof TextView) || !row.isShown()
                        || !splits.get(splits.size() - 1).contentEquals(((TextView) row).getText())
                        || list.isItemChecked(0) || dialog.findViewById(emptyId).isShown())
                    throw new AssertionError("Expected just the unchecked English split");
                list.performItemClick(row, 0, list.getItemIdAtPosition(0));
                if (!list.isItemChecked(0) || !((Checkable) row).isChecked())
                    throw new AssertionError("Filtered click did not check the row");
                count(activity, dialog, 2, splits.size());
                ((EditText) dialog.findViewById(searchId)).setText("no-such-file");
            });
            instrumentation.waitForIdleSync();
            main(instrumentation, () -> {
                if (list(dialog).getCount() != 0 || !dialog.findViewById(emptyId).isShown()
                        || !ok(dialog).isEnabled()) throw new AssertionError("Wrong empty result state");
                count(activity, dialog, 2, splits.size());
                ((EditText) dialog.findViewById(searchId)).setText("");
            });
            instrumentation.waitForIdleSync();
            main(instrumentation, () -> {
                ListView list = list(dialog);
                if (dialog.findViewById(emptyId).isShown() || list.getCount() != splits.size() + 3
                        || list.isItemChecked(0) || !list.isItemChecked(1) || !list.isItemChecked(2))
                    throw new AssertionError("Clearing search must restore device and language checks only");
                for (int i = 0; i < splits.size(); i++) {
                    boolean selected = i == 0 || i == splits.size() - 1;
                    if (!splits.get(i).equals(list.getItemAtPosition(i + 3))
                            || list.isItemChecked(i + 3) != selected)
                        throw new AssertionError("Wrong restored split: " + splits.get(i));
                }
                count(activity, dialog, 2, splits.size());
                ok(dialog).performClick();
            });
            instrumentation.waitForIdleSync();
            if (!callbacks.equals(Arrays.asList(Uri.EMPTY, splits.subList(1, splits.size() - 1))))
                throw new AssertionError("Unexpected confirmation: " + callbacks);
        } finally {
            main(instrumentation, () -> { if (owned[0] != null) owned[0].dismiss(); });
            instrumentation.waitForIdleSync();
        }
    }

    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        scenario(instrumentation, activity, "exact beats feature",
                new String[]{"aaa_feature.apk", "base.apk", "config.fr.apk"}, 1, false);
        scenario(instrumentation, activity, "nested uppercase",
                new String[]{"aaa_feature.apk", "nested/BASE.APK", "config.fr.apk"}, 1, false);
        scenario(instrumentation, activity, "backslash leaf",
                new String[]{"aaa_feature.apk", "nested\\BASE.APK", "config.fr.apk"}, 1, false);
        scenario(instrumentation, activity, "first legacy fallback",
                new String[]{"aaa_feature.apk", "bbb_feature.apk", "config.fr.apk"}, 0, false);
        scenario(instrumentation, activity, "no heuristic match",
                new String[]{"config.fr.apk", "split_config.de.apk"}, -1, true);
        scenario(instrumentation, activity, "single base headers",
                new String[]{"base.apk"}, 0, true);
        scenario(instrumentation, activity, "first exact only",
                new String[]{"base.apk", "nested/BASE.APK"}, 0, false);
        search(instrumentation, activity);
    }
}
