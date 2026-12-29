package com.abdurazaaqmohammed.AntiSplit.main;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.annotation.RequiresApi;

/** Launch settings through the Activity, with one fallback for missing handlers only. */
final class StoragePermissionRequest {
    interface Launcher {
        void launch(Intent intent, int requestCode);
    }

    private StoragePermissionRequest() { }

    @RequiresApi(Build.VERSION_CODES.R)
    static boolean launch(String packageName, int requestCode, Launcher launcher) {
        try {
            launcher.launch(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + packageName)), requestCode);
            return true;
        } catch (SecurityException denied) {
            return false;
        } catch (ActivityNotFoundException missing) {
            try {
                launcher.launch(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                        requestCode);
                return true;
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                return false;
            }
        }
    }
}
