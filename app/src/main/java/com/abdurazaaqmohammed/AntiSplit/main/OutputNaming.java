package com.abdurazaaqmohammed.AntiSplit.main;

import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;

import com.abdurazaaqmohammed.utils.FileUtils;
import com.abdurazaaqmohammed.utils.UriNames;

import java.io.File;
import java.util.List;

public final class OutputNaming {

    private static final String DEFAULT_NAME = "merged";

    private final Context context;
    private final AppSettings settings;

    public OutputNaming(Context context, AppSettings settings) {
        this.context = context;
        this.settings = settings;
    }

    private String suffix() {
        return settings.suffix == null ? "" : settings.suffix;
    }

    public String forArchive(String name) {
        if (TextUtils.isEmpty(name))
            name = "file_" + System.currentTimeMillis();
        return UriNames.withSuffix(name, suffix());
    }

    public String forInstalledApp(String packageName, String versionName) {
        String version = TextUtils.isEmpty(versionName) ? "" : " v" + versionName;
        return FileUtils.sanitizeFileName(packageName + version + suffix() + ".apk");
    }

    public String forApkFiles(String baseName, String packageName) {
        if (!TextUtils.isEmpty(baseName) && !"base.apk".equalsIgnoreCase(baseName)
                && baseName.regionMatches(true, baseName.length() - 4, ".apk", 0, 4))
            return UriNames.withSuffix(baseName, suffix());
        String name = TextUtils.isEmpty(packageName) ? DEFAULT_NAME : packageName;
        return FileUtils.sanitizeFileName(name + suffix() + ".apk");
    }

    public File preferredDirectory(List<Uri> sourceUris) {
        if (sourceUris == null || sourceUris.isEmpty())
            return null;
        return parentDirectory(sourceUris.get(0));
    }

    private File parentDirectory(Uri uri) {
        if (uri == null)
            return null;
        try {
            String path = com.starry.FileUtils.getPath(uri, context);
            if (TextUtils.isEmpty(path) || path.startsWith("/data/") || path.contains("/Android/data"))
                return null;
            File source = new File(path);
            File parent = source.getParentFile();
            return parent != null && parent.canWrite() ? parent : null;
        } catch (Exception ignored) {
            return null;
        }
    }

}
