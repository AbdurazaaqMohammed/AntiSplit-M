package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.View;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.PopupMenu;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/** Programmatic semantics and sort/filter checks. Does not verify TalkBack behavior. */
public final class PickerAccessibilityTest {
    private static int id(Activity activity, String type, String name) {
        int value = activity.getResources().getIdentifier(name, type, activity.getPackageName());
        if (value == 0) throw new AssertionError("Missing resource: " + name);
        return value;
    }

    private static void checked(Menu menu, int selected) {
        int count = 0;
        for (int i = 0; i < menu.size(); i++) {
            if (!menu.getItem(i).isCheckable()) throw new AssertionError("Sort item is not checkable");
            if (menu.getItem(i).isChecked()) {
                count++;
                if (menu.getItem(i).getItemId() != selected)
                    throw new AssertionError("Wrong active sort option");
            }
        }
        if (count != 1) throw new AssertionError("Expected exactly one active sort option");
    }

    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        Throwable[] failure = new Throwable[1];
        instrumentation.runOnMainSync(() -> {
            PopupMenu popup = null;
            try {
                ClassLoader loader = activity.getClassLoader();
                LayoutInflater inflater = activity.getLayoutInflater();
                View settingsView = inflater.inflate(id(activity, "layout", "settings_dialog"), null);
                Class<?> dropdown = Class.forName(
                        "com.google.android.material.textfield.MaterialAutoCompleteTextView", true, loader);
                for (String name : new String[]{"auto_complete_tv", "auto_complete_tv2"}) {
                    if (!dropdown.isInstance(settingsView.findViewById(id(activity, "id", name))))
                        throw new AssertionError("Dropdown is not MaterialAutoCompleteTextView: " + name);
                }
                View row = inflater.inflate(id(activity, "layout", "list_item"), null);
                View icon = row.findViewById(id(activity, "id", "icon_view"));
                if (icon.getImportantForAccessibility() != View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        || icon.getContentDescription() != null)
                    throw new AssertionError("App icon is not decorative");

                String prefix = "com.abdurazaaqmohammed.AntiSplit.main.";
                Class<?> settingsClass = Class.forName(prefix + "AppSettings", true, loader);
                Object settings = settingsClass.getConstructor().newInstance();
                Class<?> infoClass = Class.forName(prefix + "AppInfo", true, loader);
                List<Object> apps = new ArrayList<>();
                java.lang.reflect.Constructor<?> info = infoClass.getConstructor(
                        String.class, String.class, long.class, long.class);
                apps.add(info.newInstance("Match Alpha", "dev.picker.alpha", 10L, 30L));
                apps.add(info.newInstance("Match Beta", "dev.picker.beta", 30L, 10L));
                apps.add(info.newInstance("Other", "dev.picker.other", 20L, 20L));
                Class<?> adapterClass = Class.forName(prefix + "AppListArrayAdapter", true, loader);
                BaseAdapter adapter = (BaseAdapter) adapterClass.getConstructor(
                        android.content.Context.class, List.class, boolean.class)
                        .newInstance(activity, apps, false);
                Method filter = adapterClass.getMethod("filter", CharSequence.class);
                // Keep the query visible while exercising the real adapter and sort listener.
                View searchView = inflater.inflate(id(activity, "layout", "dialog_search"), null);
                EditText search = searchView.findViewById(id(activity, "id", "search_bar"));
                search.addTextChangedListener(new TextWatcher() {
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    public void afterTextChanged(Editable s) {}
                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        try { filter.invoke(adapter, s); }
                        catch (Exception error) { throw new AssertionError(error); }
                    }
                });
                Class<?> pickerClass = Class.forName(prefix + "InstalledAppsPicker", true, loader);
                Class<?> listener = Class.forName(pickerClass.getName() + "$Listener", true, loader);
                Object picker = pickerClass.getConstructors()[0].newInstance(activity, settings,
                        Proxy.newProxyInstance(loader, new Class<?>[]{listener}, (p, m, args) -> {
                            throw new AssertionError("Unexpected app selection");
                        }));
                Field appField = pickerClass.getDeclaredField("apps");
                appField.setAccessible(true);
                appField.set(picker, apps);
                Method show = pickerClass.getDeclaredMethod("showSortMenu", View.class, adapterClass);
                show.setAccessible(true);
                View anchor = activity.findViewById(id(activity, "id", "fromAppsButton"));
                int[] options = {id(activity, "id", "sort_name"), id(activity, "id", "date_updated"),
                        id(activity, "id", "date_install")};
                Field mode = settingsClass.getField("sortMode");
                Field packageName = infoClass.getField("packageName");
                String[] first = {"dev.picker.alpha", "dev.picker.beta", "dev.picker.alpha"};
                for (String query : new String[]{"Match", "no matches here"}) {
                    search.setText(query);
                    for (int initial = 0; initial < options.length; initial++) {
                        mode.setInt(settings, initial);
                        popup = (PopupMenu) show.invoke(picker, anchor, adapter);
                        checked(popup.getMenu(), options[initial]);
                        int next = (initial + 1) % options.length;
                        if (!popup.getMenu().performIdentifierAction(options[next], 0))
                            throw new AssertionError("Sort action was not handled");
                        checked(popup.getMenu(), options[next]);
                        if (mode.getInt(settings) != next || !query.contentEquals(search.getText())
                                || adapter.getCount() != (query.equals("Match") ? 2 : 0))
                            throw new AssertionError("Sort lost the query or filtered results");
                        if (adapter.getCount() > 0
                                && !first[next].equals(packageName.get(adapter.getItem(0))))
                            throw new AssertionError("Filtered results have the wrong order");
                        popup.dismiss();
                        popup = (PopupMenu) show.invoke(picker, anchor, adapter);
                        checked(popup.getMenu(), options[next]);
                        popup.dismiss();
                        popup = null;
                    }
                }
            } catch (Throwable error) {
                failure[0] = error;
            } finally {
                if (popup != null) popup.dismiss();
            }
        });
        instrumentation.waitForIdleSync();
        if (failure[0] instanceof Error) throw (Error) failure[0];
        if (failure[0] != null) throw new Exception("Picker accessibility check failed", failure[0]);
    }
}
