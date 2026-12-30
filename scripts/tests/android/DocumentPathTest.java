package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Offline path checks, not archive-selection checks. The runner supplies all-files access. */
public final class DocumentPathTest {
    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        ClassLoader loader = activity.getClassLoader();
        Class<?> fileUtils = Class.forName("com.starry.FileUtils", true, loader);
        Method getPath = fileUtils.getMethod("getPath", Uri.class, Context.class);
        Class<?> settings = Class.forName(
                "com.abdurazaaqmohammed.AntiSplit.main.AppSettings", true, loader);
        Class<?> naming = Class.forName(
                "com.abdurazaaqmohammed.AntiSplit.main.OutputNaming", true, loader);
        // Construct defaults directly. Do not read or write application preferences.
        Object outputNaming = naming.getConstructor(Context.class, settings)
                .newInstance(activity, settings.getConstructor().newInstance());
        Method preferredDirectory = naming.getMethod("preferredDirectory", List.class);

        String unique = "antisplit-path-" + UUID.randomUUID();
        File root = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), unique);
        File ordinary = new File(root, "Trips");
        File colon = new File(root, "Trips:2026");
        List<File> created = new ArrayList<>();
        try {
            for (File directory : new File[]{root, ordinary, colon}) {
                if (!directory.mkdir())
                    throw new AssertionError("Cannot create fixture directory: " + directory);
                created.add(directory);
            }
            for (File directory : new File[]{colon, ordinary}) {
                // API 31 shared-storage FUSE permits colon directories but rejects regular
                // files below them (EPERM), including files created by adb shell. Use a
                // directory-only parser fixture there, not a pretend selectable archive.
                // The ordinary-path control still uses a real, empty input.apks file.
                boolean directoryFixture = directory.equals(colon);
                File source = new File(directory, "input.apks");
                if (!(directoryFixture ? source.mkdir() : source.createNewFile()))
                    throw new AssertionError("Cannot create path fixture: " + source);
                created.add(source);
                Uri uri = document("primary:Download/" + unique + "/"
                        + directory.getName() + "/" + source.getName());
                Object resolved = getPath.invoke(null, uri, activity);
                if (!source.getAbsolutePath().equals(resolved))
                    throw new AssertionError("Wrong document path: " + resolved
                            + "; expected " + source);
                Object parent = preferredDirectory.invoke(outputNaming,
                        Collections.singletonList(uri));
                if (!directory.equals(parent))
                    throw new AssertionError("Wrong preferred directory: " + parent
                            + "; expected " + directory);
            }
            for (String malformed : new String[]{"primary", "primary:", ":Download/foo"}) {
                if (getPath.invoke(null, document(malformed), activity) != null)
                    throw new AssertionError("Malformed document ID resolved: " + malformed);
            }
        } finally {
            // Delete only fixtures created here. Never traverse public storage.
            IOException cleanupFailure = null;
            for (int i = created.size() - 1; i >= 0; i--) {
                File fixture = created.get(i);
                if (!fixture.delete()) {
                    IOException error = new IOException("Cannot delete fixture: " + fixture);
                    if (cleanupFailure == null) cleanupFailure = error;
                    else cleanupFailure.addSuppressed(error);
                }
            }
            if (cleanupFailure != null) throw cleanupFailure;
        }
    }

    private static Uri document(String documentId) {
        return DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", documentId);
    }
}
