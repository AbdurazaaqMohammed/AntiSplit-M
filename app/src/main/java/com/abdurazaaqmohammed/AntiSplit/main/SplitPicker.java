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

    private static final int HEADER_COUNT = 5;
    private static final int INDEX_SELECT_ALL = 0;
    private static final int INDEX_DEVICE_ALL = 1;
    private static final int INDEX_DEVICE_ARCHITECTURE = 2;
    private static final int INDEX_DEVICE_DENSITY = 3;
    private static final int INDEX_DEVICE_LANGUAGE = 4;

    private final MainActivity activity;
    private final DeviceSpecsUtil deviceSpecs;
    private final MyAPKLogger logger;
    private final Resources resources;
    private final Uri archiveUri;
    private final Listener listener;

    private String[] itemNames;
    private boolean[] checkedItems;
    private DeviceSpecsUtil.Selection selection;
    private int splitCount;

    public SplitPicker(MainActivity activity, DeviceSpecsUtil deviceSpecs, MyAPKLogger logger,
            Uri archiveUri, Listener listener) {
        this.activity = activity;
        this.deviceSpecs = deviceSpecs;
        this.logger = logger;
        this.resources = activity.getResources();
        this.archiveUri = archiveUri;
        this.listener = listener;
    }

    public void show() {
        activity.setProgressVisible(true);
        logger.logMessage(R.string.searching);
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
        splitCount = splits.size();

        itemNames = new String[HEADER_COUNT + splitCount];
        checkedItems = new boolean[HEADER_COUNT + splitCount];
        itemNames[INDEX_SELECT_ALL] = resources.getString(R.string.all);
        itemNames[INDEX_DEVICE_ALL] = resources.getString(R.string.for_device);
        itemNames[INDEX_DEVICE_ARCHITECTURE] = resources.getString(R.string.arch_for_device);
        itemNames[INDEX_DEVICE_DENSITY] = resources.getString(R.string.dpi_for_device);
        itemNames[INDEX_DEVICE_LANGUAGE] = resources.getString(R.string.lang_for_device);
        for (int i = 0; i < splitCount; i++)
            itemNames[HEADER_COUNT + i] = splits.get(i);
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
        DialogStyler.show(activity, dialog);
        if (dialog.isShowing())
            checkBaseApk(dialog);
        else
            releaseArchive();
    }

    private void onItemChecked(DialogInterface dialog, int which, boolean isChecked) {
        ListView listView = ((AlertDialog) dialog).getListView();
        checkedItems[which] = isChecked;
        if (which < HEADER_COUNT) {
            for (int i = HEADER_COUNT; i < checkedItems.length; i++) {
                boolean match = matches(which, itemNames[i]);
                // The device preset replaces the selection. Category toggles only change matches.
                if (match || which == INDEX_DEVICE_ALL)
                    setChecked(listView, i, isChecked && match);
            }
        }
        syncHeaders(listView);
    }

    private boolean matches(int header, String name) {
        switch (header) {
            case INDEX_SELECT_ALL: return true;
            case INDEX_DEVICE_ALL: return selection.includes(name);
            case INDEX_DEVICE_ARCHITECTURE: return selection.architecture(name);
            case INDEX_DEVICE_DENSITY: return selection.density(name);
            case INDEX_DEVICE_LANGUAGE: return selection.language(name);
            default: throw new IllegalArgumentException("Unknown split group");
        }
    }

    private void setChecked(ListView listView, int index, boolean checked) {
        if (checkedItems[index] != checked)
            listView.setItemChecked(index, checkedItems[index] = checked);
    }

    private void syncHeaders(ListView listView) {
        for (int header = 0; header < HEADER_COUNT; header++) {
            setChecked(listView, header, groupChecked(header));
        }
    }

    private boolean groupChecked(int header) {
        boolean any = false;
        for (int i = HEADER_COUNT; i < checkedItems.length; i++) {
            if (matches(header, itemNames[i])) {
                if (!checkedItems[i]) return false;
                any = true;
            } else if (header == INDEX_DEVICE_ALL && checkedItems[i]) {
                return false; // The device preset must match exactly.
            }
        }
        return any;
    }

    private void checkBaseApk(AlertDialog dialog) {
        ListView listView = dialog.getListView();
        for (int i = HEADER_COUNT; i < itemNames.length; i++) {
            if (DeviceSpecsUtil.isBaseApk(itemNames[i])) {
                setChecked(listView, i, true);
                syncHeaders(listView);
                return;
            }
        }
    }

    private void releaseArchive() {
        BackgroundTask.submit(deviceSpecs::release);
    }

    private void onConfirmed() {
        List<String> excludedSplits = new ArrayList<>();
        for (int i = HEADER_COUNT; i < checkedItems.length; i++) {
            if (!checkedItems[i])
                excludedSplits.add(itemNames[i]);
        }
        if (excludedSplits.size() == splitCount) {
            releaseArchive();
            activity.reportError(R.string.nothing);
            return;
        }
        listener.onSplitsSelected(archiveUri, excludedSplits);
    }
}
