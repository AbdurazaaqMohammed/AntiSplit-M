package com.abdurazaaqmohammed.AntiSplit.main;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.text.TextUtils;

import com.abdurazaaqmohammed.utils.BackgroundTask;
import com.abdurazaaqmohammed.utils.ApkInput;
import com.abdurazaaqmohammed.utils.UriNames;
import com.abdurazaaqmohammed.utils.DeviceSpecsUtil;
import com.reandroid.Merger;
import com.reandroid.apk.ApkBundle;
import com.reandroid.apk.ApkModule;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

public final class MergeController {

    public interface Listener {
        void onMergeStarted();

        void onMerged(MergedApk apk);

        void onMergeFailed(Throwable error);

        void onBatchFinished(boolean cancelled);
    }

    public static final class MergedApk {
        public final File file;
        public final Uri installUri;
        public final String outputName;
        public final List<Uri> sourceUris;

        MergedApk(File file, Uri installUri, String outputName, List<Uri> sourceUris) {
            this.file = file;
            this.installUri = installUri;
            this.outputName = outputName;
            this.sourceUris = sourceUris;
        }
    }

    private enum Mode {
        ARCHIVE,
        APK_FILES,
        INSTALLED
    }

    private final Activity activity;
    private final AppSettings settings;
    private final DeviceSpecsUtil deviceSpecs;
    private final MyAPKLogger logger;
    private final OutputNaming naming;
    private final Handler handler;
    private final Listener listener;

    private boolean running;
    private volatile boolean cancelled;
    private Thread worker;
    private File activeDirectory;

    public MergeController(Activity activity, AppSettings settings,
            DeviceSpecsUtil deviceSpecs, MyAPKLogger logger, OutputNaming naming,
            Handler handler, Listener listener) {
        this.activity = activity;
        this.settings = settings;
        this.deviceSpecs = deviceSpecs;
        this.logger = logger;
        this.naming = naming;
        this.handler = handler;
        this.listener = listener;
    }

    // The executor is shared with saves. Never interrupt it after this job returns.
    public synchronized void cancel() {
        if (!running) return;
        cancelled = true;
        if (worker != null) worker.interrupt();
    }

    private void finish(Throwable error) {
        running = false;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (!cancelled && error != null) listener.onMergeFailed(error);
        listener.onBatchFinished(cancelled);
    }

    public void mergeArchive(Uri archive, List<String> excludedSplits) {
        submit(Mode.ARCHIVE, Collections.singletonList(archive), excludedSplits, null);
    }

    public void mergeSelection(List<Uri> files) {
        submit(Mode.APK_FILES, files, null, null);
    }

    private boolean allApks(List<Uri> files) {
        for (Uri uri : files) {
            String name = UriNames.displayName(activity, uri);
            if (name != null && name.toLowerCase(java.util.Locale.ROOT).endsWith(".apk"))
                continue;
            try {
                if (!"application/vnd.android.package-archive".equals(
                        activity.getContentResolver().getType(uri))) return false;
            } catch (SecurityException | IllegalArgumentException unavailable) {
                // Unknown metadata must not bypass per-archive error handling.
                return false;
            }
        }
        return true;
    }

    public void mergeInstalledApp(String packageName) {
        submit(Mode.INSTALLED, Collections.<Uri>emptyList(), null, packageName);
    }

    private void submit(final Mode mode, final List<Uri> sources,
            final List<String> excludedSplits, final String packageName) {
        if (running)
            return;
        cancelled = false;
        running = true;
        // All submissions come from the UI. Reset the log before the worker can write to it.
        listener.onMergeStarted();

        BackgroundTask.submit(
                () -> runBatch(mode, sources, excludedSplits, packageName),
                handler,
                () -> finish(null), this::finish);
    }

    private void runBatch(Mode mode, List<Uri> sources, List<String> excludedSplits,
            String packageName) throws Exception {
        synchronized (this) {
            worker = Thread.currentThread();
        }
        try {
            if (cancelled) return;
            if (mode == Mode.INSTALLED)
                mergeInstalledAppInternal(packageName);
            else if (mode == Mode.APK_FILES && allApks(sources))
                mergeApkFilesInternal(sources);
            else
                ArchiveBatch.run(sources, archive -> {
                    try {
                        mergeArchiveInternal(archive, excludedSplits);
                    } finally {
                        deviceSpecs.release();
                        cleanWorkingDirectory(null);
                    }
                }, () -> cancelled, error -> handler.post(() -> {
                    if (!cancelled && !activity.isFinishing() && !activity.isDestroyed())
                        listener.onMergeFailed(error);
                }));
        } finally {
            synchronized (this) {
                worker = null;
                Thread.interrupted(); // Do not propagate cancellation to the next queued task.
            }
            deviceSpecs.release();
            cleanWorkingDirectory(null);
        }
    }

    private void mergeArchiveInternal(Uri archive, List<String> excludedSplits) throws Exception {
        List<String> splitsToExclude = excludedSplits;
        if (splitsToExclude == null && settings.selectSplitsForDevice)
            splitsToExclude = deviceSpecs.getSplitsForDevice(archive);

        MergedApk result = mergeArchiveOnce(archive, splitsToExclude);
        if (result != null)
            postMerged(result);
    }

    private MergedApk mergeArchiveOnce(Uri archive, List<String> splitsToExclude) throws Exception {
        Merger merger = new Merger(newWorkingDirectory(), deviceSpecs, activity,
                activity.getResources(), logger, settings.compressionLevel);
        File merged = merger.run(archive, splitsToExclude, settings.signApk, settings.force);
        if (merged == null)
            return null;
        return new MergedApk(merged, merger.getSignedApkUri(),
                naming.forArchive(archive), Collections.singletonList(archive));
    }

    private void mergeApkFilesInternal(List<Uri> apkFiles) throws Exception {
        if (apkFiles == null || apkFiles.isEmpty())
            throw new IOException("No APK files selected");

        File workingDirectory = newWorkingDirectory();
        Merger merger = new Merger(workingDirectory, deviceSpecs, activity,
                activity.getResources(), logger, settings.compressionLevel);
        File merged;
        try (ApkBundle bundle = new ApkBundle(settings.compressionLevel)) {
            bundle.setAPKLogger(logger);
            for (int i = 0; i < apkFiles.size(); i++) {
                ApkModule module = ApkInput.open(activity, apkFiles.get(i),
                        workingDirectory, "module_" + i);
                try {
                    module.setAPKLogger(logger);
                    bundle.addModule(module);
                } catch (RuntimeException | Error failure) {
                    try {
                        module.close();
                    } catch (IOException | RuntimeException | Error cleanup) {
                        if (cleanup != failure) failure.addSuppressed(cleanup);
                    }
                    throw failure;
                }
            }
            merged = merger.run(bundle, settings.signApk, settings.force);
            if (merged == null)
                return;
        }
        postMerged(new MergedApk(merged, merger.getSignedApkUri(),
                naming.forApkFiles(apkFiles), apkFiles));
    }

    private void mergeInstalledAppInternal(String packageName) throws Exception {
        if (TextUtils.isEmpty(packageName))
            throw new IOException("No package selected");

        PackageInfo info = activity.getPackageManager().getPackageInfo(packageName, 0);
        ApplicationInfo app = info.applicationInfo;
        if (Build.VERSION.SDK_INT < 21 || app == null || app.sourceDir == null
                || app.splitSourceDirs == null || app.splitSourceDirs.length == 0)
            throw new java.io.FileNotFoundException("Installed splits unavailable");

        Merger merger = new Merger(newWorkingDirectory(), deviceSpecs, activity,
                activity.getResources(), logger, settings.compressionLevel);
        try (ApkBundle bundle = new ApkBundle(settings.compressionLevel)) {
            // PackageManager can grant read access to the APKs without allowing
            // directory listing. Only include files belonging to this install.
            bundle.addModule(ApkModule.loadApkFile(new File(app.sourceDir), "base"));
            for (int i = 0; i < app.splitSourceDirs.length; i++) {
                File split = new File(app.splitSourceDirs[i]);
                bundle.addModule(ApkModule.loadApkFile(split, "split_" + i));
            }
            File merged = merger.run(bundle, settings.signApk, settings.force);
            if (merged == null)
                return;
            postMerged(new MergedApk(merged, merger.getSignedApkUri(),
                    naming.forInstalledApp(packageName), Collections.<Uri>emptyList()));
        }
    }

    private File newWorkingDirectory() throws IOException {
        cleanWorkingDirectory(null);
        File directory = new File(activity.getCacheDir(), "merge_" + java.util.UUID.randomUUID());
        if (!directory.mkdir())
            throw new IOException("Unable to create working directory");
        activeDirectory = directory;
        return directory;
    }

    private void cleanWorkingDirectory(File keep) {
        if (activeDirectory == null)
            return;
        File[] files = activeDirectory.listFiles();
        if (files != null) {
            for (File file : files)
                if (!file.equals(keep))
                    file.delete();
        }
        if (keep == null)
            activeDirectory.delete();
        activeDirectory = null;
    }

    private void postMerged(final MergedApk apk) {
        if (cancelled) return;
        cleanWorkingDirectory(apk.file);
        handler.post(() -> {
            if (cancelled || activity.isFinishing() || activity.isDestroyed()) {
                apk.file.delete();
                apk.file.getParentFile().delete();
            } else {
                listener.onMerged(apk);
            }
        });
    }
}
