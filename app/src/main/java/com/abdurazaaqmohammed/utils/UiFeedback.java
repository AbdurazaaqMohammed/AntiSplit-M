package com.abdurazaaqmohammed.utils;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.snackbar.Snackbar;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Short feedback in the active window. Does not retain activities or dialogs. */
public final class UiFeedback {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // Access only on the main thread. Most recently opened window wins.
    private static final List<WeakReference<Dialog>> DIALOGS = new ArrayList<>();

    private UiFeedback() {
    }

    public static void track(Dialog dialog) {
        WeakReference<Dialog> reference = new WeakReference<>(dialog);
        MAIN.post(() -> {
            Dialog target = reference.get();
            if (target == null) return;
            for (Iterator<WeakReference<Dialog>> it = DIALOGS.iterator(); it.hasNext();) {
                Dialog previous = it.next().get();
                if (previous == null || previous == target) it.remove();
            }
            DIALOGS.add(reference);
        });
    }

    public static void show(Context context, int message) {
        show(context, context.getText(message));
    }

    public static void show(Context context, CharSequence message) {
        if (message == null || message.length() == 0) return;
        String text = message.toString();
        Activity owner = activity(context);
        if (owner == null) {
            // Services/application contexts have no window for a Snackbar.
            // Keep this fallback on the main thread and never retain a UI context.
            Context application = context.getApplicationContext();
            if (application != null) MAIN.post(() ->
                    Toast.makeText(application, text, Toast.LENGTH_LONG).show());
            return;
        }
        WeakReference<Activity> reference = new WeakReference<>(owner);
        // Posting also lets a dialog button finish dismissing its window first.
        MAIN.post(() -> {
            Activity target = reference.get();
            if (target == null || target.isFinishing() || target.isDestroyed()) return;
            Window window = target.getWindow();
            for (int i = DIALOGS.size() - 1; i >= 0; i--) {
                Dialog dialog = DIALOGS.get(i).get();
                if (dialog == null) {
                    DIALOGS.remove(i);
                } else if (dialog.isShowing() && activity(dialog.getContext()) == target
                        && dialog.getWindow() != null) {
                    window = dialog.getWindow();
                    break;
                }
            }
            if (window == null) return;
            View root = window.getDecorView();
            if (root.getWindowToken() == null || !root.isShown()) return;
            Snackbar bar = Snackbar.make(root, text, Snackbar.LENGTH_LONG);
            TextView label = bar.getView().findViewById(
                    com.google.android.material.R.id.snackbar_text);
            if (label != null) label.setMaxLines(5);
            bar.show();
        });
    }

    private static Activity activity(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == context) break;
            context = base;
        }
        return null;
    }
}
