package com.abdurazaaqmohammed.utils;

import static android.content.Context.DOWNLOAD_SERVICE;

import android.app.DownloadManager;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.text.Html;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;

import com.abdurazaaqmohammed.AntiSplit.R;
import com.abdurazaaqmohammed.AntiSplit.main.DialogStyler;
import com.abdurazaaqmohammed.AntiSplit.main.MainActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class UpdateUtil {

    private static final String RELEASES_API =
            "https://api.github.com/repos/AbdurazaaqMohammed/AntiSplit-M/releases";
    private static final String RELEASES_PAGE =
            "https://github.com/AbdurazaaqMohammed/AntiSplit-M/releases/latest";
    private static final String APK_EXTENSION = ".apk";
    // Limit the response to 4 MiB (4,194,304 bytes), before UTF-8 decoding.
    static final int MAX_RELEASE_RESPONSE_BYTES = 4 * 1024 * 1024;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "update-check");
        thread.setDaemon(true);
        return thread;
    });

    private UpdateUtil() {
    }

    public static void checkForUpdates(boolean manualCheck, final MainActivity activity) {
        EXECUTOR.execute(() -> {
            try {
                ReleaseInfo release = fetchLatestRelease();
                if (!isNewerVersion(AppVersion.name(activity), release.version)) {
                    if (manualCheck)
                        activity.runOnUiThread(() -> Toast.makeText(activity,
                                R.string.no_update_found, Toast.LENGTH_SHORT).show());
                    return;
                }
                if (!manualCheck
                        && release.version.equals(activity.getSettings().lastVersionChecked))
                    return;

                Resources resources = activity.getResources();
                activity.getHandler().post(() -> showUpdateDialog(activity, release, resources));
            } catch (Exception e) {
                if (manualCheck)
                    activity.runOnUiThread(() -> Toast.makeText(activity,
                            R.string.update_check_failed, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private static void showUpdateDialog(MainActivity activity, ReleaseInfo release,
            Resources resources) {
        if (activity.isFinishing() || activity.isDestroyed())
            return;

        String lineBreak = "<br />";
        CharSequence message = Html.fromHtml(resources.getString(R.string.new_ver)
                + " (" + Html.escapeHtml(release.version) + ")" + lineBreak + lineBreak
                + resources.getString(R.string.changelog) + lineBreak
                + changelogHtml(release.changelog));

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.update)
                .setMessage(message)
                .setPositiveButton(R.string.dl, (d, which) -> downloadUpdate(activity, release))
                .setNegativeButton(R.string.github_release, (d, which) ->
                        ExternalLinks.open(activity, Uri.parse(RELEASES_PAGE)))
                .setNeutralButton(R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(d ->
                activity.getSettings().lastVersionChecked = release.version);
        DialogStyler.show(activity, dialog);
    }

    private static void downloadUpdate(final MainActivity activity, ReleaseInfo release) {
        Runnable enqueue = () -> {
            long downloadId = enqueueUpdate(release, request -> {
                DownloadManager downloadManager =
                        (DownloadManager) activity.getSystemService(DOWNLOAD_SERVICE);
                if (downloadManager == null)
                    throw new IllegalStateException("Download service is unavailable");
                return downloadManager.enqueue(request);
            }, () -> Toast.makeText(activity, R.string.update_download_failed,
                    Toast.LENGTH_SHORT).show());
            if (downloadId > 0)
                activity.downloadId = downloadId;
        };

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && FileUtils.doesNotHaveStoragePerm(activity)) {
            activity.checkUpdateAfterStoragePermission = enqueue;
            activity.checkStoragePerm(10);
        } else {
            enqueue.run();
        }
    }

    static long enqueueUpdate(ReleaseInfo release, DownloadEnqueuer enqueuer, Runnable failure) {
        try {
            String fileName = "AntiSplit-M.v" + release.version + APK_EXTENSION;
            DownloadManager.Request request = new DownloadManager.Request(
                    Uri.parse(release.downloadUrl))
                    .setTitle(fileName)
                    .setDescription(fileName)
                    .setMimeType("application/vnd.android.package-archive")
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE
                            | DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);

            long downloadId = enqueuer.enqueue(request);
            if (downloadId > 0)
                return downloadId;
        } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
            // Permission, request/destination, or download service failures.
        }
        failure.run();
        return -1;
    }

    interface DownloadEnqueuer {
        long enqueue(DownloadManager.Request request);
    }

    @NonNull
    private static ReleaseInfo fetchLatestRelease() throws IOException {
        HttpURLConnection connection =
                (HttpURLConnection) new URL(RELEASES_API).openConnection();
        connection.setRequestMethod("GET");
        connection.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36 Edg/128.0.0.0");
        connection.setRequestProperty("Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(15000);

        try (InputStream inputStream = connection.getInputStream()) {
            return parseReleaseResponse(inputStream);
        } finally {
            connection.disconnect();
        }
    }

    /** Accepts at most 4,194,304 UTF-8 bytes; probes one extra byte. Caller closes the stream. */
    static ReleaseInfo parseReleaseResponse(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int zeroReads = 0;
        int size;
        while ((size = input.read(buffer, 0,
                Math.min(buffer.length, MAX_RELEASE_RESPONSE_BYTES - bytes.size() + 1))) != -1) {
            if (size == 0) {
                // Do not spin forever if a stream violates the blocking-read contract.
                if (++zeroReads >= 8)
                    throw new IOException("Update response made no progress after 8 reads");
                continue;
            }
            zeroReads = 0;
            if (size > MAX_RELEASE_RESPONSE_BYTES - bytes.size())
                throw new IOException("Update response exceeds 4,194,304 bytes");
            bytes.write(buffer, 0, size);
        }
        try {
            JSONTokener json = new JSONTokener(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            Object root = json.nextValue();
            if (!(root instanceof JSONArray) || json.nextClean() != 0)
                throw new IOException("Expected a releases array");
            JSONArray releases = (JSONArray) root;
            for (int i = 0; i < releases.length(); i++) {
                JSONObject release = releases.optJSONObject(i);
                if (release == null)
                    continue;
                JSONArray assets = release.optJSONArray("assets");
                if (assets == null)
                    continue;
                String downloadUrl = null;
                String version = null;
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject asset = assets.optJSONObject(j);
                    Object value = asset == null ? null : asset.opt("browser_download_url");
                    if (!(value instanceof String))
                        continue;
                    String url = (String) value;
                    String[] parts = url.split("/");
                    if (url.endsWith(APK_EXTENSION) && parts.length >= 8
                            && parts[7].startsWith("2")) {
                        // Keep the existing last-eligible-asset choice in this release only.
                        downloadUrl = url;
                        version = parts[7];
                    }
                }
                if (downloadUrl != null) {
                    Object body = release.opt("body");
                    if (body != null && body != JSONObject.NULL && !(body instanceof String))
                        throw new IOException("Expected release body text");
                    return new ReleaseInfo(version, downloadUrl,
                            body instanceof String ? (String) body : "");
                }
            }
        } catch (JSONException e) {
            throw new IOException("Unable to read update information", e);
        }
        throw new IOException("No eligible update asset");
    }

    static String changelogHtml(String changelog) {
        String[] lines = changelog.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder html = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0)
                html.append("<br />");
            html.append(Html.escapeHtml(lines[i]));
        }
        return html.toString();
    }

    static boolean isNewerVersion(String currentVersion, String latestVersion) {
        if (TextUtils.isEmpty(latestVersion))
            return false;
        if (TextUtils.isEmpty(currentVersion))
            return true;

        String[] currentParts = currentVersion.split("[^0-9]+");
        String[] latestParts = latestVersion.split("[^0-9]+");
        int currentIndex = currentParts.length > 0 && currentParts[0].isEmpty() ? 1 : 0;
        int latestIndex = latestParts.length > 0 && latestParts[0].isEmpty() ? 1 : 0;
        while (currentIndex < currentParts.length || latestIndex < latestParts.length) {
            String current = currentIndex < currentParts.length
                    ? normalizeVersionPart(currentParts[currentIndex++]) : "0";
            String latest = latestIndex < latestParts.length
                    ? normalizeVersionPart(latestParts[latestIndex++]) : "0";
            int comparison = Integer.compare(latest.length(), current.length());
            if (comparison == 0)
                comparison = latest.compareTo(current);
            if (comparison != 0)
                return comparison > 0;
        }
        return false;
    }

    private static String normalizeVersionPart(String part) {
        int start = 0;
        while (start < part.length() - 1 && part.charAt(start) == '0')
            start++;
        return part.isEmpty() ? "0" : part.substring(start);
    }

    static final class ReleaseInfo {
        final String version;
        final String downloadUrl;
        final String changelog;

        ReleaseInfo(String version, String downloadUrl, String changelog) {
            this.version = version;
            this.downloadUrl = downloadUrl;
            this.changelog = changelog;
        }
    }
}
