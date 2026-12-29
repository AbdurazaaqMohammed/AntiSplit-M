package com.abdurazaaqmohammed.AntiSplit.main;

import static com.abdurazaaqmohammed.utils.LegacyUtils.aboveSdk20;

import static android.content.Context.DOWNLOAD_SERVICE;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.Window;
import android.widget.TextView;
import android.widget.Toast;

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
import com.abdurazaaqmohammed.utils.UriNames;
import com.github.paul035.LocaleHelper;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.color.MaterialColors;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    static final int REQUEST_OPEN_ARCHIVE = 1;
    static final int REQUEST_SAVE_AS = 2;
    static final int REQUEST_STORAGE_PERMISSION = 9;
    static final int REQUEST_UPDATE_PERMISSION = 10;

    public long downloadId;
    public Runnable checkUpdateAfterStoragePermission;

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
    private TextView nextResult;
    private MergeResults<MergeController.MergedApk> results;

    // Retain completed work across theme and language changes, never in a saved-state Bundle.
    public static final class ResultState extends ViewModel {
        final MergeResults<MergeController.MergedApk> results = new MergeResults<>();
        int status;
        String log;
        String error;
    }

    private final ArrayDeque<MergeController.MergedApk> saveQueue = new ArrayDeque<>();
    private MergeController.MergedApk activeSave;
    private File pendingSaveFile;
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

        ResultState retained = new ViewModelProvider(this).get(ResultState.class);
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
            if (retained.error != null && !retained.error.isEmpty()) {
                TextView error = findViewById(R.id.errorField);
                error.setText(retained.error);
                error.setVisibility(View.VISIBLE);
            }
            renderStatus();
        }

        BackgroundTask.submit(() -> FileUtils.cleanOldJobs(getCacheDir()));

        if (settings.checkForUpdates)
            UpdateUtil.checkForUpdates(false, this);

        handleIntent(getIntent());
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
            if (activeSave != null)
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
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_archive_picker, Toast.LENGTH_LONG).show();
        }
    }

    private void showInstalledAppsPicker() {
        new InstalledAppsPicker(this, settings, merger::mergeInstalledApp).show();
    }

    private void handleIntent(Intent intent) {
        if (intent == null)
            return;

        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = getStreamExtra(intent);
            if (uri != null)
                handleSingleUri(uri);
        } else if (Intent.ACTION_VIEW.equals(action)) {
            if (intent.getData() != null)
                handleSingleUri(intent.getData());
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            List<Uri> uris = getStreamExtras(intent);
            if (uris != null && !uris.isEmpty())
                handleSelection(uris);
        }

        intent.setAction(null);
        intent.setData(null);
        intent.replaceExtras(new Bundle());
    }

    private Uri getStreamExtra(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            return intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        return intent.getParcelableExtra(Intent.EXTRA_STREAM);
    }

    private ArrayList<Uri> getStreamExtras(Intent intent) {
        if (!intent.hasExtra(Intent.EXTRA_STREAM))
            return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
        return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
    }

    private void handleSingleUri(Uri uri) {
        startArchiveMerge(uri);
    }

    private void handleSelection(List<Uri> uris) {
        if (uris.isEmpty())
            return;
        if (uris.size() == 1) {
            handleSingleUri(uris.get(0));
            return;
        }

        merger.mergeSelection(uris);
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
            clearLog();
            results.beginBatch();
            merging = true;
            batchStatus = R.string.expressive_working;
            cancelButton.setEnabled(true);
            renderStatus();
        }

        @Override
        public void onMerged(MergeController.MergedApk mergedApk) {
            if (isFinishing() || isDestroyed())
                return;
            results.add(mergedApk);
            saveQueue.add(mergedApk);
            saveNextApk();
        }

        @Override
        public void onMergeFailed(Throwable error) {
            batchStatus = R.string.merge_failed_title;
            errors.show(error);
        }

        @Override
        public void onBatchFinished(boolean cancelled) {
            merging = false;
            if (batchStatus == R.string.merge_failed_title) {
                if (results.producedOutput()) batchStatus = R.string.expressive_finished_errors;
            } else {
                batchStatus = cancelled || !results.producedOutput()
                        ? R.string.merge_cancelled : R.string.expressive_finished;
            }
            renderStatus();
        }
    };

    private void saveNextApk() {
        if (activeSave == null && !saveQueue.isEmpty())
            startSave(saveQueue.remove(), false);
    }

    private void startSave(MergeController.MergedApk apk, boolean chooseLocation) {
        activeSave = apk;
        renderStatus();
        try {
            if (chooseLocation)
                askForDestination(apk);
            else
                saveMergedApk(apk);
        } catch (RuntimeException e) {
            onSaveFailed(e);
        }
    }

    private void onSaveFailed(Throwable error) {
        errors.showSaveError(error);
        finishSave();
    }

    private void finishSave() {
        activeSave = null;
        saveNextApk();
        if (activeSave == null) renderStatus();
    }

    private void saveMergedApk(MergeController.MergedApk mergedApk) {
        boolean askWhereToSave = settings.saveMode == AppSettings.SAVE_ASK
                || !FileUtils.hasStoragePermission(this);
        if (askWhereToSave)
            askForDestination(mergedApk);
        else
            saveToConfiguredFolder(mergedApk);
    }

    private void askForDestination(MergeController.MergedApk mergedApk) {
        pendingSaveFile = mergedApk.file;
        if (!launchCreateDocument(mergedApk.outputName)) {
            pendingSaveFile = null;
            saveToOutputFolder(mergedApk.file, mergedApk.outputName);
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

    private void saveToConfiguredFolder(final MergeController.MergedApk mergedApk) {
        final int saveMode = settings.saveMode;
        final String outputFolder = settings.outputFolder;
        final List<Uri> sourceUris = mergedApk.sourceUris;
        BackgroundTask.submit(() -> {
            File directory = saveMode == AppSettings.SAVE_NEXT_TO_SOURCE
                    ? naming.preferredDirectory(sourceUris) : null;
            if (directory == null)
                directory = new File(outputFolder);
            writeMergedFile(mergedApk.file, mergedApk.outputName, directory);
        }, handler, this::onSaveFailed);
    }

    private void saveToOutputFolder(final File mergedFile, final String outputName) {
        BackgroundTask.submit(() -> writeMergedFile(mergedFile, outputName,
                        new File(settings.outputFolder)),
                handler, this::onSaveFailed);
    }

    private void writeMergedFile(File mergedFile, String outputName, File directory)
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
            logger.logMessage(rss.getString(R.string.output) + target);
            logger.logMessage(R.string.success_saved);
            handler.post(() -> onSaveSucceeded(target.getName()));
        } finally {
            temp.delete();
        }
    }

    private void onSaveSucceeded(String name) {
        results.saved(activeSave, name == null || name.isEmpty() ? activeSave.outputName : name);
        if (batchStatus == R.string.expressive_finished)
            errors.clearError();
        finishSave();
    }

    private void writeToUri(final File mergedFile, final Uri destination) {
        BackgroundTask.submit(() -> {
            try (java.io.OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                if (output == null)
                    throw new java.io.IOException("Unable to open " + destination);
                FileUtils.copyFile(mergedFile, output);
            }
            String name = UriNames.displayName(this, destination);
            logger.logMessage(R.string.success_saved);
            handler.post(() -> onSaveSucceeded(name));
        }, handler, this::onSaveFailed);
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
            if (resultCode != RESULT_OK || data == null)
                return;
            handlePickedDocuments(data);
            return;
        }

        if (requestCode == REQUEST_SAVE_AS) {
            File mergedFile = pendingSaveFile;
            pendingSaveFile = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null
                    || mergedFile == null) {
                finishSave();
                return;
            }
            writeToUri(mergedFile, data.getData());
        }
    }

    private void handlePickedDocuments(Intent data) {
        ClipData clipData = data.getClipData();
        if (clipData == null) {
            Uri uri = data.getData();
            if (uri == null)
                Toast.makeText(this, R.string.invalid_file, Toast.LENGTH_LONG).show();
            else
                handleSingleUri(uri);
            return;
        }

        List<Uri> uris = new ArrayList<>();
        for (int i = 0; i < clipData.getItemCount(); i++)
            uris.add(clipData.getItemAt(i).getUri());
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
            Runnable download = checkUpdateAfterStoragePermission;
            checkUpdateAfterStoragePermission = null;
            if (granted && download != null)
                download.run();
            return;
        }
        if (requestCode == REQUEST_STORAGE_PERMISSION && !granted)
            settings.saveMode = AppSettings.SAVE_ASK;
    }

    public void checkStoragePerm(int requestCode) {
        if (FileUtils.hasStoragePermission(this))
            return;

        Toast.makeText(this, rss.getString(R.string.grant_storage), Toast.LENGTH_LONG).show();
        if (LegacyUtils.supportsWriteExternalStorage) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                        requestCode);
            return;
        }

        try {
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())), requestCode);
        } catch (ActivityNotFoundException e) {
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                    requestCode);
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override
    protected void onResume() {
        super.onResume();
        if (receiverRegistered)
            return;
        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            registerReceiver(downloadReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else
            registerReceiver(downloadReceiver, filter);
        receiverRegistered = true;
    }

    @Override
    protected void onPause() {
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
        if (isChangingConfigurations()) {
            ResultState retained = new ViewModelProvider(this).get(ResultState.class);
            retained.status = merging ? R.string.merge_cancelled : batchStatus;
            retained.log = logger.getText().toString();
            retained.error = ((TextView) findViewById(R.id.errorField)).getText().toString();
        }
        if (merger != null) merger.cancel();
        if (deviceSpecs != null)
            BackgroundTask.submit(deviceSpecs::release);
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateIllustration();
        if (!settings.systemTheme)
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
            if (id != downloadId)
                return;
            DownloadManager downloadManager =
                    (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (downloadManager == null)
                return;
            Uri uri = downloadManager.getUriForDownloadedFile(id);
            if (uri != null)
                InstallUtil.installApk(MainActivity.this, uri);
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

    private void renderStatus() {
        boolean busy = loading || merging || activeSave != null;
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
        else if (!merging && activeSave != null) label = R.string.saving;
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
        status.setText(label);
        status.setTextColor(MaterialColors.getColor(status, error
                ? com.google.android.material.R.attr.colorError
                : com.google.android.material.R.attr.colorOnSurface));
    }

    void reportError(Throwable error) {
        clearLog();
        batchStatus = R.string.merge_failed_title;
        renderStatus();
        errors.show(error);
    }

    void reportError(CharSequence message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    public AppSettings getSettings() {
        return settings;
    }

    public Handler getHandler() {
        return handler;
    }
}
