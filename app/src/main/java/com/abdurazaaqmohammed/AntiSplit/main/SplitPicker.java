package com.abdurazaaqmohammed.AntiSplit.main;

import android.content.DialogInterface;
import android.content.res.Resources;
import android.net.Uri;
import android.widget.ListView;

import androidx.appcompat.app.AlertDialog;

import com.abdurazaaqmohammed.AntiSplit.R;
import com.abdurazaaqmohammed.utils.BackgroundTask;
import com.abdurazaaqmohammed.utils.CompareUtils;
import com.abdurazaaqmohammed.utils.DeviceSpecsUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class SplitPicker {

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
    }

    private void showDialog() {
        if (activity.isFinishing() || activity.isDestroyed())
            return;

        activity.setProgressVisible(false);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.select_splits)
                .setMultiChoiceItems(itemNames, checkedItems, this::onItemChecked)
                .setPositiveButton(android.R.string.ok, (d, which) -> onConfirmed())
                .setNegativeButton(R.string.cancel, (d, which) -> releaseArchive())
                .setOnCancelListener(d -> releaseArchive())
                .create();
        DialogStyler.show(activity, dialog, false);
        if (dialog.isShowing()) {
            checkBaseApk(dialog);
            updateConfirmation(dialog);
        } else
            releaseArchive();
    }

    private void onItemChecked(DialogInterface dialog, int which, boolean isChecked) {
        ListView listView = ((AlertDialog) dialog).getListView();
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
        syncHeaders(listView);
        updateConfirmation((AlertDialog) dialog);
    }

    private void updateConfirmation(AlertDialog dialog) {
        int selected = 0;
        for (int i = groups.size(); i < checkedItems.length; i++)
            if (checkedItems[i]) selected++;
        dialog.setTitle(resources.getString(R.string.split_selection_count,
                resources.getString(R.string.select_splits), selected, checkedItems.length - groups.size()));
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
