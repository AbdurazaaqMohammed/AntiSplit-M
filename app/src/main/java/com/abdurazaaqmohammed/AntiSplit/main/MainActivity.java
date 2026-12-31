package com.abdurazaaqmohammed.AntiSplit.main;

import static com.abdurazaaqmohammed.utils.LegacyUtils.aboveSdk20;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.BadParcelableException;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.widget.TextView;
import com.abdurazaaqmohammed.utils.UiFeedback;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

import com.abdurazaaqmohammed.AntiSplit.R;
import com.abdurazaaqmohammed.utils.BackgroundTask;
import com.abdurazaaqmohammed.utils.DeviceSpecsUtil;
import com.abdurazaaqmohammed.utils.FileUtils;
import com.abdurazaaqmohammed.utils.InstallUtil;
import com.abdurazaaqmohammed.utils.LegacyUtils;
import com.abdurazaaqmohammed.utils.UpdateUtil;
import com.github.paul035.LocaleHelper;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.color.MaterialColors;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

public class MainActivity extends AppCompatActivity implements UpdateState.Listener {

    static final int REQUEST_OPEN_ARCHIVE = 1;
    static final int REQUEST_SAVE_AS = 2;
    static final int REQUEST_STORAGE_PERMISSION = 9;
    static final int REQUEST_UPDATE_PERMISSION = 10;

    private UpdateState updateState;
    private UpdateState.StatusReader updateStatusReader;
    private boolean updateForeground;
    private Runnable onStorageGranted;

    private Handler handler;
    private Resources rss;
    private AppSettings settings;
    private MyAPKLogger logger;
    private ErrorReporter errors;
    private DeviceSpecsUtil deviceSpecs;
    private OutputNaming naming;
    private MergeController merger;

    private View decodeButton;
    private View fromAppsButton;
    private View progressIndicator;
    private TextView log;
    private TextView logToggle;
    private TextView resultFile;
    private View cancelButton;
    private View copyButton;
    private View installButton;
    private View saveButton;
    private boolean merging;
    private boolean loading;
    private int batchStatus;
    private String archiveProgress;
    private TextView nextResult;
    private MergeResults<MergeController.MergedApk> results;
    private ResultState retained;
    private boolean destroyed;

    // Retain completed work across theme and language changes, never in a saved-state Bundle.
    public static final class ResultState extends ViewModel {
        final MergeResults<MergeController.MergedApk> results = new MergeResults<>();
        int status;
        String log;
        String error;
        final IdentityHashMap<MergeController.MergedApk, Throwable> saveFailures =
                new IdentityHashMap<>();
        String mergeError;
        boolean errorSaveOwned;
        boolean mergeFailed;
        final ArrayDeque<MergeController.MergedApk> saveQueue = new ArrayDeque<>();
        SaveState.Operation activeSave;
        final ArrayDeque<SaveState.Completion> saveMessages = new ArrayDeque<>();
        private WeakReference<MainActivity> saveOwner = new WeakReference<>(null);

        void attach(MainActivity owner) {
            saveOwner = new WeakReference<>(owner);
            notifySaveOwner();
        }

        void detach(MainActivity owner) {
            if (isSaveOwner(owner)) saveOwner.clear();
        }

        boolean isSaveOwner(MainActivity owner) {
            MainActivity current = saveOwner.get();
            return current == owner;
        }

        void notifySaveOwner() {
            MainActivity owner = saveOwner.get();
            if (owner != null) owner.drainSaves();
        }
    }

    private boolean receiverRegistered;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.setLocale(newBase,
                AppSettings.savedLanguage(newBase)));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        handler = new Handler(Looper.getMainLooper());
        rss = getResources();
        settings = AppSettings.load(this);
        setTheme(settings.theme);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);
        applyWindowInsets();
        applySystemBarAppearance();

        retained = new ViewModelProvider(this).get(ResultState.class);
        updateState = new ViewModelProvider(this).get(UpdateState.class);
        updateStatusReader = UpdateState.applicationReader(getApplicationContext());
        results = retained.results;
        batchStatus = retained.status;
        bindViews();
        logger = new MyAPKLogger(handler, rss, settings, log);
        errors = new ErrorReporter(this, handler, rss,
                findViewById(R.id.logField), findViewById(R.id.errorField));
        deviceSpecs = new DeviceSpecsUtil(this, logger);
        naming = new OutputNaming(this, settings);
        merger = new MergeController(this, settings, deviceSpecs, logger, naming, handler,
                mergeListener);

        setupToolbar();
        setupButtons();
        if (batchStatus != 0) {
            logger.restore(retained.log);
            if (!retained.errorSaveOwned && retained.error != null && !retained.error.isEmpty()) {
                TextView error = findViewById(R.id.errorField);
                error.setText(retained.error);
                error.setVisibility(View.VISIBLE);
            }
            renderStatus();
        }

        File cache = getCacheDir();
        Set<File> protectedDirectories = snapshotOutputDirectories(retained);
        BackgroundTask.submit(() -> FileUtils.cleanOldJobs(cache, protectedDirectories));

        if (settings.checkForUpdates)
            UpdateUtil.checkForUpdates(false, this);

        handleIntent(getIntent());
        retained.attach(this);
    }

    private static Set<File> snapshotOutputDirectories(ResultState state) {
        Set<File> directories = new HashSet<>();
        for (MergeController.MergedApk apk : state.results.snapshot())
            protectOutputDirectory(directories, apk);
        if (state.activeSave != null)
            protectOutputDirectory(directories, state.activeSave.apk);
        for (MergeController.MergedApk apk : state.saveQueue)
            protectOutputDirectory(directories, apk);
        return Collections.unmodifiableSet(directories);
    }

    private static void protectOutputDirectory(Set<File> directories,
            MergeController.MergedApk apk) {
        File parent = apk.file.getAbsoluteFile().getParentFile();
        if (parent != null) directories.add(parent);
    }

    private void bindViews() {
        decodeButton = findViewById(R.id.decodeButton);
        fromAppsButton = findViewById(R.id.fromAppsButton);
        progressIndicator = findViewById(R.id.progressIndicator);
        resultFile = findViewById(R.id.resultFile);
        logToggle = findViewById(R.id.logDetailsButton);
        nextResult = findViewById(R.id.nextResult);
        nextResult.setOnClickListener(v -> {
            results.next();
            renderStatus();
        });
        updateIllustration();
        cancelButton = findViewById(R.id.cancelButton);
        copyButton = findViewById(R.id.copyButton);
        installButton = findViewById(R.id.installButton);
        saveButton = findViewById(R.id.saveButton);
        log = findViewById(R.id.logField);
        logToggle.setOnClickListener(v -> {
            boolean expand = log.getVisibility() != View.VISIBLE;
            log.setVisibility(expand ? View.VISIBLE : View.GONE);
            logToggle.setText(expand ? R.string.hide_log : R.string.show_log);
        });
        TextView error = findViewById(R.id.errorField);
        android.text.TextWatcher detailsWatcher = new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                logToggle.setVisibility(log.length() > 0 ? View.VISIBLE : View.GONE);
                copyButton.setVisibility(log.length() > 0 || error.length() > 0
                        ? View.VISIBLE : View.GONE);
            }

            @Override
            public void afterTextChanged(android.text.Editable text) { }
        };
        log.addTextChangedListener(detailsWatcher);
        error.addTextChangedListener(detailsWatcher);
    }

    private void setupToolbar() {
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.inflateMenu(R.menu.main_menu);
        Drawable settingsIcon = toolbar.getMenu().findItem(R.id.settingsButton).getIcon();
        if (settingsIcon != null)
            DrawableCompat.setTint(settingsIcon,
                    MaterialColors.getColor(toolbar,
                            com.google.android.material.R.attr.colorOnSurfaceVariant));
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.settingsButton) {
                new SettingsSheet(this, settings).show();
                return true;
            }
            return false;
        });
    }

    private void setupButtons() {
        decodeButton.setOnClickListener(v -> openArchivePicker());

        if (aboveSdk20)
            fromAppsButton.setOnClickListener(v -> showInstalledAppsPicker());
        else
            fromAppsButton.setVisibility(View.GONE);

        cancelButton.setOnClickListener(v -> {
            cancelButton.setEnabled(false);
            batchStatus = R.string.merge_cancelling;
            renderStatus();
            merger.cancel();
        });
        copyButton.setOnClickListener(v -> errors.copyLog());
        saveButton.setOnClickListener(v -> {
            if (retained.activeSave != null)
                return;
            MergeController.MergedApk apk = results.current();
            if (apk != null) startSave(apk, true);
        });
        installButton.setOnClickListener(v -> {
            MergeController.MergedApk apk = results.current();
            if (apk != null && apk.installUri != null) InstallUtil.installApk(this, apk.installUri);
        });
    }

    private void openArchivePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(intent, REQUEST_OPEN_ARCHIVE);
        } catch (ActivityNotFoundException | SecurityException e) {
            UiFeedback.show(this, R.string.no_archive_picker);
        }
    }

    private void showInstalledAppsPicker() {
        new InstalledAppsPicker(this, settings, merger::mergeInstalledApp).show();
    }

    private void handleIntent(Intent intent) {
        if (intent == null)
            return;

        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_VIEW.equals(action)
                && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;
        try {
            List<Uri> uris;
            try {
                uris = IncomingFiles.share(intent);
            } catch (BadParcelableException | ClassCastException e) {
                showInvalidFile();
                return;
            }
            handleSelection(uris);
        } finally {
            intent.setAction(null);
            intent.setData(null);
            intent.replaceExtras(new Bundle());
            intent.setClipData(null);
        }
    }

    private void handleSingleUri(Uri uri) {
        startArchiveMerge(uri);
    }

    private void handleSelection(List<Uri> uris) {
        List<Uri> normalized = IncomingFiles.normalize(uris);
        if (normalized == null) {
            showInvalidFile();
            return;
        }
        if (normalized.size() == 1) {
            handleSingleUri(normalized.get(0));
            return;
        }

        merger.mergeSelection(normalized);
    }

    private void showInvalidFile() {
        UiFeedback.show(this, R.string.invalid_file);
    }

    private void startArchiveMerge(Uri archiveUri) {
        if (settings.showDialog)
            new SplitPicker(this, deviceSpecs, archiveUri, merger::mergeArchive).show();
        else
            merger.mergeArchive(archiveUri, null);
    }

    private final MergeController.Listener mergeListener = new MergeController.Listener() {
        @Override
        public void onMergeStarted() {
            if (destroyed || isFinishing() || isDestroyed()) return;
            clearLog();
            results.beginBatch();
            Set<MergeController.MergedApk> remaining = Collections.newSetFromMap(
                    new IdentityHashMap<>());
            remaining.addAll(results.snapshot());
            retained.saveFailures.keySet().retainAll(remaining);
            retained.mergeError = null;
            retained.error = null;
            retained.errorSaveOwned = false;
            retained.mergeFailed = false;
            merging = true;
            archiveProgress = null;
            batchStatus = R.string.expressive_working;
            cancelButton.setEnabled(true);
            renderStatus();
        }

        @Override
        public void onArchiveStarted(int position, int total) {
            if (!merging || batchStatus == R.string.merge_cancelling) return;
            // Keep earlier failures for the final summary while the next archive runs.
            batchStatus = R.string.expressive_working;
            archiveProgress = getString(R.string.merge_batch_progress,
                    getString(R.string.expressive_working), position, total);
            renderStatus();
        }

        @Override
        public void onMerged(MergeController.MergedApk mergedApk) {
            if (destroyed || isFinishing() || isDestroyed())
                return;
            results.add(mergedApk);
            retained.saveQueue.add(mergedApk);
            saveNextApk();
        }

        @Override
        public void onMergeFailed(Throwable error) {
            if (destroyed || isFinishing() || isDestroyed()) return;
            retained.mergeFailed = true;
            retained.mergeError = errors.diagnostic(error, false);
            batchStatus = R.string.merge_failed_title;
            reconcileInlineError();
            errors.showFailureDialog(error, false);
        }

        @Override
        public void onBatchFinished(boolean cancelled) {
            if (destroyed || isFinishing() || isDestroyed()) return;
            merging = false;
            archiveProgress = null;
            if (retained.mergeFailed) {
                batchStatus = results.producedOutput()
                        ? R.string.expressive_finished_errors : R.string.merge_failed_title;
            } else {
                batchStatus = cancelled || !results.producedOutput()
                        ? R.string.merge_cancelled : R.string.expressive_finished;
            }
            renderStatus();
            applySystemThemeIfIdle();
        }
    };

    private void saveNextApk() {
        if (destroyed || isFinishing() || isDestroyed() || !retained.isSaveOwner(this)) return;
        if (retained.activeSave == null && !retained.saveQueue.isEmpty())
            startSave(retained.saveQueue.remove(), false);
    }

    private void startSave(MergeController.MergedApk apk, boolean chooseLocation) {
        if (retained.activeSave != null) return;
        SaveState.Operation operation = new SaveState.Operation(apk);
        retained.activeSave = operation;
        renderStatus();
        try {
            if (chooseLocation || settings.saveMode == AppSettings.SAVE_ASK
                    || !FileUtils.hasStoragePermission(this))
                askForDestination(operation);
            else
                SaveState.writeFolder(getApplicationContext(), retained, operation,
                        settings.saveMode, settings.outputFolder);
        } catch (RuntimeException e) {
            SaveState.complete(retained, operation, null, null, e, false);
        }
    }

    private void drainSaves() {
        if (destroyed || isFinishing() || isDestroyed() || !retained.isSaveOwner(this)) return;
        while (!retained.saveMessages.isEmpty()) {
            SaveState.Completion completion = retained.saveMessages.remove();
            if (completion.error != null) {
                errors.showFailureDialog(completion.error, true);
            } else if (!completion.cancelled) {
                if (completion.outputPath != null)
                    logger.logMessage(rss.getString(R.string.output) + completion.outputPath);
                logger.logMessage(R.string.success_saved);
            }
        }
        saveNextApk();
        renderStatus();
    }

    private void askForDestination(SaveState.Operation operation) {
        operation.waitingForPicker = true;
        if (!launchCreateDocument(operation.apk.outputName)) {
            operation.waitingForPicker = false;
            SaveState.writeFolder(getApplicationContext(), retained, operation,
                    AppSettings.SAVE_TO_FOLDER, settings.outputFolder);
        }
    }

    private boolean launchCreateDocument(String outputName) {
        try {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_TITLE, outputName), REQUEST_SAVE_AS);
            return true;
        } catch (ActivityNotFoundException e) {
            errors.show(R.string.no_file_manager);
            return false;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_STORAGE_PERMISSION
                || requestCode == REQUEST_UPDATE_PERMISSION) {
            handlePermissionResult(requestCode, FileUtils.hasStoragePermission(this));
            return;
        }

        if (requestCode == REQUEST_OPEN_ARCHIVE) {
            if (resultCode != RESULT_OK)
                return;
            handlePickedDocuments(data);
            return;
        }

        if (requestCode == REQUEST_SAVE_AS) {
            if (destroyed || isFinishing() || isDestroyed() || !retained.isSaveOwner(this)) return;
            SaveState.Operation operation = retained.activeSave;
            if (operation == null || !operation.waitingForPicker) return;
            operation.waitingForPicker = false;
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                SaveState.complete(retained, operation, null, null, null, true);
                return;
            }
            try {
                SaveState.writeUri(getApplicationContext(), retained, operation, data.getData());
            } catch (RuntimeException e) {
                SaveState.complete(retained, operation, null, null, e, false);
            }
        }
    }

    private void handlePickedDocuments(Intent data) {
        List<Uri> uris;
        try {
            uris = IncomingFiles.documents(data);
        } catch (BadParcelableException | ClassCastException e) {
            showInvalidFile();
            return;
        }
        handleSelection(uris);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
            @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        boolean granted = grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        handlePermissionResult(requestCode, granted);
    }

    private void handlePermissionResult(int requestCode, boolean granted) {
        if (requestCode == REQUEST_UPDATE_PERMISSION) {
            UpdateState.PendingRequest request = updateState.takePendingRequest();
            if (granted && request != null)
                enqueueUpdate(request);
            return;
        }
        if (requestCode == REQUEST_STORAGE_PERMISSION) {
            Runnable action = onStorageGranted;
            onStorageGranted = null;
            if (granted && action != null && !isFinishing() && !isDestroyed()) action.run();
        }
    }

    void withStoragePermission(Runnable action) {
        onStorageGranted = action;
        checkStoragePerm(REQUEST_STORAGE_PERMISSION);
    }

    private void checkStoragePerm(int requestCode) {
        if (FileUtils.hasStoragePermission(this)) {
            handlePermissionResult(requestCode, true);
            return;
        }

        UiFeedback.show(this, rss.getString(R.string.grant_storage));
        if (LegacyUtils.supportsWriteExternalStorage) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                        requestCode);
            return;
        }

        if (!StoragePermissionRequest.launch(getPackageName(), requestCode,
                this::startActivityForResult)) {
            handlePermissionResult(requestCode, false);
            UiFeedback.show(this, R.string.grant_storage);
        }
    }

    public void requestUpdate(String version, String url) {
        UpdateState.PendingRequest request = new UpdateState.PendingRequest(version, url);
        updateState.setPendingRequest(request);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && FileUtils.doesNotHaveStoragePerm(this)) {
            checkStoragePerm(REQUEST_UPDATE_PERMISSION);
        } else {
            enqueueUpdate(updateState.takePendingRequest());
        }
    }

    private void enqueueUpdate(UpdateState.PendingRequest request) {
        long id = UpdateUtil.enqueueUpdate(this, request.version, request.url);
        if (id > 0) {
            updateState.trackDownload(id);
            if (updateForeground) reconcileUpdate();
        }
    }

    public void updateDownloadFailed() {
        updateState.reportFailure();
    }

    @Override
    public void ready(Uri uri) {
        InstallUtil.installApk(this, uri);
    }

    @Override
    public void failed() {
        UiFeedback.show(this, R.string.update_download_failed);
    }

    private void reconcileUpdate() {
        if (updateForeground) updateState.reconcile(updateStatusReader);
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override
    protected void onResume() {
        super.onResume();
        retained.attach(this);
        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            // DownloadProvider can send from a privileged UID other than the system UID.
            // The receiver validates the tracked ID, then queries DownloadManager.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                registerReceiver(downloadReceiver, filter, Context.RECEIVER_EXPORTED);
            else
                registerReceiver(downloadReceiver, filter);
            receiverRegistered = true;
        }
        updateForeground = true;
        updateState.attach(this);
        reconcileUpdate();
    }

    @Override
    protected void onPause() {
        updateForeground = false;
        updateState.detach(this);
        if (receiverRegistered) {
            try {
                unregisterReceiver(downloadReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            receiverRegistered = false;
        }
        settings.save(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        onStorageGranted = null;
        if (updateState != null) updateState.detach(this);
        if (retained != null) retained.detach(this);
        if (isChangingConfigurations()) {
            retained.status = merging
                    ? (retained.mergeFailed
                            ? (results.producedOutput() ? R.string.expressive_finished_errors
                                    : R.string.merge_failed_title)
                            : R.string.merge_cancelled)
                    : batchStatus;
            retained.log = logger.getText().toString();
            retained.error = ((TextView) findViewById(R.id.errorField)).getText().toString();
        }
        if (errors != null) errors.dispose();
        if (merger != null) merger.cancel();
        if (deviceSpecs != null)
            BackgroundTask.submit(deviceSpecs::release);
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateIllustration();
        applySystemThemeIfIdle();
    }

    private void applySystemThemeIfIdle() {
        // Recreation cancels the worker. Apply the latest system mode after the batch.
        if (!settings.systemTheme || merging)
            return;
        int systemTheme = AppSettings.systemTheme(this);
        if (settings.theme == systemTheme)
            return;
        settings.theme = systemTheme;
        setTheme(systemTheme);
        recreate();
    }

    private final BroadcastReceiver downloadReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            if (id <= 0 || id != updateState.getDownloadId())
                return;
            reconcileUpdate();
        }
    };

    private void applyWindowInsets() {
        View root = findViewById(R.id.main);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void applySystemBarAppearance() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
        }

        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(window, window.getDecorView());
        boolean light = settings.isLightTheme();
        controller.setAppearanceLightStatusBars(light);
        controller.setAppearanceLightNavigationBars(light);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            window.getDecorView().setForceDarkAllowed(false);
    }

    void recreateForSettingsChange(int theme) {
        settings.theme = theme;
        settings.save(this);
        setTheme(theme);
        recreateWithCleanIntent();
    }

    void recreateForLanguageChange() {
        settings.save(this);
        recreateWithCleanIntent();
    }

    private void recreateWithCleanIntent() {
        getIntent().replaceExtras(new Bundle());
        getIntent().setAction("");
        getIntent().setData(null);
        recreate();
    }

    private void clearLog() {
        errors.clear();
        logger.clear();
        log.setVisibility(View.GONE);
        logToggle.setText(R.string.show_log);
    }

    void setProgressVisible(boolean visible) {
        loading = visible;
        renderStatus();
    }

    private void updateIllustration() {
        Configuration config = getResources().getConfiguration();
        boolean compact = config.screenHeightDp < 580 || (batchStatus != 0
                && (config.screenHeightDp < 820 || config.fontScale > 1.15f || results.size() > 1));
        findViewById(R.id.mergeIllustration).setVisibility(compact ? View.GONE : View.VISIBLE);
    }

    private void reconcileInlineError() {
        if (retained.mergeError != null) {
            errors.showInline(retained.mergeError);
            retained.errorSaveOwned = false;
            return;
        }
        for (MergeController.MergedApk apk : results.snapshot()) {
            Throwable failure = retained.saveFailures.get(apk);
            if (failure != null) {
                errors.showInline(errors.diagnostic(failure, true));
                retained.errorSaveOwned = true;
                return;
            }
        }
        if (retained.errorSaveOwned) {
            errors.clearError();
            retained.error = null;
            retained.errorSaveOwned = false;
        }
    }

    private void renderStatus() {
        reconcileInlineError();
        boolean busy = loading || merging || retained.activeSave != null;
        ((MaterialToolbar) findViewById(R.id.toolbar)).getMenu().findItem(R.id.settingsButton)
                .setEnabled(!busy);
        decodeButton.setEnabled(!busy);
        fromAppsButton.setEnabled(!busy);
        cancelButton.setVisibility(merging ? View.VISIBLE : View.GONE);
        updateIllustration();
        MergeController.MergedApk result = busy ? null : results.current();
        installButton.setVisibility(result != null && result.installUri != null ? View.VISIBLE : View.GONE);
        saveButton.setVisibility(result != null ? View.VISIBLE : View.GONE);

        int label = batchStatus;
        if (loading) label = R.string.expressive_loading;
        else if (!merging && retained.activeSave != null) label = R.string.saving;
        else if (batchStatus == R.string.expressive_finished && !retained.saveFailures.isEmpty())
            label = R.string.expressive_finished_errors;
        else if (result != null && batchStatus == R.string.expressive_finished)
            label = results.savedName() == null ? R.string.apk_not_saved : R.string.apk_saved;
        View card = findViewById(R.id.logCard);
        card.setVisibility(label == 0 ? View.GONE : View.VISIBLE);
        if (label == 0) return;
        resultFile.setVisibility(result == null ? View.GONE : View.VISIBLE);
        nextResult.setVisibility(result != null && results.size() > 1 ? View.VISIBLE : View.GONE);
        if (result != null) {
            String savedName = results.savedName();
            String name = savedName == null ? result.outputName : savedName;
            resultFile.setText(batchStatus == R.string.expressive_finished ? name
                    : getString(savedName == null ? R.string.unsaved_file : R.string.saved_file, name));
            if (results.size() > 1)
                nextResult.setText(getString(R.string.next_result, results.position(), results.size()));
        }
        progressIndicator.setVisibility(busy ? View.VISIBLE : View.GONE);
        boolean error = label == R.string.merge_failed_title || label == R.string.expressive_finished_errors;
        TextView status = findViewById(R.id.mergeStatus);
        if (label == R.string.expressive_working && archiveProgress != null)
            status.setText(archiveProgress);
        else
            status.setText(label);
        status.setTextColor(MaterialColors.getColor(status, error
                ? com.google.android.material.R.attr.colorError
                : com.google.android.material.R.attr.colorOnSurface));
    }

    void reportError(Throwable error) {
        clearLog();
        retained.mergeFailed = true;
        retained.mergeError = errors.diagnostic(error, false);
        batchStatus = R.string.merge_failed_title;
        renderStatus();
        errors.showFailureDialog(error, false);
    }

    void reportError(CharSequence message) {
        UiFeedback.show(this, message);
    }

    public AppSettings getSettings() {
        return settings;
    }

    public Handler getHandler() {
        return handler;
    }
}
