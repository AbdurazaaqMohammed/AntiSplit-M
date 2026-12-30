package dev.antisplit.regression;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.DialogInterface;
import android.net.Uri;
import android.view.View;
import android.view.Window;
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

    @SuppressWarnings("unchecked")
    private static List<View> roots() throws Exception {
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
            callback = wrapped.invoke(callback);
        }
        return callback instanceof Dialog ? (Dialog) callback : null;
    }

    private static ListView list(Dialog dialog) throws Exception {
        return (ListView) dialog.getClass().getMethod("getListView").invoke(dialog);
    }

    // The unique header and all adapter labels establish ownership before dismissal.
    private static Dialog findOwned(List<View> baseline, String[] names) throws Exception {
        for (View root : roots()) {
            if (baseline.contains(root)) continue;
            Dialog candidate = dialog(root);
            if (candidate == null || !candidate.isShowing()) continue;
            Method getList;
            try { getList = candidate.getClass().getMethod("getListView"); }
            catch (NoSuchMethodException absent) { continue; }
            ListView list = (ListView) getList.invoke(candidate);
            if (list == null || list.getAdapter().getCount() != names.length) continue;
            boolean same = true;
            for (int i = 0; i < names.length; i++)
                if (!names[i].equals(list.getAdapter().getItem(i))) same = false;
            if (same) return candidate;
        }
        return null;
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
        List<View> baseline = new ArrayList<>();
        try {
            main(instrumentation, () -> {
                ClassLoader loader = activity.getClassLoader();
                Class<?> pickerType = Class.forName(
                        "com.abdurazaaqmohammed.AntiSplit.main.SplitPicker", true, loader);
                Class<?> groupType = Class.forName(pickerType.getName() + "$Group", true, loader);
                Class<?> listenerType = Class.forName(pickerType.getName() + "$Listener", true, loader);
                Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{listenerType},
                        (proxy, method, args) -> { throw new AssertionError("Unexpected selection callback"); });
                Constructor<?> constructor = pickerType.getConstructors()[0];
                Object picker = constructor.newInstance(activity, null, Uri.EMPTY, listener);
                List groups = (List) field(picker, "groups");
                groups.add(Enum.valueOf((Class) groupType, "ALL"));
                groups.add(Enum.valueOf((Class) groupType, "DEVICE"));
                Class<?> selectionType = Class.forName(
                        "com.abdurazaaqmohammed.utils.DeviceSpecsUtil$Selection", true, loader);
                Constructor<?> selection = selectionType.getDeclaredConstructor(
                        List.class, String.class, String.class, String.class);
                selection.setAccessible(true);
                set(picker, "selection", selection.newInstance(Arrays.asList(splits), "x86_64", "xxhdpi", "en"));
                set(picker, "itemNames", names);
                set(picker, "checkedItems", checked);
                Method show = pickerType.getDeclaredMethod("showDialog");
                show.setAccessible(true);
                baseline.addAll(roots());
                try { show.invoke(picker); }
                finally { owned[0] = findOwned(baseline, names); }
                if (owned[0] == null) throw new AssertionError(label + ": dialog not shown");
            });
            instrumentation.waitForIdleSync();
            main(instrumentation, () -> {
                Dialog shown = owned[0];
                ListView list = list(shown);
                if (!shown.isShowing() || !list.isShown())
                    throw new AssertionError(label + ": list not visible");
                for (int i = 0; i < names.length; i++) {
                    boolean expected = i == 0 ? splits.length == 1 && selected == 0
                            : i == 1 ? deviceHeader : i - 2 == selected;
                    if (checked[i] != expected || list.isItemChecked(i) != expected)
                        throw new AssertionError(label + ": wrong check at " + names[i]);
                    View row = list.getChildAt(i - list.getFirstVisiblePosition());
                    if (row == null || !row.isShown() || !(row instanceof Checkable)
                            || ((Checkable) row).isChecked() != expected)
                        throw new AssertionError(label + ": visible row check differs at " + names[i]);
                }
                Button ok = (Button) shown.getClass().getMethod("getButton", int.class)
                        .invoke(shown, DialogInterface.BUTTON_POSITIVE);
                if (!ok.isShown() || ok.isEnabled() != (selected >= 0))
                    throw new AssertionError(label + ": wrong OK state");
            });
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
    }
}
