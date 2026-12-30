package com.abdurazaaqmohammed.AntiSplit.main;

import android.annotation.SuppressLint;
import android.content.DialogInterface;
import android.content.res.Resources;
import android.net.Uri;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.CheckedTextView;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.abdurazaaqmohammed.AntiSplit.R;
import com.abdurazaaqmohammed.utils.BackgroundTask;
import com.abdurazaaqmohammed.utils.CompareUtils;
import com.abdurazaaqmohammed.utils.DeviceSpecsUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class SplitPicker {
    private static final int SEARCH_THRESHOLD = 10;

    public interface Listener {
        void onSplitsSelected(Uri archiveUri, List<String> excludedSplits);
    }

    private enum Group {
        ALL(R.string.all), DEVICE(R.string.for_device), ARCHITECTURE(R.string.arch_for_device),
        DENSITY(R.string.dpi_for_device), LANGUAGE(R.string.lang_for_device);

        final int label;

        Group(int label) { this.label = label; }
    }

    private final MainActivity activity;
    private final DeviceSpecsUtil deviceSpecs;
    private final Resources resources;
    private final Uri archiveUri;
    private final Listener listener;
    private final List<Group> groups = new ArrayList<>();

    private String[] itemNames;
    private boolean[] checkedItems;
    private DeviceSpecsUtil.Selection selection;
    private String[] searchNames;
    private TextView selectionTitle;

    public SplitPicker(MainActivity activity, DeviceSpecsUtil deviceSpecs,
            Uri archiveUri, Listener listener) {
        this.activity = activity;
        this.deviceSpecs = deviceSpecs;
        this.resources = activity.getResources();
        this.archiveUri = archiveUri;
        this.listener = listener;
    }

    public void show() {
        activity.setProgressVisible(true);
        BackgroundTask.submit(this::loadSplits, activity.getHandler(),
                this::showDialog, error -> {
                    releaseArchive();
                    activity.setProgressVisible(false);
                    activity.reportError(error);
                });
    }

    private void loadSplits() throws Exception {
        List<String> splits = deviceSpecs.getListOfSplits(archiveUri);
        Collections.sort(splits, CompareUtils::compareByName);
        selection = deviceSpecs.selectionFor(splits);
        prepareItems(splits);
    }

    private void prepareItems(List<String> splits) {
        for (Group group : Group.values()) {
            int count = 0;
            for (String split : splits)
                if (matches(group, split)) count++;
            // A preset that selects every file duplicates Select all.
            if (count > 0 && (group == Group.ALL || count < splits.size())) groups.add(group);
        }
        itemNames = new String[groups.size() + splits.size()];
        checkedItems = new boolean[itemNames.length];
        for (int i = 0; i < groups.size(); i++)
            itemNames[i] = resources.getString(groups.get(i).label);
        for (int i = 0; i < splits.size(); i++)
            itemNames[groups.size() + i] = splits.get(i);
        if (splits.size() >= SEARCH_THRESHOLD) {
            searchNames = new String[itemNames.length];
            for (int i = groups.size(); i < itemNames.length; i++)
                searchNames[i] = itemNames[i].toLowerCase(Locale.ROOT);
        }
    }

    // AppCompat creates the title container after create() and supplies its own layout parameters.
    @SuppressLint("InflateParams")
    private View createSearchHeader(MaterialAlertDialogBuilder builder) {
        View header = LayoutInflater.from(builder.getContext()).inflate(R.layout.split_search, null);
        selectionTitle = header.findViewById(R.id.split_title);
        builder.setCustomTitle(header);
        return header;
    }

    private AlertDialog showDialog() {
        if (activity.isFinishing() || activity.isDestroyed())
            return null;

        activity.setProgressVisible(false);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity);
        SplitAdapter adapter = new SplitAdapter();
        View header = searchNames == null ? null : createSearchHeader(builder);
        if (header == null) builder.setTitle(R.string.select_splits);
        AlertDialog dialog = builder.setAdapter(adapter, null)
                .setPositiveButton(android.R.string.ok, (d, which) -> onConfirmed())
                .setNegativeButton(R.string.cancel, (d, which) -> releaseArchive())
                .setOnCancelListener(d -> releaseArchive())
                .create();
        DialogStyler.show(activity, dialog, header != null);
        if (dialog.isShowing()) {
            ListView list = dialog.getListView();
            list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
            list.setOnItemClickListener((parent, row, position, id) ->
                    onItemChecked(dialog, adapter.index(position), list.isItemChecked(position), adapter.filtered));
            if (header != null) bindSearch(dialog, header, adapter);
            checkBaseApk(dialog);
            updateConfirmation(dialog);
        } else
            releaseArchive();
        return dialog;
    }

    private void bindSearch(AlertDialog dialog, View header, SplitAdapter adapter) {
        // AppCompat does not check custom titles for text editors.
        if (dialog.getWindow() != null) {
            dialog.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        ListView list = dialog.getListView();
        EditText search = header.findViewById(R.id.split_search_field);
        View empty = header.findViewById(R.id.split_no_results);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable s) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                list.clearChoices();
                adapter.filter(s.toString().trim().toLowerCase(Locale.ROOT));
                if (!adapter.filtered) syncHeaders(list);
                for (int p = 0; p < adapter.getCount(); p++)
                    if (checkedItems[adapter.index(p)]) list.setItemChecked(p, true);
                list.setSelection(0);
                empty.setVisibility(adapter.getCount() == 0 ? View.VISIBLE : View.GONE);
            }
        });
    }

    private final class SplitAdapter extends BaseAdapter {
        private final int[] results = new int[itemNames.length];
        private int count = itemNames.length;
        private boolean filtered;

        void filter(String query) {
            filtered = !query.isEmpty();
            count = itemNames.length;
            if (filtered) {
                // Hide global presets so they cannot change unseen rows during search.
                count = 0;
                for (int i = groups.size(); i < itemNames.length; i++)
                    if (searchNames[i].contains(query)) results[count++] = i;
            }
            notifyDataSetChanged();
        }

        int index(int position) { return filtered ? results[position] : position; }
        @Override public int getCount() { return count; }
        @Override public String getItem(int position) { return itemNames[index(position)]; }
        @Override public long getItemId(int position) { return index(position); }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            CheckedTextView row = (CheckedTextView) recycled;
            if (row == null) row = (CheckedTextView) LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.split_choice, parent, false);
            row.setText(getItem(position));
            return row;
        }
    }

    private void onItemChecked(AlertDialog dialog, int which, boolean isChecked, boolean filtered) {
        ListView listView = dialog.getListView();
        checkedItems[which] = isChecked;
        if (which < groups.size()) {
            Group group = groups.get(which);
            for (int i = groups.size(); i < checkedItems.length; i++) {
                boolean match = matches(group, itemNames[i]);
                // The device preset replaces the selection. Category toggles only change matches.
                if (match || group == Group.DEVICE)
                    setChecked(listView, i, isChecked && match);
            }
        }
        if (!filtered) syncHeaders(listView);
        updateConfirmation(dialog);
    }

    private void updateConfirmation(AlertDialog dialog) {
        int selected = 0;
        for (int i = groups.size(); i < checkedItems.length; i++)
            if (checkedItems[i]) selected++;
        String title = resources.getString(R.string.split_selection_count,
                resources.getString(R.string.select_splits), selected, checkedItems.length - groups.size());
        if (selectionTitle != null) selectionTitle.setText(title);
        else dialog.setTitle(title);
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(selected > 0);
    }

    private boolean matches(Group header, String name) {
        switch (header) {
            case ALL: return true;
            case DEVICE: return selection.includes(name);
            case ARCHITECTURE: return selection.architecture(name);
            case DENSITY: return selection.density(name);
            case LANGUAGE: return selection.language(name);
            default: throw new IllegalArgumentException("Unknown split group");
        }
    }

    private void setChecked(ListView listView, int index, boolean checked) {
        if (checkedItems[index] != checked)
            listView.setItemChecked(index, checkedItems[index] = checked);
    }

    private void syncHeaders(ListView listView) {
        for (int header = 0; header < groups.size(); header++) {
            setChecked(listView, header, groupChecked(groups.get(header)));
        }
    }

    private boolean groupChecked(Group header) {
        for (int i = groups.size(); i < checkedItems.length; i++) {
            if (matches(header, itemNames[i])) {
                if (!checkedItems[i]) return false;
            } else if (header == Group.DEVICE && checkedItems[i]) {
                return false; // The device preset must match exactly.
            }
        }
        return true;
    }

    private void checkBaseApk(AlertDialog dialog) {
        ListView listView = dialog.getListView();
        int base = -1;
        for (int i = groups.size(); i < itemNames.length; i++) {
            if ("base.apk".equalsIgnoreCase(DeviceSpecsUtil.leaf(itemNames[i]))) {
                base = i;
                break;
            }
            if (base < 0 && DeviceSpecsUtil.isBaseApk(itemNames[i])) base = i;
        }
        if (base >= 0) setChecked(listView, base, true);
        syncHeaders(listView);
    }

    private void releaseArchive() {
        BackgroundTask.submit(deviceSpecs::release);
    }

    private void onConfirmed() {
        List<String> excludedSplits = new ArrayList<>();
        for (int i = groups.size(); i < checkedItems.length; i++) {
            if (!checkedItems[i])
                excludedSplits.add(itemNames[i]);
        }
        listener.onSplitsSelected(archiveUri, excludedSplits);
    }
}
