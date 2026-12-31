package com.abdurazaaqmohammed.AntiSplit.main;

import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.abdurazaaqmohammed.AntiSplit.R;
import com.abdurazaaqmohammed.utils.ExternalLinks;
import com.abdurazaaqmohammed.utils.UpdateUtil;
import com.abdurazaaqmohammed.utils.UiFeedback;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

public final class SettingsSheet {

    private final MainActivity activity;
    private final AppSettings settings;
    private final Resources resources;

    public SettingsSheet(MainActivity activity, AppSettings settings) {
        this.activity = activity;
        this.settings = settings;
        this.resources = activity.getResources();
    }

    public void show() {
        ScrollView content = (ScrollView) activity.getLayoutInflater()
                .inflate(R.layout.settings_dialog, null);

        // Resolve shape colors here: drawable theme attributes require API 21.
        int surface = MaterialColors.getColor(content,
                com.google.android.material.R.attr.colorSurfaceContainer);
        int[] settingIds = { R.id.logToggle, R.id.showDialogToggle,
                R.id.selectSplitsForDeviceToggle, R.id.signToggle,
                R.id.forceToggle, R.id.updateToggle };
        for (int id : settingIds) {
            View row = content.findViewById(id);
            GradientDrawable background = (GradientDrawable) row.getBackground().mutate();
            background.setColor(surface);
            float small = 4 * resources.getDisplayMetrics().density;
            float large = 24 * resources.getDisplayMetrics().density;
            float top = id == R.id.logToggle || id == R.id.updateToggle ? large : small;
            float bottom = id == R.id.forceToggle || id == R.id.updateToggle ? large : small;
            background.setCornerRadii(new float[] { top, top, top, top,
                    bottom, bottom, bottom, bottom });
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.settings)
                .setView(content)
                .setPositiveButton(R.string.close, null)
                .create();
        setupTheme(content, dialog);
        setupSuffix(content);
        setupSwitches(content);
        setupSaveMode(content);
        setupCompressionLevel(content);
        setupLanguage(content, dialog);
        content.findViewById(R.id.abt).setOnClickListener(v -> {
            View aboutView = LayoutInflater.from(activity).inflate(R.layout.dialog_about, null);

            TextView versionText = aboutView.findViewById(R.id.aboutVersion);
            try {
                versionText.setText(activity.getString(R.string.about_version, activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName));
            } catch (PackageManager.NameNotFoundException ignored) {
            }

            aboutView.findViewById(R.id.aboutGithub).setOnClickListener(v2 -> ExternalLinks.open(
                    activity, Uri.parse("https://github.com/AbdurazaaqMohammed/AntiSplit-M")));
            aboutView.findViewById(R.id.donate).setOnClickListener(v2 -> ExternalLinks.open(
                    activity, Uri.parse("https://paypal.me/AbdurazaaqMohammed")));

            List<AboutLibrary> libraries = Arrays.asList(
                    new AboutLibrary("APKEditor", "REAndroid", "https://github.com/REAndroid/APKEditor", "Apache-2.0", "Apache-2.0.txt"),
                    new AboutLibrary("apksig for Android", "Muntashir Al-Islam", "https://github.com/MuntashirAkon/apksig-android", "Apache-2.0", "Apache-2.0.txt"),
                    new AboutLibrary("aXML", "APK Explorer & Editor", "https://github.com/apk-editor/aXML", "GPL-3.0", "GPL-3.0+.txt"),
                    new AboutLibrary("Material Design Icons", "Google", "https://github.com/google/material-design-icons", "Apache-2.0", "Apache-2.0.txt"),
                    new AboutLibrary("AndroidX", "Google", "https://github.com/androidx/androidx", "Apache-2.0", "Apache-2.0.txt"),
                    new AboutLibrary("Material Components", "Google", "https://github.com/material-components/material-components-android", "Apache-2.0", "Apache-2.0.txt"),
                    new AboutLibrary("smali/baksmali", "JesusFreke and the Android Open Source Project", "https://github.com/JesusFreke/smali", "BSD-3-Clause", "BSD-3-Clause.txt")
            );

            LinearLayout libsContainer = aboutView.findViewById(R.id.aboutLibs);
            for (AboutLibrary lib : libraries) {
                View row = LayoutInflater.from(activity).inflate(R.layout.dialog_about_item, libsContainer, false);
                ((TextView) row.findViewById(R.id.aboutLibName)).setText(lib.name);
                ((TextView) row.findViewById(R.id.aboutLibAuthor)).setText(activity.getString(R.string.by_x, lib.author));
                TextView licenseText = row.findViewById(R.id.aboutLibLicense);
                licenseText.setText(lib.licenseName);
                if (licenseText.getBackground() instanceof GradientDrawable) {
                    ((GradientDrawable) licenseText.getBackground()).setColor(
                            MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSecondaryContainer, Color.TRANSPARENT));
                }
                row.setOnClickListener(v2 -> showLibraryDialog(lib));
                libsContainer.addView(row);
            }

            UiFeedback.track(new MaterialAlertDialogBuilder(activity)
                    .setPositiveButton(activity.getString(R.string.close), null)
                    .setView(aboutView)
                    .show());
        });
        DialogStyler.show(activity, dialog);
    }

    private void showLibraryDialog(AboutLibrary lib) {
        StringBuilder message = new StringBuilder(lib.licenseName).append('\n');
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                activity.getAssets().open(lib.licenseFile), StandardCharsets.UTF_8))) {
            String line;
            while((line = br.readLine()) != null) {
                message.append('\n').append(line);
            }
        } catch (IOException unavailable) {
            message.append('\n').append(lib.url);
        }
        UiFeedback.track(new MaterialAlertDialogBuilder(activity)
                .setTitle(lib.name)
                .setMessage(message)
                .setPositiveButton(activity.getString(R.string.github), (dialog, which) ->
                        ExternalLinks.open(activity, Uri.parse(lib.url)))
                .setNegativeButton(activity.getString(R.string.close), null)
                .show());
    }

    public static final class AboutLibrary {
        private final String name;
        private final String author;
        private final String url;
        private final String licenseName;
        private final String licenseFile;

        public AboutLibrary(String name, String author, String url, String licenseName,
                            String licenseFile) {
            this.name = name;
            this.author = author;
            this.url = url;
            this.licenseName = licenseName;
            this.licenseFile = licenseFile;
        }

        public String name() {
            return name;
        }

    }
    private void setupTheme(ScrollView content, AlertDialog dialog) {
        MaterialButtonToggleGroup themeButtons = content.findViewById(R.id.themeToggleGroup);
        int[] buttons = { R.id.lightThemeButton, R.id.darkThemeButton,
                R.id.blackThemeButton, R.id.systemThemeButton };
        int[] descriptions = { R.string.theme_light_description, R.string.theme_dark_description,
                R.string.theme_black_description, R.string.theme_system_description };
        TextView description = content.findViewById(R.id.themeDescription);
        for (int i = 0; i < buttons.length; i++) {
            View button = content.findViewById(buttons[i]);
            int message = descriptions[i];
            button.setOnLongClickListener(v -> {
                UiFeedback.show(activity, message);
                return true;
            });
        }
        themeButtons.check(settings.systemTheme ? R.id.systemThemeButton
                : settings.theme == R.style.Theme_MyApp_Light ? R.id.lightThemeButton
                : settings.theme == R.style.Theme_MyApp_Dark ? R.id.darkThemeButton
                : R.id.blackThemeButton);
        for (int i = 0; i < buttons.length; i++) {
            if (buttons[i] == themeButtons.getCheckedButtonId()) {
                description.setText(descriptions[i]);
                break;
            }
        }

        themeButtons.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked)
                return;
            boolean systemTheme = false;
            int theme;
            if (checkedId == R.id.lightThemeButton) {
                theme = R.style.Theme_MyApp_Light;
            } else if (checkedId == R.id.darkThemeButton) {
                theme = R.style.Theme_MyApp_Dark;
            } else if (checkedId == R.id.blackThemeButton) {
                theme = R.style.Theme_MyApp_Black;
            } else {
                systemTheme = true;
                theme = AppSettings.systemTheme(activity);
            }
            if (systemTheme == settings.systemTheme && theme == settings.theme)
                return;
            settings.systemTheme = systemTheme;
            settings.theme = theme;
            dialog.dismiss();
            activity.recreateForSettingsChange(theme);
        });
    }

    private void setupSuffix(ScrollView content) {
        TextInputEditText suffixInput = content.findViewById(R.id.suffixInput);
        suffixInput.setText(settings.suffix);
        suffixInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                settings.suffix = s.toString();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    private void setupSwitches(ScrollView content) {
        CompoundButton updateSwitch = content.findViewById(R.id.updateToggle);
        Button checkUpdateNow = content.findViewById(R.id.checkUpdateNow);
        updateSwitch.setChecked(settings.checkForUpdates);
        checkUpdateNow.setVisibility(settings.checkForUpdates ? View.GONE : View.VISIBLE);
        updateSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            settings.checkForUpdates = isChecked;
            checkUpdateNow.setVisibility(isChecked ? View.GONE : View.VISIBLE);
        });
        checkUpdateNow.setOnClickListener(v -> UpdateUtil.checkForUpdates(true, activity));

        CompoundButton logSwitch = content.findViewById(R.id.logToggle);
        logSwitch.setChecked(settings.logEnabled);
        logSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
                settings.logEnabled = isChecked);

        CompoundButton signSwitch = content.findViewById(R.id.signToggle);
        signSwitch.setChecked(settings.signApk);
        signSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
                settings.signApk = isChecked);

        CompoundButton forceSwitch = content.findViewById(R.id.forceToggle);
        forceSwitch.setChecked(settings.force);
        forceSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
                settings.force = isChecked);

        CompoundButton showDialogSwitch = content.findViewById(R.id.showDialogToggle);
        CompoundButton selectForDeviceSwitch =
                content.findViewById(R.id.selectSplitsForDeviceToggle);

        showDialogSwitch.setChecked(settings.showDialog);
        showDialogSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            settings.showDialog = isChecked;
            if (isChecked) {
                settings.selectSplitsForDevice = false;
                selectForDeviceSwitch.setChecked(false);
            }
        });

        selectForDeviceSwitch.setChecked(settings.selectSplitsForDevice);
        selectForDeviceSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            settings.selectSplitsForDevice = isChecked;
            if (isChecked) {
                settings.showDialog = false;
                showDialogSwitch.setChecked(false);
            }
        });
    }

    private void setupSaveMode(ScrollView content) {
        AutoCompleteTextView saveModeView = content.findViewById(R.id.auto_complete_tv);
        String[] saveModes = {
                resources.getString(R.string.ask),
                resources.getString(R.string.same),
                resources.getString(R.string.pick_folder)
        };
        Runnable refresh = () -> saveModeView.setText(saveModes[settings.saveMode], false);
        refresh.run();
        saveModeView.setAdapter(new ArrayAdapter<>(activity, R.layout.dropdownitem, saveModes));
        saveModeView.setOnItemClickListener((parent, view, position, id) -> {
            // The dropdown displays the tapped row even when permission or input is pending.
            refresh.run();
            if (position == AppSettings.SAVE_TO_FOLDER) {
                showOutputFolderDialog(refresh);
            } else if (position == AppSettings.SAVE_NEXT_TO_SOURCE) {
                activity.withStoragePermission(() -> {
                    settings.saveMode = AppSettings.SAVE_NEXT_TO_SOURCE;
                    refresh.run();
                });
            } else {
                settings.saveMode = AppSettings.SAVE_ASK;
                refresh.run();
            }
        });
    }

    private void showOutputFolderDialog(Runnable refreshSaveMode) {
        TextInputLayout inputLayout = new TextInputLayout(activity);
        inputLayout.setHint(resources.getString(R.string.pick_folder));
        TextInputEditText folderInput = new TextInputEditText(inputLayout.getContext());
        folderInput.setText(settings.outputFolder);
        folderInput.setSingleLine(true);
        inputLayout.addView(folderInput);

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pick_folder)
                .setView(inputLayout)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        dialog.setOnDismissListener(d -> refreshSaveMode.run());
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    CharSequence folderText = folderInput.getText();
                    String folderPath = OutputFolder.parseAbsolutePath(
                            folderText == null ? null : folderText.toString());
                    if (folderPath == null) {
                        inputLayout.setError(resources.getString(R.string.no_filepath));
                        return;
                    }
                    inputLayout.setError(null);
                    activity.withStoragePermission(() -> {
                        if (!dialog.isShowing()) return;
                        String folder = OutputFolder.validateAndCreate(folderPath);
                        if (folder == null) {
                            inputLayout.setError(resources.getString(R.string.no_filepath));
                            return;
                        }
                        settings.outputFolder = folder;
                        settings.saveMode = AppSettings.SAVE_TO_FOLDER;
                        dialog.dismiss();
                    });
                }));
        DialogStyler.show(activity, dialog, false);
    }

    private void setupCompressionLevel(ScrollView content) {
        AutoCompleteTextView compressionView = content.findViewById(R.id.auto_complete_tv2);
        String[] levels = {
                resources.getString(R.string.default_c),
                "0", "1", "2", "3", "4", "5", "6", "7", "8", "9"
        };
        int selectedIndex = Math.max(0,
                Math.min(settings.compressionLevel + 1, levels.length - 1));
        compressionView.setText(levels[selectedIndex], false);
        compressionView.setAdapter(new ArrayAdapter<>(activity, R.layout.dropdownitem, levels));
        compressionView.setOnItemClickListener(
                (parent, view, position, id) -> settings.compressionLevel = position - 1);
    }

    private void setupLanguage(ScrollView content, AlertDialog settingsDialog) {
        content.findViewById(R.id.langPicker).setOnClickListener(v -> {
            final String[] languageCodes = resources.getStringArray(R.array.langs);
            String[] languageNames = resources.getStringArray(R.array.langs_display);
            int selectedIndex = 0;
            for (int i = 1; i < languageCodes.length; i++) {
                if (languageCodes[i].equals(settings.language)) {
                    selectedIndex = i;
                    break;
                }
            }

            AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.lang)
                    .setSingleChoiceItems(languageNames, selectedIndex, (d, which) -> {
                        d.dismiss();
                        String language = which == 0 ? null : languageCodes[which];
                        if (java.util.Objects.equals(language, settings.language)) return;
                        settings.language = language;
                        settingsDialog.dismiss();
                        activity.recreateForLanguageChange();
                    })
                    .create();
            DialogStyler.show(activity, dialog);
        });
    }
}
