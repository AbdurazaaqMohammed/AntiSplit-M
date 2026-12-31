package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.widget.TextView;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;
import java.util.zip.ZipEntry;

/** Standalone instrumentation. Package a valid split archive as assets/Sample.apks. */
public final class MergeBatchTest extends Instrumentation {
    private volatile Activity activity;
    private volatile Activity replacing;
    private volatile CountDownLatch resumed;
    private volatile boolean workerBlockTimedOut;
    private File output;
    private String testMode = "All";

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        if (arguments != null) testMode = arguments.getString("testMode", "All");
        start();
    }

    private static Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }

    private File fixture(String name, boolean valid) throws Exception {
        File file = new File(output.getParentFile(), name);
        try (FileOutputStream out = new FileOutputStream(file)) {
            if (valid) {
                try (InputStream in = getContext().getAssets().open("Sample.apks")) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                }
            } else out.write(new byte[]{1, 2, 3});
        }
        return file;
    }

    private void merge(File... inputs) throws Exception {
        List<Uri> uris = new ArrayList<>();
        for (File input : inputs) uris.add(Uri.fromFile(input));
        mergeUris(uris);
    }

    private void mergeUris(List<Uri> uris) throws Exception {
        mainChecked(() -> {
            try {
                Object merger = field(activity, "merger");
                merger.getClass().getMethod("mergeSelection", List.class).invoke(merger, uris);
            } catch (Exception error) { throw new RuntimeException(error); }
        });
        awaitMerge();
    }

    private void awaitMerge() throws Exception {
        long deadline = android.os.SystemClock.uptimeMillis() + 60000;
        boolean[] busy = {true};
        String[] lastSnapshot = {"unavailable (no completed main-thread probe)"};
        android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        MergeProbeDeadline.Dispatcher dispatcher = new MergeProbeDeadline.Dispatcher() {
            @Override public boolean post(Runnable callback) { return handler.post(callback); }
            @Override public void remove(Runnable callback) { handler.removeCallbacks(callback); }
        };
        do {
            String[] snapshotResult = new String[1];
            boolean[] busyResult = new boolean[1];
            if (!MergeProbeDeadline.probe(dispatcher, android.os.SystemClock::uptimeMillis,
                    deadline, () -> {
                Object merger = field(activity, "merger");
                Object active = field(field(activity, "retained"), "activeSave");
                boolean merging = (Boolean) field(activity, "merging");
                String snapshot = "merging=" + merging + ", running=" + field(merger, "running")
                        + ", cancelled=" + field(merger, "cancelled")
                        + ", batchStatus=" + field(activity, "batchStatus")
                        + ", queue=" + queue().size() + ", activePhase=" + (active == null ? "none"
                        : (Boolean) field(active, "waitingForPicker") ? "picker" : "writing");
                snapshotResult[0] = snapshot;
                busyResult[0] = merging || active != null;
            })) break;
            lastSnapshot[0] = snapshotResult[0];
            busy[0] = busyResult[0];
            if (!busy[0]) return;
            long remaining = deadline - android.os.SystemClock.uptimeMillis();
            if (remaining > 0) Thread.sleep(Math.min(100, remaining));
        } while (android.os.SystemClock.uptimeMillis() < deadline);
        StringBuilder diagnostic = new StringBuilder("last main snapshot: ").append(lastSnapshot[0]);
        // Folder saves and merges share this executor; include it even after merger detaches.
        boolean workerFound = false;
        try {
        for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
            if (!"antisplit-worker".equals(entry.getKey().getName())) continue;
            workerFound = true;
            diagnostic.append("\nexecutorState=").append(entry.getKey().getState());
            for (StackTraceElement frame : entry.getValue()) diagnostic.append("\nexecutor at ").append(frame);
        }
        if (!workerFound) diagnostic.append("\nexecutor stack unavailable (worker absent)");
        } catch (RuntimeException unavailable) {
            diagnostic.append("\nexecutor stack unavailable: ").append(unavailable.getClass().getSimpleName());
        }
        throw new AssertionError("Merge/save did not finish: " + diagnostic);
    }

    private void checkStatus(String name) {
        mainChecked(() -> {
            int expected = activity.getResources().getIdentifier(name, "string", activity.getPackageName());
            TextView status = activity.findViewById(activity.getResources().getIdentifier(
                    "mergeStatus", "id", activity.getPackageName()));
            if (!status.getText().toString().equals(activity.getString(expected)))
                throw new AssertionError("Wrong status: " + status.getText());
        });
    }

    private void checkOutputs(int count) throws Exception {
        File[] files = output.listFiles();
        if (files == null || files.length != count)
            throw new AssertionError("Expected " + count + " outputs: " + Arrays.toString(files));
        for (File file : files) {
            if (!file.getName().endsWith(".apk") || file.getName().getBytes("UTF-8").length > 240)
                throw new AssertionError("Invalid output name: " + file);
            try (ZipFile zip = new ZipFile(file)) {
                if (zip.getEntry("AndroidManifest.xml") == null) throw new AssertionError("Missing manifest");
                ZipEntry library = zip.getEntry("lib/x86_64/libregression.so");
                if (library == null || library.getMethod() != ZipEntry.STORED
                        || library.getSize() != 256 * 1024) throw new AssertionError("Native library metadata");
                try (DataInputStream in = new DataInputStream(zip.getInputStream(library))) {
                    byte[] block = new byte[16384];
                    for (int offset = 0; offset < library.getSize(); offset += block.length) {
                        in.readFully(block);
                        for (int i = 0; i < block.length; i++)
                            if ((block[i] & 255) != (offset + i) % 251)
                                throw new AssertionError("Native library payload");
                    }
                    if (in.read() != -1) throw new AssertionError("Native library size");
                }
            }
            checkResourceValues(file);
        }
    }

    private void checkResourceValues(File file) throws Exception {
        android.content.pm.PackageManager manager = activity.getPackageManager();
        android.content.pm.PackageInfo info = manager.getPackageArchiveInfo(file.getPath(), 0);
        if (info == null || info.applicationInfo == null) throw new AssertionError("Unreadable APK");
        info.applicationInfo.sourceDir = file.getPath();
        info.applicationInfo.publicSourceDir = file.getPath();
        android.content.res.Resources base = manager.getResourcesForApplication(info.applicationInfo);
        for (String language : new String[]{"de", "en", "fr"}) {
            android.content.res.Configuration config = new android.content.res.Configuration(base.getConfiguration());
            config.setLocale(new java.util.Locale(language));
            android.content.res.Resources resources = new android.content.res.Resources(
                    base.getAssets(), base.getDisplayMetrics(), config);
            for (int i = 0; i < 8; i++) {
                int id = 0x7f010000 + i;
                if (!("shared_" + i).equals(resources.getResourceEntryName(id))
                        || !("shared-value-" + i % 2).equals(resources.getString(id)))
                    throw new AssertionError("Resource changed: " + language + ":" + i);
            }
            String marker = language.equals("de") ? "default-marker" : language + "-marker";
            if (!marker.equals(resources.getString(0x7f010008)))
                throw new AssertionError("Missing locale configuration: " + language);
            for (int i = 0; i < 8; i++) {
                int id = 0x7f020000 + i;
                if (!("sparse_" + i).equals(resources.getResourceEntryName(id))
                        || !("sparse-value-" + i).equals(resources.getString(id)))
                    throw new AssertionError("Sparse resource changed: " + language + ":" + i);
            }
        }
    }

    private void report(String message) {
        Bundle result = new Bundle();
        result.putString("stream", message + "\n");
        sendStatus(0, result);
    }

    @Override public void callActivityOnResume(Activity candidate) {
        super.callActivityOnResume(candidate);
        CountDownLatch signal = resumed;
        if (signal != null && candidate != replacing
                && candidate.getClass() == replacing.getClass()) {
            activity = candidate;
            signal.countDown();
        }
    }

    private void recreateActivity() throws Exception {
        recreateActivity(activity::recreate);
    }

    private void recreateActivity(Checked trigger) throws Exception {
        Activity old = activity;
        replacing = old;
        CountDownLatch signal = new CountDownLatch(1);
        resumed = signal;
        try {
            mainChecked(trigger);
            if (!signal.await(20, TimeUnit.SECONDS)) throw new AssertionError("Recreation timed out");
            waitForIdleSync();
            if (activity == old || !old.isDestroyed()) throw new AssertionError("Activity not replaced");
        } finally {
            resumed = null;
            replacing = null;
        }
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... args)
            throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    private void mainChecked(Checked action) {
        Throwable[] failure = new Throwable[1];
        runOnMainSync(() -> {
            try { action.run(); }
            catch (Throwable error) { failure[0] = error; }
        });
        if (failure[0] instanceof Error) throw (Error) failure[0];
        if (failure[0] != null) throw new RuntimeException(failure[0]);
    }

    private interface Checked { void run() throws Exception; }

    private Object apk(File source, String name) throws Exception {
        Class<?> type = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.MergeController$MergedApk",
                true, activity.getClassLoader());
        java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor(
                File.class, Uri.class, String.class, List.class);
        constructor.setAccessible(true);
        return constructor.newInstance(source, Uri.fromFile(source), name,
                java.util.Collections.singletonList(Uri.fromFile(source)));
    }

    private void addResult(Object apk) throws Exception {
        invoke(field(activity, "results"), "add", new Class<?>[]{Object.class}, apk);
    }

    private void startSave(Object apk, boolean picker) throws Exception {
        invoke(activity, "startSave", new Class<?>[]{apk.getClass(), boolean.class}, apk, picker);
    }

    private Object operation() throws Exception { return field(field(activity, "retained"), "activeSave"); }

    @SuppressWarnings("unchecked") private ArrayDeque<Object> queue() throws Exception {
        return (ArrayDeque<Object>) field(field(activity, "retained"), "saveQueue");
    }

    @SuppressWarnings("unchecked") private Map<Object, String> saved() throws Exception {
        return (Map<Object, String>) field(field(activity, "results"), "savedNames");
    }

    private void pickerResult(int result, Uri uri) throws Exception {
        int request = (Integer) field(activity, "REQUEST_SAVE_AS");
        invoke(activity, "onActivityResult", new Class<?>[]{int.class, int.class, Intent.class},
                request, result, uri == null ? null : new Intent().setData(uri));
    }

    private CountDownLatch blockWorker() throws Exception {
        Class<?> type = Class.forName("com.abdurazaaqmohammed.utils.BackgroundTask", true,
                activity.getClassLoader());
        Field executor = type.getDeclaredField("EXECUTOR");
        executor.setAccessible(true);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ((ExecutorService) executor.get(null)).execute(() -> {
            entered.countDown();
            try {
                if (!release.await(120, TimeUnit.SECONDS)) workerBlockTimedOut = true;
            }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        });
        boolean ready = false;
        try {
            ready = entered.await(20, TimeUnit.SECONDS);
            if (!ready) throw new AssertionError("Worker blocker did not start");
            return release;
        } finally {
            if (!ready) release.countDown();
        }
    }

    private void awaitSaves() throws Exception {
        long deadline = android.os.SystemClock.uptimeMillis() + 30000;
        boolean[] idle = {false};
        do {
            if (workerBlockTimedOut) throw new AssertionError("Worker blocker timed out");
            waitForIdleSync();
            mainChecked(() -> idle[0] = operation() == null && queue().isEmpty());
            if (idle[0]) return;
            android.os.SystemClock.sleep(25);
        } while (android.os.SystemClock.uptimeMillis() < deadline);
        String[] diagnostic = new String[1];
        mainChecked(() -> {
            Object active = operation();
            String phase = active == null ? "idle"
                    : (Boolean) field(active, "waitingForPicker") ? "waitingForPicker" : "writing";
            String name = active == null ? "none" : (String) field(field(active, "apk"), "outputName");
            diagnostic[0] = "phase=" + phase + ", apk=" + name + ", queue=" + queue().size()
                    + ", mergeRunning=" + field(field(activity, "merger"), "running")
                    + ", mergeWorkerPresent=" + (field(field(activity, "merger"), "worker") != null);
        });
        throw new AssertionError("Save queue did not drain: " + diagnostic[0]);
    }

    private static void sameBytes(File expected, File actual) throws Exception {
        try (InputStream a = new java.io.FileInputStream(expected);
             InputStream b = new java.io.FileInputStream(actual)) {
            sameBytes(a, b, actual.toString());
        }
    }

    private static void sameBytes(InputStream expected, InputStream actual, String label) throws Exception {
        byte[] left = new byte[16384], right = new byte[left.length];
        DataInputStream input = new DataInputStream(actual);
        int n;
        while ((n = expected.read(left)) != -1) {
            if (n == 0) throw new AssertionError("No progress: " + label);
            input.readFully(right, 0, n);
            for (int i = 0; i < n; i++)
                if (left[i] != right[i]) throw new AssertionError("Changed bytes: " + label);
        }
        if (input.read() != -1) throw new AssertionError("Extra bytes: " + label);
    }

    private static void fileCount(File directory, int expected) {
        File[] files = directory.listFiles();
        if (files == null || files.length != expected)
            throw new AssertionError("Expected " + expected + " files: " + Arrays.toString(files));
    }

    private void assertRejected(Checked delivery, Intent consumed) {
        mainChecked(() -> {
            Object results = field(activity, "results");
            List<?> files = new ArrayList<>((List<?>) field(results, "files"));
            Map<Object, String> names = new java.util.IdentityHashMap<>(saved());
            Object selected = field(results, "selected");
            Object batchStart = field(results, "batchStart");
            Object status = field(activity, "batchStatus");
            Object retainedStatus = field(field(activity, "retained"), "status");
            Object active = operation();
            List<Object> pending = new ArrayList<>(queue());
            Object merging = field(activity, "merging");
            Object running = field(field(activity, "merger"), "running");
            delivery.run();
            if (field(activity, "results") != results
                    || !files.equals(field(results, "files")) || !names.equals(saved())
                    || !selected.equals(field(results, "selected"))
                    || !batchStart.equals(field(results, "batchStart"))
                    || !status.equals(field(activity, "batchStatus"))
                    || !retainedStatus.equals(field(field(activity, "retained"), "status"))
                    || operation() != active || !pending.equals(new ArrayList<>(queue()))
                    || !merging.equals(field(activity, "merging"))
                    || !running.equals(field(field(activity, "merger"), "running")))
                throw new AssertionError("Rejected input changed merge/results state");
            if (consumed != null && (consumed.getAction() != null || consumed.getData() != null
                    || (consumed.getExtras() != null && !consumed.getExtras().isEmpty())))
                throw new AssertionError("Rejected input intent was not consumed");
        });
    }

    private static java.util.Locale primaryLocale(android.content.res.Configuration config) {
        return android.os.Build.VERSION.SDK_INT >= 24 ? config.getLocales().get(0) : config.locale;
    }

    private void appearanceSettings() throws Exception {
        // The runner restores the preference files. Do not start a check at each recreation.
        mainChecked(() -> set(field(activity, "settings"), "checkForUpdates", false));
        for (String theme : new String[]{"light", "dark", "black", "system"}) {
            android.app.Dialog sheet = UiFeedbackTest.openSettings(activity);
            int button = activity.getResources().getIdentifier(theme + "ThemeButton", "id", activity.getPackageName());
            android.view.View view = sheet.findViewById(button);
            if (((android.widget.Checkable) view).isChecked()) mainChecked(sheet::dismiss);
            else recreateActivity(view::performClick);
            mainChecked(() -> {
                boolean system = theme.equals("system");
                if (system != (Boolean) field(field(activity, "settings"), "systemTheme"))
                    throw new AssertionError("Theme mode did not persist: " + theme);
                boolean night = (activity.getResources().getConfiguration().uiMode
                        & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
                String resolved = system ? (night ? "dark" : "light") : theme;
                String name = resolved.equals("black") ? "md_black_surface" : "md_" + resolved + "_background";
                int color = activity.getResources().getIdentifier(name, "color", activity.getPackageName());
                android.util.TypedValue value = new android.util.TypedValue();
                if (!activity.getTheme().resolveAttribute(android.R.attr.colorBackground, value, true)
                        || value.data != activity.getResources().getColor(color))
                    throw new AssertionError("Wrong background after selecting " + theme);
            });
        }
        report("PASS light, dark, black and system themes: activity background verified");
        int array = activity.getResources().getIdentifier("langs", "array", activity.getPackageName());
        List<String> codes = Arrays.asList(activity.getResources().getStringArray(array));
        if (!"device".equals(codes.get(0)) || !codes.containsAll(Arrays.asList("pt-BR", "pt-PT")))
            throw new AssertionError("Missing system or Portuguese language choice");
        for (int choice = 1; choice <= codes.size(); choice++) {
            final int index = choice % codes.size(); // Return to the device language last.
            String code = codes.get(index);
            if (code.equals(field(field(activity, "settings"), "language"))) continue;
            android.widget.ListView list = UiFeedbackTest.openLanguages(activity);
            recreateActivity(() -> {
                if (codes.size() != list.getCount()) throw new AssertionError("Missing language " + code);
                list.performItemClick(list.getAdapter().getView(index, null, list), index, list.getItemIdAtPosition(index));
            });
            java.util.Locale expected = code.equals("device")
                    ? primaryLocale(android.content.res.Resources.getSystem().getConfiguration())
                    : java.util.Locale.forLanguageTag(code.replace("-r", "-"));
            java.util.Locale actual = primaryLocale(activity.getResources().getConfiguration());
            if (!expected.equals(actual) || (code.equals("device") && field(field(activity, "settings"), "language") != null))
                throw new AssertionError("Expected " + expected + " for " + code + ", got " + actual);
            if (activity.getResources().getConfiguration().getLayoutDirection()
                    != android.text.TextUtils.getLayoutDirectionFromLocale(expected))
                throw new AssertionError("Wrong layout direction for " + code);
            report("PASS language " + code + ": " + actual + " and layout direction verified");
        }
    }

    private void localeAcquisition() {
        mainChecked(() -> {
            android.content.res.Resources system = android.content.res.Resources.getSystem();
            java.util.Locale systemLocale = primaryLocale(system.getConfiguration());
            java.util.Locale previousDefault = java.util.Locale.getDefault();
            android.content.res.Resources target = getTargetContext().getResources();
            android.content.res.Resources current = activity.getResources();
            android.content.res.Configuration targetConfig =
                    new android.content.res.Configuration(target.getConfiguration());
            android.content.res.Configuration activityConfig =
                    new android.content.res.Configuration(current.getConfiguration());
            String uiLanguage = "fr".equals(systemLocale.getLanguage()) ? "en" : "fr";
            Object specs = null;
            try {
                ClassLoader loader = activity.getClassLoader();
                Class<?> helper = Class.forName("com.github.paul035.LocaleHelper", true, loader);
                android.content.Context overridden = (android.content.Context) helper.getMethod(
                        "setLocale", android.content.Context.class, String.class)
                        .invoke(null, activity, uiLanguage);
                java.util.Locale uiLocale = new java.util.Locale(uiLanguage);
                if (!uiLocale.equals(primaryLocale(overridden.getResources().getConfiguration()))
                        || !previousDefault.equals(java.util.Locale.getDefault())
                        || !activityConfig.equals(current.getConfiguration())
                        || !targetConfig.equals(target.getConfiguration()))
                    throw new AssertionError("UI locale override was not scoped to the new context");
                if (!systemLocale.equals(primaryLocale(system.getConfiguration())))
                    throw new AssertionError("UI override changed the system locale");
                Class<?> type = Class.forName("com.abdurazaaqmohammed.utils.DeviceSpecsUtil", true, loader);
                Class<?> logger = Class.forName("com.reandroid.apk.APKLogger", true, loader);
                specs = type.getConstructor(android.content.Context.class, logger)
                        .newInstance(overridden, null);
                String systemSplit = "config." + systemLocale.getLanguage() + ".apk";
                String uiSplit = "config." + uiLanguage + ".apk";
                Object selection = invoke(specs, "selectionFor", new Class<?>[]{List.class},
                        Arrays.asList("base.apk", systemSplit, uiSplit));
                if (!(Boolean) invoke(selection, "includes", new Class<?>[]{String.class}, "base.apk")
                        || !(Boolean) invoke(selection, "language", new Class<?>[]{String.class}, systemSplit)
                        || (Boolean) invoke(selection, "language", new Class<?>[]{String.class}, uiSplit)
                        || (Boolean) invoke(selection, "includes", new Class<?>[]{String.class}, uiSplit))
                    throw new AssertionError("Device language followed the UI override instead of the system");
            } finally {
                if (specs != null) invoke(specs, "release", new Class<?>[0]);
            }
            if (!systemLocale.equals(primaryLocale(system.getConfiguration())))
                throw new AssertionError("System locale changed during locale acquisition test");
        });
        report("PASS device locale acquisition: system language selected despite UI locale override");
    }

    private void incomingSelections(File[] apks, File expected) throws Exception {
        Uri base = Uri.fromFile(apks[0]);
        Uri config = Uri.fromFile(apks[1]);
        List<Intent> malformed = new ArrayList<>();
        malformed.add(new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, new Intent()));
        ArrayList<android.os.Parcelable> mixed = new ArrayList<>();
        mixed.add(base);
        mixed.add(new Intent());
        malformed.add(new Intent(Intent.ACTION_SEND_MULTIPLE)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, mixed));
        ArrayList<android.os.Parcelable> withNull = new ArrayList<>();
        withNull.add(base);
        withNull.add(null);
        malformed.add(new Intent(Intent.ACTION_SEND_MULTIPLE)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, withNull));
        malformed.add(new Intent(Intent.ACTION_SEND));
        malformed.add(new Intent(Intent.ACTION_SEND_MULTIPLE));
        malformed.add(new Intent(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_STREAM, (android.os.Parcelable) null));
        malformed.add(new Intent(Intent.ACTION_SEND_MULTIPLE)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, null));
        for (Intent intent : malformed) {
            // Data must not serve as a fallback for missing or malformed stream extras.
            intent.setData(base).putExtra("regression-marker", true);
            assertRejected(() -> invoke(activity, "handleIntent", new Class<?>[]{Intent.class}, intent), intent);
        }
        android.content.ClipData invalidClip = new android.content.ClipData("APKs",
                new String[]{"application/vnd.android.package-archive"},
                new android.content.ClipData.Item(base));
        invalidClip.addItem(new android.content.ClipData.Item("not a URI"));
        Intent invalidPicked = new Intent();
        invalidPicked.setClipData(invalidClip);
        assertRejected(() -> invoke(activity, "handlePickedDocuments", new Class<?>[]{Intent.class},
                invalidPicked), null);
        checkOutputs(7);
        report("PASS malformed incoming streams and null ClipData URI: rejected atomically; share intents consumed");

        for (boolean clip : new boolean[]{false, true}) {
            List<String> before = Arrays.asList(output.list());
            Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
            if (clip) {
                android.content.ClipData data = new android.content.ClipData("APKs",
                        new String[]{"application/vnd.android.package-archive"},
                        new android.content.ClipData.Item(base));
                data.addItem(new android.content.ClipData.Item(config));
                data.addItem(new android.content.ClipData.Item(base));
                intent.setClipData(data);
            } else {
                intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM,
                        new ArrayList<Uri>(Arrays.asList(base, config, base)));
            }
            mainChecked(() -> invoke(activity, clip ? "handlePickedDocuments" : "handleIntent",
                    new Class<?>[]{Intent.class}, intent));
            awaitMerge();
            checkOutputs(clip ? 9 : 8);
            checkStatus("apk_saved");
            File added = null;
            for (File file : output.listFiles()) {
                if (!before.contains(file.getName())) {
                    if (added != null) throw new AssertionError("Duplicate selection saved twice");
                    added = file;
                }
            }
            if (added == null) throw new AssertionError("Duplicate selection produced no output");
            samePayloads(expected, added);
            mainChecked(() -> {
                Object current = invoke(field(activity, "results"), "current", new Class<?>[0]);
                if (!Arrays.asList(base, config).equals(field(current, "sourceUris")))
                    throw new AssertionError("URI dedup did not preserve input order");
                if (!clip && (intent.getAction() != null || intent.getData() != null
                        || (intent.getExtras() != null && !intent.getExtras().isEmpty())))
                    throw new AssertionError("Share intent was not consumed");
            });
        }
        report("PASS duplicate share/ClipData URIs: one valid output each; input order preserved");
    }

    private void workerBarrier() throws Exception {
        Class<?> type = Class.forName("com.abdurazaaqmohammed.utils.BackgroundTask", true,
                activity.getClassLoader());
        Field executor = type.getDeclaredField("EXECUTOR");
        executor.setAccessible(true);
        CountDownLatch done = new CountDownLatch(1);
        ((ExecutorService) executor.get(null)).execute(done::countDown);
        if (!done.await(20, TimeUnit.SECONDS)) throw new AssertionError("Worker barrier timed out");
        waitForIdleSync();
    }

    @SuppressWarnings("unchecked") private void retainedCleanup(File source) throws Exception {
        File retainedDir = new File(activity.getCacheDir(), "merge_" + java.util.UUID.randomUUID());
        File orphanDir = new File(activity.getCacheDir(), "merge_" + java.util.UUID.randomUUID());
        File retainedFile = new File(retainedDir, "retained.apk");
        File sentinel = new File(orphanDir, "sentinel");
        Object[] item = new Object[1];
        Object[] selected = new Object[1];
        try {
            if (!retainedDir.mkdir() || !orphanDir.mkdir()) throw new AssertionError("Cannot create cleanup fixtures");
            try (InputStream in = new java.io.FileInputStream(source);
                 FileOutputStream out = new FileOutputStream(retainedFile)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            }
            try (FileOutputStream out = new FileOutputStream(sentinel)) { out.write(1); }
            item[0] = apk(retainedFile, "retained.apk");
            mainChecked(() -> {
                selected[0] = field(field(activity, "results"), "selected");
                addResult(item[0]);
                if (saved().containsKey(item[0])) throw new AssertionError("Fixture must be unsaved");
            });
            long old = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(25);
            if (!retainedDir.setLastModified(old) || !orphanDir.setLastModified(old))
                throw new AssertionError("Cannot age cleanup fixtures");
            recreateActivity();
            workerBarrier();
            sameBytes(source, retainedFile);
            if (!retainedDir.isDirectory() || orphanDir.exists())
                throw new AssertionError("Cleanup did not protect retained output and remove orphan");
            report("PASS aged cache cleanup: retained unsaved APK survives; orphan removed");
        } finally {
            try {
                if (item[0] != null) mainChecked(() -> {
                    Object results = field(activity, "results");
                    ((List<Object>) field(results, "files")).remove(item[0]);
                    if (selected[0] != null) set(results, "selected", selected[0]);
                });
            } finally {
                // Delete only the two UUID fixtures and their known children, never a cache tree.
                retainedFile.delete();
                retainedDir.delete();
                sentinel.delete();
                orphanDir.delete();
            }
        }
    }

    @SuppressWarnings("unchecked") private List<android.view.View> windowRoots() throws Exception {
        Class<?> global = Class.forName("android.view.WindowManagerGlobal");
        Method instance = global.getDeclaredMethod("getInstance");
        instance.setAccessible(true);
        Object manager = instance.invoke(null);
        return new ArrayList<>((List<android.view.View>) field(manager, "mViews"));
    }

    private android.app.Dialog rootDialog(android.view.View root) throws Exception {
        Class<?> type = root.getClass();
        while (type != null) {
            try {
                Field window = type.getDeclaredField("mWindow");
                window.setAccessible(true);
                Object owner = ((android.view.Window) window.get(root)).getCallback();
                // AppCompat wraps the Dialog callback. Follow that public wrapper accessor.
                for (int depth = 0; owner != null && !(owner instanceof android.app.Dialog)
                        && depth < 8; depth++) {
                    try {
                        Method wrapped = owner.getClass().getMethod("getWrapped");
                        wrapped.setAccessible(true);
                        Object next = wrapped.invoke(owner);
                        if (next == owner) break;
                        owner = next;
                    }
                    catch (NoSuchMethodException absent) { break; }
                }
                return owner instanceof android.app.Dialog ? (android.app.Dialog) owner : null;
            } catch (NoSuchFieldException absent) { type = type.getSuperclass(); }
        }
        return null;
    }

    private Thread warningWorker(Object merger, Throwable[] outcome) {
        return new Thread(() -> {
            try {
                invoke(merger, "confirmPairipWarning", new Class<?>[0]);
                outcome[0] = new AssertionError("Warning returned without interruption");
            } catch (java.lang.reflect.InvocationTargetException error) {
                outcome[0] = error.getCause();
            } catch (Throwable error) { outcome[0] = error; }
        }, "regression-pairip-warning");
    }

    private void joinWarning(Thread worker, Throwable[] outcome) throws Exception {
        worker.interrupt();
        worker.join(5000);
        if (worker.isAlive()) throw new AssertionError("Warning worker did not stop");
        if (!(outcome[0] instanceof InterruptedException))
            throw new AssertionError("Expected InterruptedException", outcome[0]);
    }

    private void warningInterruption() throws Exception {
        ClassLoader loader = activity.getClassLoader();
        Class<?> type = Class.forName("com.reandroid.Merger", true, loader);
        Class<?> specs = Class.forName("com.abdurazaaqmohammed.utils.DeviceSpecsUtil", true, loader);
        Class<?> logger = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.MyAPKLogger", true, loader);
        Object merger = type.getConstructor(File.class, specs, Activity.class,
                android.content.res.Resources.class, logger, int.class).newInstance(
                activity.getCacheDir(), field(activity, "deviceSpecs"), activity,
                activity.getResources(), field(activity, "logger"), 0);
        List<android.view.View> baseline = new ArrayList<>();
        mainChecked(() -> baseline.addAll(windowRoots()));
        for (boolean late : new boolean[]{false, true}) {
            Throwable[] outcome = new Throwable[1];
            Thread worker = warningWorker(merger, outcome);
            worker.setDaemon(true);
            try {
                if (late) {
                    mainChecked(() -> {
                        worker.start();
                        long deadline = android.os.SystemClock.uptimeMillis() + 5000;
                        boolean waiting = false;
                        while (worker.isAlive() && android.os.SystemClock.uptimeMillis() < deadline) {
                            if (worker.getState() == Thread.State.TIMED_WAITING) {
                                for (StackTraceElement frame : worker.getStackTrace())
                                    if (frame.getMethodName().equals("confirmPairipWarning")) waiting = true;
                                if (waiting) break;
                            }
                            Thread.yield();
                        }
                        if (!waiting) throw new AssertionError("Warning did not enqueue its UI callback");
                        // Main remains occupied: the queued show callback cannot run before interruption.
                        joinWarning(worker, outcome);
                    });
                } else {
                    worker.start();
                    boolean[] visible = {false};
                    long deadline = android.os.SystemClock.uptimeMillis() + 10000;
                    do {
                        mainChecked(() -> {
                            for (android.view.View root : windowRoots()) {
                                if (!baseline.contains(root)) {
                                    android.app.Dialog dialog = rootDialog(root);
                                    if (dialog != null && dialog.isShowing()) visible[0] = true;
                                }
                            }
                        });
                        if (visible[0]) break;
                        android.os.SystemClock.sleep(20);
                    } while (android.os.SystemClock.uptimeMillis() < deadline);
                    if (!visible[0]) throw new AssertionError("Warning dialog was not shown");
                    joinWarning(worker, outcome);
                }
                waitForIdleSync();
                mainChecked(() -> {
                    for (android.view.View root : windowRoots())
                        if (!baseline.contains(root)) throw new AssertionError("Warning left an attached window");
                });
            } finally {
                worker.interrupt();
                worker.join(5000);
                waitForIdleSync();
                mainChecked(() -> {
                    for (android.view.View root : windowRoots()) {
                        if (!baseline.contains(root)) {
                            android.app.Dialog dialog = rootDialog(root);
                            if (dialog != null) dialog.dismiss();
                        }
                    }
                });
                if (worker.isAlive()) {
                    worker.interrupt();
                    worker.join(5000);
                    if (worker.isAlive()) throw new AssertionError("Warning worker survived cleanup");
                }
            }
        }
        report("PASS Pairip warning interruption: visible dialog dismissed; late show skipped");
    }

    @SuppressWarnings("unchecked") private void cancellationStatus(File source) throws Exception {
        Object produced = apk(source, "callback-only.apk");
        mainChecked(() -> {
            Object results = field(activity, "results");
            List<Object> files = (List<Object>) field(results, "files");
            List<Object> originalFiles = new ArrayList<>(files);
            Map<Object, String> originalNames = new java.util.IdentityHashMap<>(saved());
            Object selected = field(results, "selected");
            Object batchStart = field(results, "batchStart");
            Object retained = field(activity, "retained");
            Object mergeFailed = field(retained, "mergeFailed");
            Object status = field(activity, "batchStatus");
            Object merging = field(activity, "merging");
            Object listener = field(activity, "mergeListener");
            try {
                for (int variant = 0; variant < 3; variant++) {
                    invoke(listener, "onMergeStarted", new Class<?>[0]);
                    if (variant < 2) invoke(listener, "onMergeFailed", new Class<?>[]{Throwable.class},
                            new java.io.IOException("Injected callback failure"));
                    if (variant == 1) addResult(produced); // No auto-save and no actual worker.
                    ((android.view.View) field(activity, "cancelButton")).performClick();
                    int cancelling = activity.getResources().getIdentifier(
                            "merge_cancelling", "string", activity.getPackageName());
                    if (!Integer.valueOf(cancelling).equals(field(activity, "batchStatus")))
                        throw new AssertionError("Cancel did not replace the display status");
                    invoke(listener, "onBatchFinished", new Class<?>[]{boolean.class}, true);
                    String expected = variant == 0 ? "merge_failed_title"
                            : variant == 1 ? "expressive_finished_errors" : "merge_cancelled";
                    int id = activity.getResources().getIdentifier(expected, "string", activity.getPackageName());
                    TextView label = activity.findViewById(activity.getResources().getIdentifier(
                            "mergeStatus", "id", activity.getPackageName()));
                    if (!Integer.valueOf(id).equals(field(activity, "batchStatus"))
                            || !activity.getString(id).equals(label.getText().toString()))
                        throw new AssertionError("Wrong callback cancellation outcome: " + expected);
                }
            } finally {
                files.clear();
                files.addAll(originalFiles);
                saved().clear();
                saved().putAll(originalNames);
                set(results, "selected", selected);
                set(results, "batchStart", batchStart);
                set(retained, "mergeFailed", mergeFailed);
                set(activity, "batchStatus", status);
                set(activity, "merging", merging);
                invoke(activity, "renderStatus", new Class<?>[0]);
            }
        });
        report("PASS cancellation status callbacks: failure retained with/without output; cancellation-only control");
    }

    @SuppressWarnings("unchecked") private Map<Object, Throwable> saveFailures() throws Exception {
        return (Map<Object, Throwable>) field(field(activity, "retained"), "saveFailures");
    }

    private void retryWarning(boolean expected) {
        mainChecked(() -> {
            TextView error = activity.findViewById(activity.getResources().getIdentifier(
                    "errorField", "id", activity.getPackageName()));
            if (expected != (error.length() > 0 && error.getVisibility() == android.view.View.VISIBLE))
                throw new AssertionError("Wrong inline retry warning: " + error.getText());
        });
    }

    @SuppressWarnings("unchecked") private void perOutputRetries(File source) throws Exception {
        File directory = new File(output.getParentFile(), "retry-" + java.util.UUID.randomUUID());
        if (!directory.mkdir()) throw new AssertionError("Cannot create retry directory");
        File blocker = new File(directory, "not-a-directory");
        try (FileOutputStream out = new FileOutputStream(blocker)) { out.write(1); }
        Object a = apk(source, "retry-a.apk");
        Object b = apk(source, "retry-b.apk");
        List<Object> originalFiles = new ArrayList<>();
        Map<Object, String> originalNames = new java.util.IdentityHashMap<>();
        Map<Object, Throwable> originalFailures = new java.util.IdentityHashMap<>();
        Map<String, Object> resultFields = new java.util.HashMap<>();
        Map<String, Object> stateFields = new java.util.HashMap<>();
        Object[] originalSettings = new Object[2];
        Object[] originalStatus = new Object[1];
        mainChecked(() -> {
            Object results = field(activity, "results");
            originalFiles.addAll((List<Object>) field(results, "files"));
            originalNames.putAll(saved());
            originalFailures.putAll(saveFailures());
            for (String name : new String[]{"selected", "batchStart"}) resultFields.put(name, field(results, name));
            Object retained = field(activity, "retained");
            for (String name : new String[]{"status", "log", "error", "mergeError", "errorSaveOwned", "mergeFailed"})
                stateFields.put(name, field(retained, name));
            originalStatus[0] = field(activity, "batchStatus");
            Object settings = field(activity, "settings");
            originalSettings[0] = field(settings, "saveMode");
            originalSettings[1] = field(settings, "outputFolder");
        });
        try {
            mainChecked(() -> {
                // Isolate these test-only retry results from earlier deliberate failures.
                ((List<?>) field(field(activity, "results"), "files")).clear();
                saved().clear();
                saveFailures().clear();
                Object listener = field(activity, "mergeListener");
                invoke(listener, "onMergeStarted", new Class<?>[0]);
                addResult(a);
                addResult(b);
                invoke(listener, "onBatchFinished", new Class<?>[]{boolean.class}, false);
                Object settings = field(activity, "settings");
                set(settings, "saveMode", 2);
                set(settings, "outputFolder", blocker.getPath());
                startSave(a, false);
                queue().add(b);
            });
            awaitSaves();
            mainChecked(() -> {
                if (saveFailures().size() != 2 || !saveFailures().containsKey(a) || !saveFailures().containsKey(b))
                    throw new AssertionError("Both valid-source saves must fail separately");
            });
            recreateActivity();
            checkStatus("expressive_finished_errors");
            retryWarning(true);
            IntentFilter filter = new IntentFilter(Intent.ACTION_CREATE_DOCUMENT);
            filter.addCategory(Intent.CATEGORY_OPENABLE);
            filter.addDataType("application/vnd.android.package-archive");
            ActivityMonitor picker = new ActivityMonitor(filter, null, true);
            addMonitor(picker);
            try {
                mainChecked(() -> {
                    startSave(a, true);
                    pickerResult(Activity.RESULT_CANCELED, null);
                    if (saveFailures().size() != 2) throw new AssertionError("Cancelled retry cleared failure");
                });
            } finally { removeMonitor(picker); }
            mainChecked(() -> {
                Object settings = field(activity, "settings");
                set(settings, "outputFolder", directory.getPath());
                // Recreation correctly changed the regular-file destination to SAVE_ASK.
                set(settings, "saveMode", 2);
                startSave(a, false);
            });
            awaitSaves();
            sameBytes(source, new File(directory, "retry-a.apk"));
            mainChecked(() -> {
                if (saveFailures().size() != 1 || !saveFailures().containsKey(b) || saved().get(a) == null)
                    throw new AssertionError("Retry A cleared another APK failure");
            });
            checkStatus("expressive_finished_errors");
            retryWarning(true);
            mainChecked(() -> startSave(b, false));
            awaitSaves();
            sameBytes(source, new File(directory, "retry-b.apk"));
            mainChecked(() -> {
                if (!saveFailures().isEmpty() || saved().get(b) == null)
                    throw new AssertionError("Retry B did not clear its failure");
            });
            checkStatus("apk_saved");
            retryWarning(false);
            // A successful save must not remove a separate merge diagnostic.
            mainChecked(() -> {
                Object listener = field(activity, "mergeListener");
                invoke(listener, "onMergeStarted", new Class<?>[0]);
                addResult(a);
                invoke(listener, "onMergeFailed", new Class<?>[]{Throwable.class}, new java.io.IOException("Retry control"));
                invoke(listener, "onBatchFinished", new Class<?>[]{boolean.class}, false);
                startSave(a, false);
            });
            awaitSaves();
            checkStatus("expressive_finished_errors");
            retryWarning(true);
            mainChecked(() -> {
                Object retained = field(activity, "retained");
                if (!(Boolean) field(retained, "mergeFailed") || field(retained, "mergeError") == null
                        || !saveFailures().isEmpty()) throw new AssertionError("Save success removed merge failure");
            });
            fileCount(directory, 4); // blocker, A, B, collision-safe A retry
            report("PASS per-output retries: cancellation retains failures; each success clears only its APK; merge error survives");
        } finally {
            mainChecked(() -> {
                Object results = field(activity, "results");
                List<Object> files = (List<Object>) field(results, "files");
                files.clear();
                files.addAll(originalFiles);
                saved().clear();
                saved().putAll(originalNames);
                saveFailures().clear();
                saveFailures().putAll(originalFailures);
                for (Map.Entry<String, Object> entry : resultFields.entrySet()) set(results, entry.getKey(), entry.getValue());
                Object retained = field(activity, "retained");
                for (Map.Entry<String, Object> entry : stateFields.entrySet()) set(retained, entry.getKey(), entry.getValue());
                set(activity, "batchStatus", originalStatus[0]);
                Object settings = field(activity, "settings");
                set(settings, "saveMode", originalSettings[0]);
                set(settings, "outputFolder", originalSettings[1]);
                invoke(activity, "renderStatus", new Class<?>[0]);
            });
        }
    }

    private void densitySelection() throws Exception {
        File root = new File(activity.getCacheDir(), "density-selection-" + java.util.UUID.randomUUID());
        File archive = new File(root, "Density.apks");
        File destination = new File(root, "outputs");
        if (!destination.mkdirs()) throw new AssertionError("Cannot create density fixture folder");
        try (InputStream in = getContext().getAssets().open("Density.apks");
             FileOutputStream out = new FileOutputStream(archive)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        }
        Object[] previous = new Object[3];
        mainChecked(() -> {
            Object settings = field(activity, "settings");
            previous[0] = field(settings, "saveMode");
            previous[1] = field(settings, "outputFolder");
            previous[2] = field(settings, "signApk");
        });
        try {
            mainChecked(() -> {
                List<String> names = Arrays.asList("base.apk", "config.hdpi.apk", "config.nodpi.apk", "config.anydpi.apk",
                        "feature/config.xxhdpi.apk");
                Class<?> type = Class.forName("com.abdurazaaqmohammed.utils.DeviceSpecsUtil$Selection", true, activity.getClassLoader());
                java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor(List.class, String.class, String.class, String.class);
                constructor.setAccessible(true);
                Object exact = constructor.newInstance(names, "x86_64", "hdpi", "en");
                List<String> excluded = new ArrayList<>();
                for (String name : names) {
                    boolean included = (Boolean) invoke(exact, "includes", new Class<?>[]{String.class}, name);
                    if (!included) excluded.add(name);
                    if (!included || (!name.equals("base.apk")
                            && !(Boolean) invoke(exact, "density", new Class<?>[]{String.class}, name)))
                        throw new AssertionError("Exact density selection lost " + name);
                }
                List<String> fallbackNames = Arrays.asList("base.apk", "config.hdpi.apk", "config.nodpi.apk",
                        "config.anydpi.apk", "one/config.xxhdpi.apk", "two/config.xxhdpi.apk");
                Object fallback = constructor.newInstance(fallbackNames, "x86_64", "mdpi", "en");
                for (String name : fallbackNames) {
                    boolean expected = true; // Each directory keeps its own numeric fallback.
                    if ((Boolean) invoke(fallback, "includes", new Class<?>[]{String.class}, name) != expected
                            || (!name.equals("base.apk") && (Boolean) invoke(fallback, "density", new Class<?>[]{String.class}, name) != expected))
                        throw new AssertionError("Universal/numeric fallback mismatch: " + name);
                }
                Object preset = invoke(field(activity, "deviceSpecs"), "selectionFor", new Class<?>[]{List.class}, names);
                for (String name : names) {
                    boolean included = (Boolean) invoke(preset, "includes", new Class<?>[]{String.class}, name);
                    if (!included || (!name.equals("base.apk")
                            && !(Boolean) invoke(preset, "density", new Class<?>[]{String.class}, name)))
                        throw new AssertionError("Automatic device preset lost universal/numeric fallback: " + name);
                }
                Object settings = field(activity, "settings");
                set(settings, "saveMode", 2);
                set(settings, "outputFolder", destination.getPath());
                set(settings, "signApk", true);
                invoke(field(activity, "merger"), "mergeArchive", new Class<?>[]{Uri.class, List.class},
                        Uri.fromFile(archive), excluded);
            });
            awaitMerge();
            fileCount(destination, 1);
            File result = destination.listFiles()[0];
            android.content.pm.PackageManager manager = activity.getPackageManager();
            android.content.pm.PackageInfo info = manager.getPackageArchiveInfo(result.getPath(), 0);
            if (info == null || info.applicationInfo == null) throw new AssertionError("Unreadable density output");
            info.applicationInfo.sourceDir = result.getPath();
            info.applicationInfo.publicSourceDir = result.getPath();
            android.content.res.Resources resources = manager.getResourcesForApplication(info.applicationInfo);
            String[] qualifiers = {"hdpi", "nodpi", "anydpi", "xxhdpi"};
            for (int i = 0; i < qualifiers.length; i++) {
                int id = 0x7f01000a + i;
                if (!(qualifiers[i] + "-retained").equals(resources.getString(id))
                        || !("density_" + qualifiers[i] + "_marker").equals(resources.getResourceEntryName(id)))
                    throw new AssertionError("Density marker missing: " + qualifiers[i]);
            }
            for (String language : new String[]{"de", "en"}) {
                android.content.res.Configuration config = new android.content.res.Configuration(resources.getConfiguration());
                config.setLocale(new java.util.Locale(language));
                android.content.res.Resources localized = new android.content.res.Resources(resources.getAssets(), resources.getDisplayMetrics(), config);
                for (int i = 0; i < 8; i++)
                    if (!("shared-value-" + i % 2).equals(localized.getString(0x7f010000 + i)))
                        throw new AssertionError("Density merge changed shared resource");
                if (!(language.equals("en") ? "en-marker" : "default-marker").equals(localized.getString(0x7f010008)))
                    throw new AssertionError("Density merge changed base locale marker");
            }
            mainChecked(() -> {
                Object current = invoke(field(activity, "results"), "current", new Class<?>[0]);
                int finished = activity.getResources().getIdentifier("expressive_finished", "string", activity.getPackageName());
                if (!result.getName().equals(saved().get(current)) || !Integer.valueOf(finished).equals(field(activity, "batchStatus")))
                    throw new AssertionError("Density merge did not finish and save");
            });
        } finally {
            mainChecked(() -> {
                Object settings = field(activity, "settings");
                set(settings, "saveMode", previous[0]);
                set(settings, "outputFolder", previous[1]);
                set(settings, "signApk", previous[2]);
            });
        }
    }

    private void automaticFeatureSelection() throws Exception {
        File archive = new File(output.getParentFile(), "Feature.apks");
        try (InputStream in = getContext().getAssets().open("Feature.apks");
             FileOutputStream out = new FileOutputStream(archive)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        }
        Object[] previous = new Object[2];
        mainChecked(() -> {
            Object settings = field(activity, "settings");
            previous[0] = field(settings, "selectSplitsForDevice");
            previous[1] = field(settings, "showDialog");
        });
        List<String> before = Arrays.asList(output.list());
        try {
            mainChecked(() -> {
                Object selection = invoke(field(activity, "deviceSpecs"), "selectionFor",
                        new Class<?>[]{List.class}, Arrays.asList("base.apk", "config.en.apk", "split_feature_camera.apk"));
                if (!(Boolean) invoke(selection, "includes", new Class<?>[]{String.class}, "split_feature_camera.apk"))
                    throw new AssertionError("Device preset excluded an unrecognized feature split");
                Object settings = field(activity, "settings");
                set(settings, "selectSplitsForDevice", true);
                set(settings, "showDialog", false);
                invoke(field(activity, "merger"), "mergeArchive", new Class<?>[]{Uri.class, List.class},
                        Uri.fromFile(archive), null);
            });
            awaitMerge();
            fileCount(output, 12);
            checkStatus("apk_saved");
            File added = null;
            for (File file : output.listFiles()) if (!before.contains(file.getName())) {
                if (added != null) throw new AssertionError("Feature merge saved twice");
                added = file;
            }
            if (added == null) throw new AssertionError("Feature merge produced no output");
            android.content.pm.PackageManager manager = activity.getPackageManager();
            android.content.pm.PackageInfo info = manager.getPackageArchiveInfo(added.getPath(), 0);
            if (info == null || info.applicationInfo == null) throw new AssertionError("Unreadable feature output");
            info.applicationInfo.sourceDir = added.getPath();
            info.applicationInfo.publicSourceDir = added.getPath();
            android.content.res.Resources base = manager.getResourcesForApplication(info.applicationInfo);
            for (String language : new String[]{"de", "en"}) {
                android.content.res.Configuration config = new android.content.res.Configuration(base.getConfiguration());
                config.setLocale(new java.util.Locale(language));
                android.content.res.Resources resources = new android.content.res.Resources(
                        base.getAssets(), base.getDisplayMetrics(), config);
                if (!"camera-feature-retained".equals(resources.getString(0x7f010009))
                        || !"feature_camera_marker".equals(resources.getResourceEntryName(0x7f010009)))
                    throw new AssertionError("Automatic selection lost the feature resource");
                for (int i = 0; i < 8; i++)
                    if (!("shared-value-" + i % 2).equals(resources.getString(0x7f010000 + i)))
                        throw new AssertionError("Feature merge changed a shared resource");
                if (!(language.equals("en") ? "en-marker" : "default-marker")
                        .equals(resources.getString(0x7f010008)))
                    throw new AssertionError("Feature merge changed the base locale marker");
            }
            report("PASS automatic device selection: feature resource retained; base/shared resources unchanged");
        } finally {
            mainChecked(() -> {
                Object settings = field(activity, "settings");
                set(settings, "selectSplitsForDevice", previous[0]);
                set(settings, "showDialog", previous[1]);
            });
        }
    }

    private void queuedWorkerCancellation(File archive, File expected) throws Exception {
        File directory = new File(output.getParentFile(), "queued-cancel-" + java.util.UUID.randomUUID());
        if (!directory.mkdir()) throw new AssertionError("Cannot create cancellation output folder");
        Object[] previous = new Object[3];
        mainChecked(() -> {
            Object settings = field(activity, "settings");
            previous[0] = field(settings, "saveMode");
            previous[1] = field(settings, "outputFolder");
            previous[2] = field(settings, "selectSplitsForDevice");
            set(settings, "saveMode", 2);
            set(settings, "outputFolder", directory.getPath());
            set(settings, "selectSplitsForDevice", false);
        });
        try {
            List<Object> postStartFiles = new ArrayList<>();
            Map<Object, String> postStartNames = new java.util.IdentityHashMap<>();
            Object[] postStartPosition = new Object[2];
            CountDownLatch release = blockWorker();
            try {
                mainChecked(() -> {
                    Object merger = field(activity, "merger");
                    invoke(merger, "mergeSelection", new Class<?>[]{List.class},
                            Arrays.asList(Uri.fromFile(archive), Uri.fromFile(archive)));
                    if (!(Boolean) field(merger, "running") || !(Boolean) field(activity, "merging")
                            || field(merger, "worker") != null)
                        throw new AssertionError("Real merge was not queued behind the blocker");
                    Object results = field(activity, "results");
                    postStartFiles.addAll((List<?>) field(results, "files"));
                    postStartNames.putAll(saved());
                    postStartPosition[0] = field(results, "selected");
                    postStartPosition[1] = field(results, "batchStart");
                    ((android.view.View) field(activity, "cancelButton")).performClick();
                    if (!(Boolean) field(merger, "cancelled") || field(merger, "worker") != null)
                        throw new AssertionError("Cancel did not reach the queued merge");
                });
            } finally { release.countDown(); }
            awaitMerge();
            workerBarrier();
            checkStatus("merge_cancelled");
            fileCount(directory, 0);
            mainChecked(() -> {
                Object merger = field(activity, "merger");
                Object results = field(activity, "results");
                if ((Boolean) field(merger, "running") || field(merger, "worker") != null
                        || (Boolean) field(activity, "merging") || operation() != null || !queue().isEmpty())
                    throw new AssertionError("Cancelled merge left pending work");
                if (!postStartFiles.equals(field(results, "files")) || !postStartNames.equals(saved())
                        || !postStartPosition[0].equals(field(results, "selected"))
                        || !postStartPosition[1].equals(field(results, "batchStart")))
                    throw new AssertionError("Queued cancellation produced or changed a result");
            });
            // Submit real work on the same executor after cancellation, without resetting its thread.
            merge(archive);
            workerBarrier();
            fileCount(directory, 1);
            File recovered = directory.listFiles()[0];
            samePayloads(expected, recovered);
            checkResourceValues(recovered);
            mainChecked(() -> {
                Object merger = field(activity, "merger");
                Object current = invoke(field(activity, "results"), "current", new Class<?>[0]);
                if (!recovered.getName().equals(saved().get(current))
                        || (Boolean) field(merger, "running") || field(merger, "worker") != null
                        || operation() != null || !queue().isEmpty())
                    throw new AssertionError("Shared worker did not recover after queued cancellation");
            });
            report("PASS real queued-worker cancellation: no output/result; next merge saved valid payload");
        } finally {
            mainChecked(() -> {
                Object settings = field(activity, "settings");
                set(settings, "saveMode", previous[0]);
                set(settings, "outputFolder", previous[1]);
                set(settings, "selectSplitsForDevice", previous[2]);
            });
        }
    }

    private void completedWorkerCancellation(File archive, File expected) throws Exception {
        File directory = new File(output.getParentFile(), "delivery-cancel-" + java.util.UUID.randomUUID());
        if (!directory.mkdir()) throw new AssertionError("Cannot create delivery cancellation folder");
        File sentinelFile = new File(directory, "retained-source.apk");
        try (InputStream in = new java.io.FileInputStream(expected);
             FileOutputStream out = new FileOutputStream(sentinelFile)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        }
        Object sentinel = apk(sentinelFile, "delivery-retained.apk");
        Object merger = field(activity, "merger");
        Object listener = field(merger, "listener");
        Object[] previous = new Object[3];
        int[] callbacks = new int[4]; // started, merged, failed, finished
        List<Object> postStart = new ArrayList<>();
        Map<Object, Throwable> retainedFailures = new java.util.IdentityHashMap<>();
        List<File> undelivered = new ArrayList<>();
        java.util.Set<String> cacheBefore = new java.util.HashSet<>(Arrays.asList(activity.getCacheDir().list()));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch releaseMain = new CountDownLatch(1);
        CountDownLatch mainDone = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
        mainChecked(() -> {
            Object settings = field(activity, "settings");
            previous[0] = field(settings, "saveMode");
            previous[1] = field(settings, "outputFolder");
            previous[2] = field(settings, "selectSplitsForDevice");
            set(settings, "saveMode", 2);
            set(settings, "outputFolder", directory.getPath());
            set(settings, "selectSplitsForDevice", false);
            addResult(sentinel);
            Class<?> contract = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.MergeController$Listener",
                    true, activity.getClassLoader());
            Object observer = java.lang.reflect.Proxy.newProxyInstance(activity.getClassLoader(),
                    new Class<?>[]{contract}, (proxy, method, args) -> {
                        String name = method.getName();
                        if (name.equals("onMergeStarted")) callbacks[0]++;
                        else if (name.equals("onMerged")) callbacks[1]++;
                        else if (name.equals("onMergeFailed")) callbacks[2]++;
                        else if (name.equals("onBatchFinished")) {
                            callbacks[3]++;
                            if (!Boolean.TRUE.equals(args[0]))
                                failure.compareAndSet(null, new AssertionError("Delivery cancellation finished without cancellation"));
                        }
                        try {
                            method.setAccessible(true);
                            return method.invoke(listener, args);
                        } catch (Throwable error) {
                            failure.compareAndSet(null, error);
                            return null;
                        }
                    });
            set(merger, "listener", observer);
        });
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    invoke(merger, "mergeArchive", new Class<?>[]{Uri.class, List.class}, Uri.fromFile(archive), null);
                    postStart.addAll((List<?>) field(field(activity, "results"), "files"));
                    retainedFailures.putAll(saveFailures());
                    started.countDown();
                    if (!releaseMain.await(90, TimeUnit.SECONDS))
                        throw new AssertionError("Delivery cancellation main gate timed out");
                    if (failure.get() == null) {
                        if (field(merger, "worker") != null || !(Boolean) field(merger, "running"))
                            throw new AssertionError("Worker not detached before UI cancellation");
                        ((android.view.View) field(activity, "cancelButton")).performClick();
                    }
                } catch (Throwable error) { failure.compareAndSet(null, error); }
                finally { started.countDown(); mainDone.countDown(); }
            });
            try {
                if (!started.await(10, TimeUnit.SECONDS)) throw new AssertionError("Merge did not start");
                if (failure.get() != null) throw new AssertionError("Main merge setup failed", failure.get());
                Class<?> background = Class.forName("com.abdurazaaqmohammed.utils.BackgroundTask", true, activity.getClassLoader());
                Field executor = background.getDeclaredField("EXECUTOR");
                executor.setAccessible(true);
                CountDownLatch barrier = new CountDownLatch(1);
                boolean[] interrupted = new boolean[1];
                ((ExecutorService) executor.get(null)).execute(() -> {
                    interrupted[0] = Thread.currentThread().isInterrupted();
                    barrier.countDown();
                });
                if (!barrier.await(60, TimeUnit.SECONDS)) throw new AssertionError("Actual merge worker did not finish");
                if (interrupted[0]) throw new AssertionError("Completed worker retained interruption");
                for (File file : activity.getCacheDir().listFiles())
                    if (file.getName().startsWith("merge_") && !cacheBefore.contains(file.getName())) undelivered.add(file);
                if (undelivered.size() != 1) throw new AssertionError("Expected one undelivered merge directory");
                File[] pending = undelivered.get(0).listFiles();
                if (pending == null || pending.length != 1) throw new AssertionError("Expected completed undelivered APK");
                samePayloads(expected, pending[0]);
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            } finally { releaseMain.countDown(); }
            if (!mainDone.await(10, TimeUnit.SECONDS)) throw new AssertionError("Main gate did not release");
            if (failure.get() != null) throw new AssertionError("Delivery cancellation failed", failure.get());
            awaitMerge();
            if (failure.get() != null) throw new AssertionError("Delivery callback failed", failure.get());
            checkStatus("merge_cancelled");
            for (File file : undelivered) if (file.exists()) throw new AssertionError("Undelivered APK directory leaked");
            fileCount(directory, 1); // Only the earlier unsaved sentinel, never a published output.
            sameBytes(expected, sentinelFile);
            mainChecked(() -> {
                if (!postStart.equals(field(field(activity, "results"), "files")) || saved().containsKey(sentinel)
                        || !postStart.contains(sentinel) || operation() != null || !queue().isEmpty()
                        || callbacks[0] != 1 || callbacks[1] != 0 || callbacks[2] != 0 || callbacks[3] != 1
                        || (Boolean) field(merger, "running") || field(merger, "worker") != null)
                    throw new AssertionError("Delivery cancellation changed results or delivered extra callbacks");
                set(merger, "listener", listener);
            });
            merge(archive);
            fileCount(directory, 2);
            checkStatus(retainedFailures.isEmpty() ? "apk_saved" : "expressive_finished_errors");
            for (File file : directory.listFiles()) if (!file.equals(sentinelFile)) samePayloads(expected, file);
            sameBytes(expected, sentinelFile);
            mainChecked(() -> {
                int finished = activity.getResources().getIdentifier(
                        "expressive_finished", "string", activity.getPackageName());
                Object current = invoke(field(activity, "results"), "current", new Class<?>[0]);
                if (saved().containsKey(sentinel) || (Boolean) field(merger, "running")
                        || field(merger, "worker") != null || operation() != null || !queue().isEmpty()
                        || !retainedFailures.equals(saveFailures()) || saved().get(current) == null
                        || !Integer.valueOf(finished).equals(field(activity, "batchStatus")))
                    throw new AssertionError("Next merge did not recover cleanly");
            });
            report("PASS completed-worker cancellation: queued output discarded once; retained unsaved APK intact; next merge saved");
        } finally {
            releaseMain.countDown();
            if (!mainDone.await(10, TimeUnit.SECONDS)) throw new AssertionError("Main gate cleanup timed out");
            mainChecked(() -> {
                set(merger, "listener", listener);
                Object settings = field(activity, "settings");
                set(settings, "saveMode", previous[0]);
                set(settings, "outputFolder", previous[1]);
                set(settings, "selectSplitsForDevice", previous[2]);
            });
        }
    }

    private void lifecycleSaves(File source) throws Exception {
        File directory = new File(output.getParentFile(), "lifecycle");
        if (!directory.mkdir()) throw new AssertionError("Cannot create lifecycle folder");
        IntentFilter filter = new IntentFilter(Intent.ACTION_CREATE_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        filter.addDataType("application/vnd.android.package-archive");
        // A blocking monitor with no result prevents both external UI and automatic callbacks.
        ActivityMonitor picker = new ActivityMonitor(filter, null, true);
        addMonitor(picker);
        try {
            for (boolean success : new boolean[]{true, false}) {
                Object item = apk(source, success ? "picker-success.apk" : "picker-cancel.apk");
                Object[] op = new Object[1];
                int hits = picker.getHits();
                mainChecked(() -> {
                    addResult(item);
                    startSave(item, true);
                    op[0] = operation();
                    if (op[0] == null || !(Boolean) field(op[0], "waitingForPicker"))
                        throw new AssertionError("Picker operation missing");
                });
                recreateActivity();
                mainChecked(() -> {
                    if (operation() != op[0] || field(operation(), "apk") != item
                            || !(Boolean) field(operation(), "waitingForPicker"))
                        throw new AssertionError("Picker identity lost during recreation");
                    if (picker.getHits() != hits + 1) throw new AssertionError("Picker relaunched");
                });
                File destination = new File(directory, "picker-success.apk");
                CountDownLatch release = blockWorker();
                try {
                    mainChecked(() -> {
                        pickerResult(success ? Activity.RESULT_OK : Activity.RESULT_CANCELED,
                                success ? Uri.fromFile(destination) : null);
                        if (success) {
                            if (operation() != op[0] || (Boolean) field(operation(), "waitingForPicker"))
                                throw new AssertionError("Picker did not enter writing state");
                            pickerResult(Activity.RESULT_CANCELED, null);
                            pickerResult(Activity.RESULT_OK, Uri.fromFile(new File(directory, "unexpected.apk")));
                            if (operation() != op[0]) throw new AssertionError("Unmatched result cleared write");
                        }
                    });
                } finally { release.countDown(); }
                awaitSaves();
                mainChecked(() -> {
                    if (saved().containsKey(item) != success) throw new AssertionError("Wrong saved APK identity");
                    if (picker.getHits() != hits + 1) throw new AssertionError("Extra picker launch");
                });
                if (success) sameBytes(source, destination);
                fileCount(directory, 1);
            }
            report("PASS recreated picker: success/cancel matched once; stale write results ignored");

            mainChecked(() -> {
                Object settings = field(activity, "settings");
                set(settings, "saveMode", 2);
                set(settings, "outputFolder", directory.getPath());
            });
            Object first = apk(source, "queued-first.apk");
            Object second = apk(source, "queued-second.apk");
            Object[] op = new Object[1];
            CountDownLatch release = blockWorker();
            try {
                mainChecked(() -> {
                    addResult(first);
                    addResult(second);
                    startSave(first, false);
                    queue().add(second);
                    op[0] = operation();
                });
                recreateActivity();
                mainChecked(() -> {
                    if (operation() != op[0] || field(operation(), "apk") != first
                            || queue().size() != 1 || queue().peek() != second)
                        throw new AssertionError("Folder queue lost during recreation");
                    pickerResult(Activity.RESULT_CANCELED, null);
                    if (operation() != op[0]) throw new AssertionError("Unmatched picker cancelled folder save");
                });
            } finally { release.countDown(); }
            awaitSaves();
            sameBytes(source, new File(directory, "queued-first.apk"));
            sameBytes(source, new File(directory, "queued-second.apk"));
            fileCount(directory, 3);
            mainChecked(() -> {
                if (!"queued-first.apk".equals(saved().get(first))
                        || !"queued-second.apk".equals(saved().get(second)))
                    throw new AssertionError("Queued save identity mismatch");
            });
            report("PASS recreated folder queue: both APKs saved exactly once with correct identity");

            Object broken = apk(new File(directory, "missing-source.apk"), "failed.apk");
            Object next = apk(source, "after-failure.apk");
            release = blockWorker();
            try {
                mainChecked(() -> {
                    addResult(broken);
                    addResult(next);
                    startSave(broken, false);
                    queue().add(next);
                });
                recreateActivity();
            } finally { release.countDown(); }
            awaitSaves();
            sameBytes(source, new File(directory, "after-failure.apk"));
            fileCount(directory, 4);
            String[] failureText = new String[1];
            mainChecked(() -> {
                if (saved().containsKey(broken) || !"after-failure.apk".equals(saved().get(next)))
                    throw new AssertionError("Failure marked saved or next work lost");
                TextView error = activity.findViewById(activity.getResources().getIdentifier(
                        "errorField", "id", activity.getPackageName()));
                int hint = activity.getResources().getIdentifier(
                        "error_save_location", "string", activity.getPackageName());
                if (!error.getText().toString().equals(activity.getString(hint))
                        || error.getVisibility() != android.view.View.VISIBLE)
                    throw new AssertionError("Save failure missing from replacement UI");
                failureText[0] = error.getText().toString();
            });
            recreateActivity();
            mainChecked(() -> {
                TextView error = activity.findViewById(activity.getResources().getIdentifier(
                        "errorField", "id", activity.getPackageName()));
                if (!failureText[0].equals(error.getText().toString())
                        || error.getVisibility() != android.view.View.VISIBLE)
                    throw new AssertionError("Save failure not retained");
                if (operation() != null || !queue().isEmpty()) throw new AssertionError("Save still pending");
            });
            fileCount(directory, 4);
            report("PASS recreated save failure: error retained in new UI; next queued APK saved once");
        } finally { removeMonitor(picker); }
    }

    private File[] standalone(File archive) throws Exception {
        File[] files = {new File(output.getParentFile(), "base.apk"),
                new File(output.getParentFile(), "config.en.apk")};
        try (ZipFile zip = new ZipFile(archive)) {
            byte[] buffer = new byte[8192];
            for (File file : files) {
                ZipEntry entry = zip.getEntry(file.getName());
                if (entry == null) throw new AssertionError("Missing fixture " + file);
                try (InputStream in = zip.getInputStream(entry);
                     FileOutputStream out = new FileOutputStream(file)) {
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                }
            }
        }
        return files;
    }

    private List<Uri> providerUris(File[] files) throws Exception {
        ClassLoader loader = activity.getClassLoader();
        Class<?> provider = Class.forName("androidx.core.content.FileProvider", true, loader);
        Class<?> input = Class.forName("com.abdurazaaqmohammed.utils.ApkInput", true, loader);
        List<Uri> uris = new ArrayList<>();
        for (int i = 0; i < files.length; i++) {
            Uri uri = (Uri) provider.getMethod("getUriForFile", android.content.Context.class,
                    String.class, File.class).invoke(null, activity,
                    activity.getPackageName() + ".fileprovider", files[i]);
            // A file, not a directory: any cache copy would fail here.
            Object module = input.getMethod("open", android.content.Context.class, Uri.class,
                    File.class, String.class).invoke(null, activity, uri, files[i], "provider_" + i);
            ((java.io.Closeable) module).close();
            uris.add(uri);
        }
        return uris;
    }

    private File latestOutput() {
        File latest = null;
        for (File file : output.listFiles())
            if (latest == null || file.lastModified() > latest.lastModified()) latest = file;
        if (latest == null) throw new AssertionError("No output");
        return latest;
    }

    private void samePayloads(File expected, File actual) throws Exception {
        try (ZipFile before = new ZipFile(expected); ZipFile after = new ZipFile(actual)) {
            int count = 0;
            java.util.Enumeration<? extends ZipEntry> entries = before.entries();
            while (entries.hasMoreElements()) {
                ZipEntry a = entries.nextElement();
                if (a.getName().startsWith("META-INF/")) continue;
                ZipEntry b = after.getEntry(a.getName());
                if (b == null || a.getSize() != b.getSize() || a.getCrc() != b.getCrc())
                    throw new AssertionError("Changed output payload: " + a.getName());
                try (InputStream x = before.getInputStream(a); InputStream y = after.getInputStream(b)) {
                    sameBytes(x, y, a.getName());
                }
                count++;
            }
            entries = after.entries();
            while (entries.hasMoreElements())
                if (!entries.nextElement().getName().startsWith("META-INF/")) count--;
            if (count != 0) throw new AssertionError("Different payload entry count");
        }
    }

    private void versionValidation() throws Exception {
        File root = new File(activity.getCacheDir(), "version-validation-" + java.util.UUID.randomUUID());
        File destination = new File(root, "outputs");
        if (!destination.mkdirs()) throw new AssertionError("Cannot create version fixtures");
        File archive = VersionValidationTest.run(this, activity, root);
        String[] keys = {"saveMode", "outputFolder", "signApk", "force", "selectSplitsForDevice"};
        Object[] previous = new Object[keys.length];
        mainChecked(() -> {
            Object settings = field(activity, "settings");
            for (int i = 0; i < keys.length; i++) previous[i] = field(settings, keys[i]);
        });
        try {
            mainChecked(() -> {
                Object settings = field(activity, "settings");
                set(settings, "saveMode", 2);
                set(settings, "outputFolder", destination.getPath());
                set(settings, "signApk", false);
                set(settings, "force", false);
                set(settings, "selectSplitsForDevice", false);
                invoke(field(activity, "merger"), "mergeArchive", new Class<?>[]{Uri.class, List.class}, Uri.fromFile(archive), null);
            });
            awaitMerge();
            fileCount(destination, 0);
            checkStatus("merge_failed_title");
            mainChecked(() -> {
                if (!(Boolean) field(field(activity, "retained"), "mergeFailed"))
                    throw new AssertionError("Major mismatch did not retain merge failure");
                set(field(activity, "settings"), "force", true);
                invoke(field(activity, "merger"), "mergeArchive", new Class<?>[]{Uri.class, List.class}, Uri.fromFile(archive), null);
            });
            awaitMerge();
            fileCount(destination, 1);
            checkStatus("apk_saved");
            report("PASS Force off rejects version mismatch; Force on saves the same archive");
        } finally {
            mainChecked(() -> {
                Object settings = field(activity, "settings");
                for (int i = 0; i < keys.length; i++) set(settings, keys[i], previous[i]);
            });
        }
    }

    private void checkWriterLog(boolean enabled) throws Exception {
        String text = invoke(field(activity, "logger"), "getText", new Class<?>[0]).toString();
        if (enabled ? !text.contains("Writing files:") : !text.isEmpty())
            throw new AssertionError("Unexpected log with logging=" + enabled + ": " + text);
    }

    private void signingAndLogging(File signed) throws Exception {
        ClassLoader loader = activity.getClassLoader();
        Class<?> builder = Class.forName("com.android.apksig.ApkVerifier$Builder", true, loader);
        Object verifier = invoke(builder.getConstructor(File.class).newInstance(signed), "build", new Class<?>[0]);
        Object verification = invoke(verifier, "verify", new Class<?>[0]);
        if (!(Boolean) invoke(verification, "isVerified", new Class<?>[0]))
            throw new AssertionError("Invalid signature: " + invoke(verification, "getErrors", new Class<?>[0]));
        checkWriterLog(true);
        File directory = new File(output.getParentFile(), "unsigned");
        if (!directory.mkdir()) throw new AssertionError("Cannot create unsigned folder");
        Object settings = field(activity, "settings");
        try {
            mainChecked(() -> {
                set(settings, "outputFolder", directory.getPath());
                set(settings, "signApk", false);
                set(settings, "logEnabled", false);
                invoke(field(activity, "merger"), "mergeInstalledApp", new Class<?>[]{String.class},
                        "dev.antisplit.regression.sample");
            });
            awaitMerge();
            checkStatus("apk_saved");
            checkWriterLog(false);
            fileCount(directory, 1);
            File unsigned = directory.listFiles()[0];
            samePayloads(signed, unsigned);
            Class<?> archive = Class.forName("com.reandroid.archive.ArchiveFile", true, loader);
            try (java.io.Closeable apk = (java.io.Closeable) archive.getConstructor(File.class).newInstance(unsigned);
                 ZipFile zip = new ZipFile(unsigned)) {
                if (archive.getMethod("getApkSignatureBlock").invoke(apk) != null
                        || zip.getEntry("META-INF/MANIFEST.MF") != null)
                    throw new AssertionError("Unsigned APK retained an input signature");
            }
            mainChecked(() -> {
                Object current = invoke(field(activity, "results"), "current", new Class<?>[0]);
                if (field(current, "installUri") != null) throw new AssertionError("Install offered for unsigned APK");
            });
            report("PASS signing and logging on/off: verified signature, unsigned payload and empty log");
        } finally {
            set(settings, "outputFolder", output.getPath());
            set(settings, "signApk", true);
            set(settings, "logEnabled", true);
        }
    }

    private void manualSelection(File expected) throws Exception {
        File source = new File(android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS), "antisplit-manual-" + java.util.UUID.randomUUID());
        if (!source.mkdir()) throw new AssertionError("Cannot create manual selection fixture");
        File archive = new File(source, "Sample.apks");
        File selected = new File(source, "Sample_selected.apk");
        Object settings = field(activity, "settings");
        Object previous = field(settings, "showDialog");
        Object compression = field(settings, "compressionLevel");
        try {
            try (InputStream in = getContext().getAssets().open("Sample.apks");
                 FileOutputStream out = new FileOutputStream(archive)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            }
            set(settings, "showDialog", true);
            set(settings, "saveMode", 1);
            set(settings, "suffix", "_selected");
            for (int level : new int[]{-1, 0, 9}) {
                boolean include = level != -1;
                set(settings, "compressionLevel", level);
                UiFeedbackTest.selectSplits(activity, Uri.fromFile(archive), include);
                awaitMerge();
                checkStatus("apk_saved");
                try (ZipFile zip = new ZipFile(selected)) {
                    if (zip.getEntry("AndroidManifest.xml") == null
                            || (zip.getEntry("lib/x86_64/libregression.so") != null) != include)
                        throw new AssertionError("Manual split choice ignored");
                    if (include) {
                        ZipEntry asset = zip.getEntry("assets/compression.bin");
                        if (asset == null || asset.getMethod() != ZipEntry.DEFLATED
                                || asset.getSize() != 256 * 1024
                                || (level == 0 ? asset.getCompressedSize() < asset.getSize()
                                        : asset.getCompressedSize() >= asset.getSize() / 10))
                            throw new AssertionError("Unexpected compression at level " + level);
                        report("PASS signed merge compression level " + level + ": "
                                + asset.getSize() + " bytes to " + asset.getCompressedSize());
                    }
                }
                if (include) samePayloads(expected, selected);
                if (!selected.delete()) throw new AssertionError("Cannot remove manual selection output");
            }
            report("PASS manual split inclusion and exclusion, custom suffix and save next to source");
        } finally {
            set(settings, "showDialog", previous);
            set(settings, "compressionLevel", compression);
            set(settings, "saveMode", 2);
            set(settings, "suffix", "_antisplit");
            selected.delete();
            archive.delete();
            if (!source.delete()) throw new AssertionError("Cannot remove fixture: " + source);
        }
    }

    private void coreMergeSmoke(File first, File bad, File last) throws Exception {
        merge(first);
        checkOutputs(1);
        checkStatus("apk_saved");
        File expected = latestOutput();
        report("PASS smoke archive: signed output, resources and native payload verified");
        TextView status = activity.findViewById(activity.getResources().getIdentifier(
                "mergeStatus", "id", activity.getPackageName()));
        List<String> updates = new ArrayList<>();
        android.text.TextWatcher watcher = new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void afterTextChanged(android.text.Editable s) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updates.add(s.toString());
            }
        };
        mainChecked(() -> status.addTextChangedListener(watcher));
        try { merge(bad, last); }
        finally { mainChecked(() -> status.removeTextChangedListener(watcher)); }
        int format = activity.getResources().getIdentifier("merge_batch_progress", "string", activity.getPackageName());
        String working = activity.getString(activity.getResources().getIdentifier(
                "expressive_working", "string", activity.getPackageName()));
        int start = updates.indexOf(activity.getString(format, working, 1, 2));
        int end = updates.indexOf(activity.getString(format, working, 2, 2));
        if (start < 0 || end <= start) throw new AssertionError("Missing batch progress: " + updates);
        report("PASS batch progress: both archives counted in order across a failure");
        checkOutputs(2);
        checkStatus("expressive_finished_errors");
        samePayloads(expected, latestOutput());
        report("PASS smoke broken-valid: valid archive saved after failure");
        File[] apks = standalone(first);
        merge(apks);
        checkOutputs(3);
        checkStatus("apk_saved");
        samePayloads(expected, latestOutput());
        String stem = "dev.antisplit.regression.sample_antisplit";
        if (!new File(output, stem + ".apk").isFile()) throw new AssertionError("Missing package-based name");
        report("PASS smoke selected file APKs: signed output and package name verified");
        List<Uri> selected = providerUris(apks);
        java.util.Collections.reverse(selected);
        mergeUris(selected);
        checkOutputs(4);
        checkStatus("apk_saved");
        samePayloads(expected, latestOutput());
        if (!new File(output, stem + "_1.apk").isFile()) throw new AssertionError("Missing provider package name");
        report("PASS smoke selected content APKs: split first, signed output and package name verified");
        manualSelection(expected);
        // Simulate an out-of-date system theme without changing emulator-wide settings.
        CountDownLatch release = blockWorker();
        try {
            mainChecked(() -> {
                Object settings = field(activity, "settings");
                set(settings, "systemTheme", true);
                set(settings, "checkForUpdates", false);
                invoke(field(activity, "merger"), "mergeArchive", new Class<?>[]{Uri.class, List.class},
                        Uri.fromFile(last), null);
                set(settings, "theme", 0);
                invoke(activity, "applySystemThemeIfIdle", new Class<?>[0]);
                if ((Integer) field(settings, "theme") != 0) throw new AssertionError("Recreated during merge");
            });
            recreateActivity(release::countDown);
        } finally { release.countDown(); }
        awaitSaves();
        checkOutputs(5);
        checkStatus("apk_saved");
        report("PASS system theme recreation deferred until merge completion; saved output retained");
        report("OUTPUT_DIRECTORY=" + output.getPath());
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        Object settings = null;
        Object[] previous = null;
        String[] keys = {"saveMode", "outputFolder", "signApk", "suffix", "selectSplitsForDevice", "logEnabled"};
        int code = Activity.RESULT_CANCELED;
        try {
            if (!"All".equals(testMode) && !"ErrorPresentation".equals(testMode) && !"UriSave".equals(testMode)
                    && !"DensitySelection".equals(testMode) && !"MergeSmoke".equals(testMode) && !"VersionValidation".equals(testMode)
                    && !"DocumentPath".equals(testMode) && !"ArchivePicker".equals(testMode) && !"UiFeedback".equals(testMode)
                    && !"PickerAccessibility".equals(testMode) && !"StorageDenied".equals(testMode))
                throw new IllegalArgumentException("Unknown testMode: " + testMode);
            Intent launch = new Intent().setClassName(getTargetContext().getPackageName(),
                    "com.abdurazaaqmohammed.AntiSplit.main.MainActivity").addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            activity = startActivitySync(launch);
            waitForIdleSync();
            if ("StorageDenied".equals(testMode)) {
                UiFeedbackTest.storageDenied(this, activity);
                result.putString("stream", "PASS denied storage access preserves save selection\n");
                code = Activity.RESULT_OK;
                return;
            }
            if ("PickerAccessibility".equals(testMode)) {
                PickerAccessibilityTest.run(this, activity);
                SplitPickerSelectionTest.run(this, activity);
                result.putString("stream", "PASS picker accessibility and base selection checks\n");
                code = Activity.RESULT_OK;
                return;
            }
            if ("UiFeedback".equals(testMode)) {
                UiFeedbackTest.run(this, activity);
                report("PASS About: all seven library dialogs display bundled license text");
                report("PASS six switches, split mode exclusion, manual update visibility, suffix, all compression levels and save modes");
                appearanceSettings();
                result.putString("stream", "PASS UiFeedback checks\n");
                code = Activity.RESULT_OK;
                return;
            }
            if ("ArchivePicker".equals(testMode)) {
                ArchivePickerTest.run(this, activity);
                result.putString("stream", "PASS archive picker launch checks\n");
                code = Activity.RESULT_OK;
                return;
            }
            if ("DocumentPath".equals(testMode)) {
                DocumentPathTest.run(this, activity);
                result.putString("stream", "PASS document path checks\n");
                code = Activity.RESULT_OK;
                return;
            }
            if ("VersionValidation".equals(testMode)) {
                versionValidation();
                result.putString("stream", "PASS version validation checks\n");
                code = Activity.RESULT_OK;
                return;
            }
            if ("DensitySelection".equals(testMode)) {
                densitySelection();
                result.putString("stream", "PASS density selection checks\n");
                code = Activity.RESULT_OK;
                return;
            }
            if ("UriSave".equals(testMode)) {
                UriSaveTest.run(this, activity);
                result.putString("stream", "PASS uri save checks\n");
                code = Activity.RESULT_OK;
                return;
            }
            if ("ErrorPresentation".equals(testMode)) {
                ErrorPresentationTest.run(this, activity);
                result.putString("stream", "PASS error presentation checks\n");
                code = Activity.RESULT_OK;
                return;
            }
            settings = field(activity, "settings");
            previous = new Object[keys.length];
            for (int i = 0; i < keys.length; i++) previous[i] = field(settings, keys[i]);
            File root = new File(activity.getFilesDir(), "batch-regression-" + System.currentTimeMillis());
            output = new File(root, "outputs");
            if (!output.mkdirs()) throw new AssertionError("Cannot create test folder");
            set(settings, "saveMode", 2);
            set(settings, "outputFolder", output.getPath());
            set(settings, "signApk", true);
            set(settings, "logEnabled", true);
            set(settings, "selectSplitsForDevice", false);
            set(settings, "suffix", "_antisplit");
            File first = fixture("First.apks", true);
            File bad = fixture("Broken.apks", false);
            File last = fixture("Last.apks", true);
            if ("MergeSmoke".equals(testMode)) {
                coreMergeSmoke(first, bad, last);
                result.putString("stream", "PASS core merge smoke checks\n");
                code = Activity.RESULT_OK;
                return;
            }
            merge(first, bad, last);
            checkOutputs(2);
            checkWriterLog(true);
            checkStatus("expressive_finished_errors");
            report("PASS valid-broken-valid: both valid APKs saved; error status retained");
            merge(bad, first);
            checkOutputs(3);
            checkStatus("expressive_finished_errors");
            report("PASS broken-valid: later APK saved with a collision-safe name");
            StringBuilder suffix = new StringBuilder();
            for (int i = 0; i < 100; i++) suffix.append("\u754c\ud83d\ude00");
            set(settings, "suffix", suffix.toString());
            merge(first, first);
            checkOutputs(5);
            checkStatus("apk_saved");
            report("PASS long multibyte suffix: both APKs saved with distinct bounded names");
            File archiveOutput = latestOutput();
            set(settings, "suffix", "_antisplit");
            File[] apks = standalone(first);
            merge(apks);
            checkOutputs(6);
            checkWriterLog(true);
            checkStatus("apk_saved");
            samePayloads(archiveOutput, latestOutput());
            report("PASS selected file APKs: signed merge saved");
            List<Uri> content = providerUris(apks);
            mergeUris(content);
            checkOutputs(7);
            checkStatus("apk_saved");
            samePayloads(archiveOutput, latestOutput());
            report("PASS selected content APKs: direct provider open without cache; signed merge saved");
            report("PASS Android resource resolution: shared strings and default/en/fr locale markers");
            localeAcquisition();
            incomingSelections(apks, archiveOutput);
            List<String> beforeMetadata = Arrays.asList(output.list());
            mergeUris(Arrays.asList(Uri.parse("content://dev.antisplit.regression.metadata/opaque"),
                    Uri.fromFile(first)));
            checkOutputs(10);
            checkStatus("expressive_finished_errors");
            File metadataOutput = null;
            for (File file : output.listFiles()) {
                if (!beforeMetadata.contains(file.getName())) {
                    if (metadataOutput != null) throw new AssertionError("Metadata batch saved twice");
                    metadataOutput = file;
                }
            }
            if (metadataOutput == null) throw new AssertionError("Metadata batch lost valid input");
            samePayloads(archiveOutput, metadataOutput);
            report("PASS inaccessible metadata: unreadable first archive failed; later archive saved once");
            List<String> beforeInstalled = Arrays.asList(output.list());
            mainChecked(() -> invoke(field(activity, "merger"), "mergeInstalledApp",
                    new Class<?>[]{String.class}, "dev.antisplit.regression.sample"));
            awaitMerge();
            checkOutputs(11);
            checkStatus("apk_saved");
            File installedOutput = null;
            for (File file : output.listFiles()) {
                if (!beforeInstalled.contains(file.getName())) {
                    if (installedOutput != null) throw new AssertionError("Installed merge saved twice");
                    installedOutput = file;
                }
            }
            if (installedOutput == null) throw new AssertionError("Installed merge produced no output");
            samePayloads(archiveOutput, installedOutput);
            mainChecked(() -> {
                Object current = invoke(field(activity, "results"), "current", new Class<?>[0]);
                if (!((List<?>) field(current, "sourceUris")).isEmpty())
                    throw new AssertionError("Installed merge exposed source URIs");
            });
            report("PASS installed split app: one valid output; resources/native marker retained; source URIs empty");
            signingAndLogging(installedOutput);
            automaticFeatureSelection();
            lifecycleSaves(archiveOutput);
            retainedCleanup(archiveOutput);
            warningInterruption();
            cancellationStatus(archiveOutput);
            perOutputRetries(archiveOutput);
            InstallLaunchTest.run(this, activity);
            report("PASS installer launch error handling");
            queuedWorkerCancellation(first, archiveOutput);
            StorageSettingsTest.run(this, activity);
            report("PASS storage permission launch fallback and isolated output-folder settings");
            completedWorkerCancellation(first, archiveOutput);
            ExternalActionsTest.run(this, activity);
            report("PASS external link and update enqueue error handling without external actions");
            UpdateLifecycleTest.run(this, new UpdateLifecycleTest.Activities() {
                @Override public Activity current() { return activity; }
                @Override public void recreate() throws Exception { recreateActivity(); }
            });
            report("PASS retained update permission request and deterministic completion lifecycle");
            ErrorPresentationTest.run(this, activity);
            UriSaveTest.run(this, activity);
            report("PASS uri save checks");
            report("PASS cleared queued error presentations suppressed; issue launch fallback handled once");
            report("OUTPUT_DIRECTORY=" + output.getPath());
            densitySelection();
            report("PASS density selection checks");
            ArchivePickerTest.run(this, activity);
            report("PASS archive picker launch checks");
            result.putString("stream", "PASS all merge/save integration checks\n");
            code = Activity.RESULT_OK;
        } catch (Throwable error) {
            result.putString("stream", android.util.Log.getStackTraceString(error));
        } finally {
            try {
                Object[] original = previous;
                if (activity != null) mainChecked(() -> {
                    Object latestSettings = field(activity, "settings");
                    try {
                        if (original != null)
                            for (int i = 0; i < keys.length; i++)
                                set(latestSettings, keys[i], original[i]);
                    } finally { activity.finish(); }
                });
            } catch (Throwable error) { result.putString("cleanup", error.toString()); }
            finish(code, result);
        }
    }
}
