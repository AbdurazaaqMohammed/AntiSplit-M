package com.abdurazaaqmohammed.AntiSplit.main;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import com.abdurazaaqmohammed.utils.BackgroundTask;
import com.abdurazaaqmohammed.utils.FileUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Save work uses only application state. UI delivery belongs to the attached owner. */
final class SaveState {
    static final class Operation {
        final MergeController.MergedApk apk;
        boolean waitingForPicker;

        Operation(MergeController.MergedApk apk) {
            this.apk = apk;
        }
    }

    static final class Completion {
        final String outputPath;
        final Throwable error;
        final boolean cancelled;

        Completion(String outputPath, Throwable error, boolean cancelled) {
            this.outputPath = outputPath;
            this.error = error;
            this.cancelled = cancelled;
        }
    }

    static void complete(MainActivity.ResultState state, Operation operation, String name,
            String path, Throwable error, boolean cancelled) {
        if (state.activeSave != operation) return;
        if (error != null) state.saveFailures.put(operation.apk, error);
        if (error == null && !cancelled) {
            state.saveFailures.remove(operation.apk);
            state.results.saved(operation.apk,
                    name == null || name.isEmpty() ? operation.apk.outputName : name);
        }
        state.activeSave = null;
        state.saveMessages.add(new Completion(path, error, cancelled));
        state.notifySaveOwner();
    }

    static void writeFolder(Context applicationContext, MainActivity.ResultState state,
            Operation operation, int saveMode, String outputFolder) {
        Handler main = new Handler(Looper.getMainLooper());
        List<Uri> sources = operation.apk.sourceUris == null ? null
                : new ArrayList<>(operation.apk.sourceUris);
        BackgroundTask.submit(() -> {
            File directory = saveMode == AppSettings.SAVE_NEXT_TO_SOURCE
                    ? new OutputNaming(applicationContext, new AppSettings())
                            .preferredDirectory(sources) : null;
            if (directory == null) directory = new File(outputFolder);
            File target = writeMergedFile(operation.apk.file, operation.apk.outputName, directory);
            main.post(() -> complete(state, operation, target.getName(), target.toString(),
                    null, false));
        }, main, error -> complete(state, operation, null, null, error, false));
    }

    private static File writeMergedFile(File mergedFile, String outputName, File directory)
            throws Exception {
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new java.io.IOException("Cannot create output folder");
        File temp = File.createTempFile("antisplit_", ".part", directory);
        try {
            FileUtils.copyFile(mergedFile, temp);
            File target = FileUtils.getUnusedFile(new File(directory, outputName));
            if (!target.createNewFile())
                throw new java.io.IOException("Output already exists");
            if (!temp.renameTo(target)) {
                target.delete();
                throw new java.io.IOException("Cannot publish output APK");
            }
            return target;
        } finally {
            temp.delete();
        }
    }

    static void writeUri(Context applicationContext, MainActivity.ResultState state,
            Operation operation, Uri destination) {
        Handler main = new Handler(Looper.getMainLooper());
        BackgroundTask.submit(() -> {
            // Opening a destination in "wt" mode can replace an existing document.
            // Acquire the source first, and keep it open until the destination closes.
            try (java.io.InputStream input = FileUtils.getInputStream(operation.apk.file);
                 java.io.OutputStream output = applicationContext.getContentResolver()
                    .openOutputStream(destination, "wt")) {
                if (output == null)
                    throw new java.io.IOException("Unable to open " + destination);
                FileUtils.copyFile(input, output);
            }
            // Optional provider metadata must not block completion or the shared worker.
            main.post(() -> complete(state, operation, operation.apk.outputName,
                    null, null, false));
        }, main, error -> complete(state, operation, null, null, error, false));
    }
}
