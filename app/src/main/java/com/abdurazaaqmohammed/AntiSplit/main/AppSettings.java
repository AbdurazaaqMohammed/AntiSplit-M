package com.abdurazaaqmohammed.AntiSplit.main;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import com.abdurazaaqmohammed.AntiSplit.R;
import com.abdurazaaqmohammed.utils.FileUtils;

import java.io.File;
import java.util.zip.Deflater;

public final class AppSettings {

    public static final int SAVE_ASK = 0;
    public static final int SAVE_NEXT_TO_SOURCE = 1;
    public static final int SAVE_TO_FOLDER = 2;

    static final String PREFS_NAME = "set";
    static final String KEY_LANGUAGE = "lang";
    private static final String KEY_APPEARANCE = "appearance";

    public int compressionLevel = Deflater.DEFAULT_COMPRESSION;
    public int saveMode = SAVE_ASK;
    public int sortMode;
    public int theme;

    public String outputFolder;
    public String suffix = "_antisplit";
    public String language;
    public String lastVersionChecked;

    public boolean showDialog;
    public boolean signApk = true;
    public boolean selectSplitsForDevice;
    public boolean force;
    public boolean logEnabled = true;
    public boolean checkForUpdates = true;
    public boolean systemTheme = true;

    public static AppSettings load(Context context) {
        SharedPreferences prefs = prefs(context);
        AppSettings settings = new AppSettings();

        settings.language = savedLanguage(context);
        settings.loadAppearance(context, prefs);
        settings.checkForUpdates = prefs.getBoolean("checkForUpdates", true);
        settings.signApk = prefs.getBoolean("signApk", true);
        settings.force = prefs.getBoolean("force", false);
        settings.showDialog = prefs.getBoolean("showDialog", false);
        settings.selectSplitsForDevice = !settings.showDialog
                && prefs.getBoolean("selectSplitsForDevice", false);
        settings.logEnabled = prefs.getBoolean("logEnabled", true);
        settings.saveMode = prefs.getInt("saveMode", SAVE_ASK);
        if (settings.saveMode < SAVE_ASK || settings.saveMode > SAVE_TO_FOLDER)
            settings.saveMode = SAVE_ASK;
        settings.sortMode = prefs.getInt("sortMode", 0);
        if (settings.sortMode < 0 || settings.sortMode > 2) settings.sortMode = 0;
        settings.compressionLevel = prefs.getInt("compressionLevel", Deflater.DEFAULT_COMPRESSION);
        if (settings.compressionLevel < Deflater.DEFAULT_COMPRESSION
                || settings.compressionLevel > Deflater.BEST_COMPRESSION)
            settings.compressionLevel = Deflater.DEFAULT_COMPRESSION;
        settings.suffix = prefs.getString("suffix", "_antisplit");
        settings.lastVersionChecked = prefs.getString("lastVerChecked", null);

        String outputFolder = prefs.getString("outputFolder", null);
        if (outputFolder == null || !new File(outputFolder).isAbsolute()) {
            settings.outputFolder = FileUtils.getAntisplitMFolder().getPath();
            if (settings.saveMode == SAVE_TO_FOLDER) settings.saveMode = SAVE_ASK;
            return settings;
        }
        settings.outputFolder = outputFolder;
        if (settings.saveMode != SAVE_TO_FOLDER) return settings;
        try {
            File destination = new File(settings.outputFolder);
            if (destination.exists() && !destination.isDirectory())
                settings.saveMode = SAVE_ASK;
        } catch (SecurityException denied) {
            settings.saveMode = SAVE_ASK;
        }
        return settings;
    }

    public void save(Context context) {
        prefs(context).edit()
                .putString(KEY_LANGUAGE, language)
                .putString(KEY_APPEARANCE, systemTheme ? "system" : isLightTheme() ? "light"
                        : theme == R.style.Theme_MyApp_Black ? "black" : "dark")
                .remove("theme")
                .remove("systemTheme")
                .putBoolean("checkForUpdates", checkForUpdates)
                .putBoolean("signApk", signApk)
                .putBoolean("force", force)
                .putBoolean("showDialog", showDialog)
                .putBoolean("selectSplitsForDevice", selectSplitsForDevice)
                .putBoolean("logEnabled", logEnabled)
                .putInt("saveMode", saveMode)
                .putInt("sortMode", sortMode)
                .putInt("compressionLevel", compressionLevel)
                .putString("suffix", suffix)
                .putString("lastVerChecked", lastVersionChecked)
                .putString("outputFolder", outputFolder)
                .apply();
    }

    private void loadAppearance(Context context, SharedPreferences prefs) {
        String appearance = prefs.getString(KEY_APPEARANCE, null);
        if (appearance == null && !prefs.getBoolean("systemTheme", true)) {
            // IDs from the previous build. R.style values can change when resources move.
            switch (prefs.getInt("theme", 0)) {
                case 0x7f120277: appearance = "black"; break;
                case 0x7f120278: appearance = "dark"; break;
                case 0x7f120279: appearance = "light"; break;
            }
        }
        systemTheme = false;
        if ("light".equals(appearance)) theme = R.style.Theme_MyApp_Light;
        else if ("dark".equals(appearance)) theme = R.style.Theme_MyApp_Dark;
        else if ("black".equals(appearance)) theme = R.style.Theme_MyApp_Black;
        else {
            systemTheme = true;
            theme = systemTheme(context);
        }
    }

    public boolean isLightTheme() {
        return theme == R.style.Theme_MyApp_Light;
    }

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static String savedLanguage(Context context) {
        String language = prefs(context).getString(KEY_LANGUAGE, null);
        if (language == null) return null;
        // Only explicit picker choices are valid overrides. Index zero follows the device.
        String[] choices = context.getResources().getStringArray(R.array.langs);
        for (int i = 1; i < choices.length; i++) {
            if (choices[i].equals(language)) return language;
        }
        return null;
    }

    public static int systemTheme(Context context) {
        boolean dark = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return dark ? R.style.Theme_MyApp_Dark : R.style.Theme_MyApp_Light;
    }
}
