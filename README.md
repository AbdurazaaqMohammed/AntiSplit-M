# AntiSplit M

Android app to merge/"AntiSplit" split APKs (APKS/XAPK/APKM) to a regular .APK file

[![GitHub Release](https://img.shields.io/github/v/release/AbdurazaaqMohammed/AntiSplit-M?style=for-the-badge&logo=github&label=Download&color=purple)](https://github.com/AbdurazaaqMohammed/AntiSplit-M/releases)

[![Donate](https://img.shields.io/badge/Donate-0079C1?style=for-the-badge&logo=paypal)](https://paypal.me/AbdurazaaqMohammed)

This project is a simple GUI implementation of Merge utilities from [REAndroid APKEditor](https://github.com/REAndroid/APKEditor).

Some other apps that can perform this task like Apktool M, AntiSplit G2, NP Manager are all closed source. In addition, some older apps have a large problem in not removing the information about splits in the APK from the AndroidManifest.xml. If a merged/non-split APK contains this information it will cause an "App not installed" error on some devices. Fortunately the implementation by REAndroid fixes this issue.

### Note

All features of this app with better speed and other functions have been implemented in my new app <a href="https://github.com/AbdurazaaqMohammed/MP-Manager">MP Manager</a>

## Usage

- **Downloaded archive:** Tap **Choose files** and select an APKS, APKM, or XAPK file. You can also open or share the archive from a file manager and select AntiSplit M.
- **Separate APK files:** Select the base APK and its splits together. The order does not matter. If the base is named `base.apk`, AntiSplit M uses the package name for the output.
- **Installed app:** Tap **Choose an installed app**. Only apps installed as split APKs appear in the list. Try this option if you cannot select the downloaded archive.

Select several archives to merge each one into a separate APK. The status shows which archive is in progress. If one archive fails, AntiSplit M continues with the next one.

To choose splits yourself, enable **Let me choose which splits to include** in Settings and open one archive. For 10 or more splits, you can search by file name. The count includes selected files hidden by the search. Clear the search to see the presets again.

### Settings

- **Automatically select splits for this device** uses the device language, screen density, and CPU architecture. Changing the app language does not change which splits it selects. Manual and automatic selection are mutually exclusive.
- **File save method:** Use **Ask each time** to choose a destination without granting broad storage access. For automatic saves, select the source folder or enter an absolute folder path. If the source has no writable folder, AntiSplit M uses the configured output folder.
- **Select compression level:** **Default** reuses compressed data when possible. Levels **0** through **9** recompress deflated entries. Level **0** applies no compression. Level **9** favors smaller files and can take longer. Native libraries stay uncompressed.
- **Language:** Select **Device language** to follow Android again.

Note: An APK must be signed in order to install it (unless you use tool like [Core Patch](https://github.com/LSPosed/CorePatch)). If you are planning to further modify the APK, you only need to sign it after the modifications (Apps like ReVanced Manager will sign it for you). Some apps verify the signature of the APK or take other measures to check if the app was modified, which may cause it to crash on startup.

## Screenshots

| Main screen                                 | Settings                               | Selecting from installed apps                                 |
| ------------------------------------------- | -------------------------------------- | ------------------------------------------------------------- |
| ![Main screen](screenshot/2.2.7_home.jpeg) | ![Settings](screenshot/2.2.7_settings.jpeg) | ![Selecting from installed apps](screenshot/2.2.7_applist.jpeg) |

| Dialog allowing splits selection   | Processing                                 | Result                             |
| ---------------------------------- | ------------------------------------------ | ---------------------------------- |
| ![Dialog](screenshot/2.2.7_splits_list.jpeg) | ![Processing](screenshot/2.2.7_processing.jpeg) | ![Result](screenshot/2.2.7_success.jpeg) |

## Used projects

⭐ [APKEditor](https://github.com/REAndroid/APKEditor) by REAndroid, what makes it all possible

- [Android port](https://github.com/MuntashirAkon/apksig-android) of apksig library by MuntashirAkon to sign APKs

## Permissions

- Storage permissions - to save APKs automatically in the source folder or a folder you specify. On Android 9 and earlier, the app can also request storage access to download an update.
- QUERY_ALL_PACKAGES - to list apps installed on the device (see "Selecting from installed apps" in screenshots above)
- REQUEST_INSTALL_PACKAGES - to show an install button allowing prompt to install an app after merging it
- Internet permission - to check for updates. Turn off automatic checks in Settings to check manually instead.

Feel free to request a build of the app with any of these permissions removed.
