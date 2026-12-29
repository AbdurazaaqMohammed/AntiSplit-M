package com.abdurazaaqmohammed.utils;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import com.abdurazaaqmohammed.AntiSplit.R;

public final class ExternalLinks {
    private ExternalLinks() {
    }

    public static void open(Context context, Uri uri) {
        launch(uri, context::startActivity, () -> Toast.makeText(context,
                R.string.link_open_failed, Toast.LENGTH_SHORT).show());
    }

    static boolean launch(Uri uri, Launcher launcher, Runnable failure) {
        try {
            launcher.launch(new Intent(Intent.ACTION_VIEW, uri));
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            failure.run();
            return false;
        }
    }

    interface Launcher {
        void launch(Intent intent);
    }
}
