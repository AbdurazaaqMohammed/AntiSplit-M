package dev.antisplit.regression;

import com.abdurazaaqmohammed.AntiSplit.main.MyAPKLogger;
import com.abdurazaaqmohammed.utils.DeviceSpecsUtil;
import com.reandroid.Merger;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Run with app_process and the debug APK on CLASSPATH. No Activity or files needed. */
public final class ArchitectureFallbackTest {
    private static int checks;

    private static final class QuietLogger extends MyAPKLogger {
        QuietLogger() { super(null, null, null, null); }
        @Override public void logMessage(String message) { }
    }

    private static final Merger MERGER = new Merger(null, null, null, null, new QuietLogger(), 0);
    private static Method fallback;

    public static void main(String[] args) throws Exception {
        fallback = Merger.class.getDeclaredMethod("keepArchitectureSplit", List.class, List.class);
        fallback.setAccessible(true);
        List<String> entries = list("base.apk", "nested/base/config.arm64_v8a.apk",
                "nested/feature/config.ARM64-V8A.apk", "feature\\split_config.arm64.v8a.apk",
                "nested/base/config.x86_64.apk", "nested/feature/config.x86-64.apk", "config.en.apk");
        List<String> excluded = new ArrayList<>(entries.subList(1, entries.size()));
        String preferred = DeviceSpecsUtil.extractAbi(DeviceSpecsUtil.bestArchitectureSplit(entries));
        if (!"arm64-v8a".equals(preferred) && !"x86_64".equals(preferred))
            throw new AssertionError("Unexpected preferred ABI: " + preferred);
        List<String> expected = new ArrayList<>();
        for (String name : excluded) {
            if (!preferred.equals(DeviceSpecsUtil.extractAbi(name))) expected.add(name);
        }
        check("base and feature ABI restored; other ABI and language excluded", entries, excluded, expected);
        // Exercise every separator alias even when this device prefers x86_64.
        List<String> aliases = list("base.apk", "a/config.arm64_v8a.apk",
                "b/config.ARM64-V8A.apk", "c\\config.arm64.v8a.apk", "config.en.apk");
        check("nested paths and ABI aliases", aliases, aliases.subList(1, aliases.size()), list("config.en.apk"));
        check("incidental ABI substrings do not suppress fallback",
                list("base.apk", "feature.foox86.apk", "config.mipsum.apk", "config.arm64_v8a.apk",
                        "camera-arm64.v8a.apk", "config.en.apk"),
                list("config.arm64_v8a.apk", "camera-arm64.v8a.apk", "config.en.apk"), list("config.en.apk"));
        check("feature name with ABI token does not replace a configuration split",
                list("base.apk", "split_feature_x86.apk", "config.arm64_v8a.apk", "config.en.apk"),
                list("config.arm64_v8a.apk", "config.en.apk"), list("config.en.apk"));
        check("feature-only aliases still support native fallback",
                list("base.apk", "camera-arm64.v8a.apk", "config.en.apk"),
                list("camera-arm64.v8a.apk", "config.en.apk"), list("config.en.apk"));
        List<String> duplicates = list("a/config.arm64_v8a.apk", "a/config.arm64_v8a.apk",
                "b/config.ARM64-V8A.apk", "c\\config.arm64.v8a.apk", "config.en.apk");
        check("all matching exclusions including duplicates", aliases, duplicates, list("config.en.apk"));
        List<String> selected = new ArrayList<>(excluded);
        selected.remove("nested/feature/config.ARM64-V8A.apk");
        check("existing selected ABI leaves exclusions unchanged", entries, selected, selected);
        check("no architecture splits", list("base.apk", "config.en.apk"), list("config.en.apk"), list("config.en.apk"));
        check("no entries", Collections.<String>emptyList(), list("config.en.apk"), list("config.en.apk"));
        check("empty exclusions", entries, Collections.<String>emptyList(), Collections.<String>emptyList());
        check("null exclusions", entries, null, null);
        System.out.println("PASS ArchitectureFallbackTest checks=" + checks + " preferredAbi=" + preferred);
    }

    private static List<String> list(String... values) { return Arrays.asList(values); }

    @SuppressWarnings("unchecked")
    private static void check(String label, List<String> entries, List<String> excluded,
            List<String> expected) throws Exception {
        List<String> entrySnapshot = new ArrayList<>(entries);
        List<String> exclusionSnapshot = excluded == null ? null : new ArrayList<>(excluded);
        List<String> immutableEntries = Collections.unmodifiableList(entries);
        List<String> immutableExcluded = excluded == null ? null : Collections.unmodifiableList(excluded);
        List<String> actual = (List<String>) fallback.invoke(MERGER, immutableEntries, immutableExcluded);
        if (expected == null ? actual != null : !expected.equals(actual))
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        if (!entries.equals(entrySnapshot) || (excluded != null && !excluded.equals(exclusionSnapshot)))
            throw new AssertionError(label + ": caller lists changed");
        checks++;
        System.out.println("OK " + label);
    }
}
