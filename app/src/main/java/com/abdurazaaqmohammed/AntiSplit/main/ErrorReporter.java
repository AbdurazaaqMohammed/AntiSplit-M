package com.abdurazaaqmohammed.AntiSplit.main;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.view.View;
import android.widget.TextView;
import com.abdurazaaqmohammed.utils.UiFeedback;

import androidx.appcompat.app.AlertDialog;

import com.abdurazaaqmohammed.AntiSplit.R;
import com.abdurazaaqmohammed.utils.AppVersion;
import com.abdurazaaqmohammed.utils.FileUtils;
import com.abdurazaaqmohammed.utils.SplitArchive;
import com.reandroid.archive.io.OwnedInflaterInputStream;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.concurrent.atomic.AtomicLong;

public final class ErrorReporter {

    private static final String ISSUE_URL =
            "https://github.com/AbdurazaaqMohammed/AntiSplit-M/issues/new?title=Crash%20Report&body=";
    private static final int MAX_STACK_TRACE_LINES = 30;
    private static final int MAX_ISSUE_LENGTH = 6000;

    private final Activity activity;
    private final Handler handler;
    private final Resources resources;
    private final TextView logField;
    private final TextView errorField;
    private final AtomicLong reportGeneration = new AtomicLong();
    private AlertDialog activeDialog;

    public ErrorReporter(Activity activity, Handler handler, Resources resources,
            TextView logField, TextView errorField) {
        this.activity = activity;
        this.handler = handler;
        this.resources = resources;
        this.logField = logField;
        this.errorField = errorField;
    }

    public void show(Throwable error) {
        report(error, false);
    }

    public void showSaveError(Throwable error) {
        report(error, true);
    }

    String diagnostic(Throwable error, boolean saving) {
        return resources.getString(error instanceof OutOfMemoryError
                ? R.string.out_of_memory_message : diagnose(error, saving));
    }

    void showInline(CharSequence hint) {
        errorField.setText(hint == null ? "" : hint);
        errorField.setVisibility(hint == null || hint.length() == 0 ? View.GONE : View.VISIBLE);
    }

    void showFailureDialog(Throwable error, boolean saving) {
        reportDialog(error, saving);
    }

    private void report(Throwable error, boolean saving) {
        if (error == null || activity.isFinishing() || activity.isDestroyed()) return;
        showInline(diagnostic(error, saving));
        reportDialog(error, saving);
    }

    private void reportDialog(Throwable error, boolean saving) {
        final long generation = reportGeneration.get();
        if (error instanceof OutOfMemoryError) {
            showOutOfMemory(generation);
            return;
        }
        if (error == null || activity.isFinishing() || activity.isDestroyed())
            return;

        String title = resources.getString(saving ? R.string.save_failed : R.string.merge_failed_title);
        String hint = resources.getString(diagnose(error, saving));
        StringBuilder details = new StringBuilder(title).append("\n").append(hint).append("\n");
        // Reports can be public. Do not include exception messages, provider URIs or file logs.
        int remaining = MAX_STACK_TRACE_LINES;
        for (Throwable t = error; t != null && remaining > 0; t = t.getCause()) {
            details.append(t.getClass().getName()).append('\n');
            remaining--;
            for (StackTraceElement frame : t.getStackTrace()) {
                if (remaining <= 0) break;
                details.append(frame).append('\n');
                remaining--;
            }
        }
        handler.post(() -> {
            if (generation != reportGeneration.get()
                    || activity.isFinishing() || activity.isDestroyed()) return;
            if (activeDialog != null && activeDialog.isShowing()) return;
            showDialog(title, hint, details);
        });
    }

    private static int diagnose(Throwable error, boolean saving) {
        Throwable t = error;
        for (int depth = 0; t != null && depth < 12; depth++, t = t.getCause()) {
            if (t instanceof OwnedInflaterInputStream.TableTooLargeException)
                return R.string.out_of_memory_message;
            if (t instanceof SplitArchive.Failure) {
                switch (((SplitArchive.Failure) t).problem) {
                    case SINGLE_APK: return R.string.error_single_apk;
                    case NO_APKS: return R.string.error_no_apks;
                    case NO_SELECTION: return R.string.nothing;
                    case TOO_MANY: return R.string.error_many_apks;
                    case STORAGE: return R.string.error_storage;
                    case MISSING_BASE: return R.string.error_missing_base;
                    case MIXED: return R.string.error_mixed;
                }
            }
            String message = String.valueOf(t.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (message.contains("enospc") || message.contains("no space left"))
                return R.string.error_storage;
            if (t instanceof SecurityException || message.contains("eacces") || message.contains("permission denied"))
                return saving ? R.string.error_save_location : R.string.error_access;
            if (saving) continue;
            if (message.contains("resource id string item") || message.contains("resource table"))
                return R.string.error_resources;
            if (t instanceof java.util.zip.ZipException || t instanceof java.io.EOFException
                    || message.contains("end record") || message.contains("reading lfh")
                    || message.contains("invalid stored block") || message.contains("invalid distance"))
                return R.string.error_archive;
            if (t instanceof java.io.FileNotFoundException || message.contains("unable to open"))
                return R.string.error_access;
        }
        return saving ? R.string.error_save_location : R.string.error_unknown_merge;
    }

    public void show(CharSequence message) {
        final long generation = reportGeneration.get();
        handler.post(() -> {
            if (generation != reportGeneration.get()
                    || activity.isFinishing() || activity.isDestroyed())
                return;
            errorField.setVisibility(View.VISIBLE);
            errorField.setText(message);
            UiFeedback.show(activity, message);
        });
    }

    public void show(int messageRes) {
        show(resources.getString(messageRes));
    }

    public void clear() {
        dispose();
        logField.setText("");
        clearError();
    }

    public void dispose() {
        reportGeneration.incrementAndGet();
        AlertDialog dialog = activeDialog;
        activeDialog = null;
        if (dialog != null) dialog.dismiss();
    }

    public void clearError() {
        errorField.setText("");
        errorField.setVisibility(View.GONE);
    }

    public void copyLog() {
        copyText(logField.getText() + "\n" + errorField.getText());
    }

    private void showDialog(String title, String dialogText, StringBuilder issueText) {
        if (activity.isFinishing() || activity.isDestroyed())
            return;

        issueText.append('\n')
                .append("SDK ").append(Build.VERSION.SDK_INT).append('\n')
                .append(resources.getString(R.string.app_name)).append(' ')
                .append(AppVersion.name(activity)).append('\n')
                .append("Storage permission granted: ")
                .append(!FileUtils.doesNotHaveStoragePerm(activity));

        String body = issueText.toString();
        if (body.length() > MAX_ISSUE_LENGTH)
            body = body.substring(0, MAX_ISSUE_LENGTH);
        final CharSequence encodedBody = Uri.encode(body);

        View dialogView = activity.getLayoutInflater().inflate(R.layout.dialog_button_layout, null);
        ((TextView) dialogView.findViewById(R.id.errorD)).setText(dialogText);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(dialogView)
                .setPositiveButton(R.string.copy_log, (d, which) -> {
                    copyText(issueText);
                    d.dismiss();
                })
                .setNegativeButton(R.string.create_issue, (d, which) -> {
                    launchIssue(Uri.parse(ISSUE_URL + encodedBody), activity::startActivity,
                            () -> copyText(issueText));
                    d.dismiss();
                })
                .setNeutralButton(R.string.cancel, (d, which) -> d.dismiss())
                .create();
        showOwnedDialog(dialog, true);
    }

    private void showOwnedDialog(AlertDialog dialog, boolean styled) {
        activeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) activeDialog = null;
        });
        try {
            if (styled) DialogStyler.show(activity, dialog, false);
            else {
                dialog.show();
                UiFeedback.track(dialog);
            }
        } finally {
            if (!dialog.isShowing() && activeDialog == dialog) activeDialog = null;
        }
    }

    static void launchIssue(Uri uri, Launcher launcher, Runnable fallback) {
        try {
            launcher.launch(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException | SecurityException e) {
            fallback.run();
        }
    }

    interface Launcher {
        void launch(Intent intent);
    }

    private void showOutOfMemory(long generation) {
        handler.post(() -> {
            if (generation != reportGeneration.get()
                    || activity.isFinishing() || activity.isDestroyed())
                return;
            if (activeDialog != null && activeDialog.isShowing()) return;
            showOwnedDialog(new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.out_of_memory_title)
                    .setMessage(R.string.out_of_memory_message)
                    .setPositiveButton(android.R.string.ok, null)
                    .create(), false);
        });
    }

    private void copyText(CharSequence text) {
        ClipboardManager clipboard =
                (ClipboardManager) activity.getSystemService(Activity.CLIPBOARD_SERVICE);
        if (clipboard == null)
            return;
        clipboard.setPrimaryClip(ClipData.newPlainText("log", text));
        UiFeedback.show(activity, R.string.copied_log);
    }
}
