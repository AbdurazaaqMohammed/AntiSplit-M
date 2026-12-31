package com.abdurazaaqmohammed.utils;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Build;
import android.util.DisplayMetrics;

import com.reandroid.apk.APKLogger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DeviceSpecsUtil {

    private static final String[] DENSITIES = {
            "ldpi", "mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi", "tvdpi", "nodpi", "anydpi"
    };

    /**
     * Canonical ABIs, longest / most specific first. Order matters: "x86" is a
     * substring of "x86_64" and "armeabi" is a substring of "armeabi-v7a", so
     * the more specific names must be tested first.
     */
    private static final String[] KNOWN_ABIS = {
            "arm64-v8a", "armeabi-v7a", "x86_64", "riscv64", "mips64",
            "armeabi", "x86", "mips"
    };
    private static final String[] COMPACT_ABIS = new String[KNOWN_ABIS.length];
    private static final Pattern[] ABI_TOKENS = new Pattern[KNOWN_ABIS.length];
    static {
        for (int i = 0; i < KNOWN_ABIS.length; i++) {
            COMPACT_ABIS[i] = compactAbi(KNOWN_ABIS[i]);
            String alias = KNOWN_ABIS[i].replaceAll("[-_]", "[^a-z0-9]*");
            ABI_TOKENS[i] = Pattern.compile("(?:^|[^a-z0-9])" + alias + "(?:$|[^a-z0-9])");
        }
    }
    private static final Set<String> ISO_LANGUAGES =
            new HashSet<>(Arrays.asList(Locale.getISOLanguages()));
    static {
        // Some Android versions list only the legacy spellings.
        Collections.addAll(ISO_LANGUAGES, "id", "he", "yi");
    }
    private static final Pattern CONFIG_PREFIX = Pattern.compile(
            "^(?:base[._-](?:config[._-])?|config[._-]|split[._-](?:config[._-])?)");
    private static final Pattern BCP47_LANGUAGE = Pattern.compile(
            "b\\+([a-z]{2,3})(?:\\+[a-z]{4})?(?:\\+(?:[a-z]{2}|[0-9]{3}))?");
    private static final Pattern LEGACY_LANGUAGE = Pattern.compile(
            "([a-z]{2,3})(?:[-_]r(?:[a-z]{2}|[0-9]{3}))?");
    private static final Pattern BASE_LANGUAGE = Pattern.compile(
            "[a-z]{2,3}(?:[_-][a-z]{2,4}|[_-]\\d{3})?");

    private SplitArchive cachedArchive;
    private Uri cachedArchiveUri;

    private final Context context;
    private final APKLogger logger;
    private final String language;
    private final String density;

    public DeviceSpecsUtil(Context context, APKLogger logger) {
        this.context = context;
        this.logger = logger;
        Configuration system = Resources.getSystem().getConfiguration();
        Locale locale = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                ? system.getLocales().get(0) : system.locale;
        this.language = locale.getLanguage().toLowerCase(Locale.ROOT);
        this.density = deviceDensity(context);
    }

    public List<String> getSplitsForDevice(Uri archiveUri) throws IOException {
        List<String> splits = getListOfSplits(archiveUri);
        Selection selection = selectionFor(splits);
        if (selection.abiFallback && logger != null)
            logger.logMessage("No matching device architecture. Keeping all architectures.");
        List<String> excluded = new ArrayList<>();
        for (String split : splits)
            if (!selection.includes(split)) excluded.add(split);
        return excluded;
    }

    public Selection selectionFor(List<String> splits) {
        return new Selection(splits, primaryAbi(), density, language);
    }

    /** Compute once on the worker. Both the picker and automatic merge use these matches. */
    public static final class Selection {
        private final Set<String> bases = new HashSet<>();
        private final Set<String> required = new HashSet<>();
        private final Set<String> architectures = new HashSet<>();
        private final Set<String> densities = new HashSet<>();
        private final Set<String> languages = new HashSet<>();
        private final boolean abiFallback;

        Selection(List<String> splits, String abi, String density, String language) {
            language = canonicalLanguage(language);
            String deviceAbi = compactAbi(abi);
            List<String> allAbis = new ArrayList<>();
            Map<String, DensityGroup> densityGroups = new HashMap<>();
            for (String split : splits) {
                if (isBaseApk(split)) bases.add(split);
                String qualifier = configurationQualifier(split);
                String compact = compactAbi(qualifier);
                if (!compact.isEmpty() && isKnownCompactAbi(compact)) {
                    allAbis.add(split);
                    if (compact.equals(deviceAbi)) architectures.add(split);
                    continue;
                }
                int rank = qualifier == null ? -1 : densityRank(qualifier);
                String splitLanguage = configurationLanguage(qualifier);
                if (rank < 0 && splitLanguage == null) required.add(split);
                if ("nodpi".equals(qualifier) || "anydpi".equals(qualifier)) {
                    densities.add(split);
                    continue;
                }
                if (rank >= 0) {
                    int separator = Math.max(split.lastIndexOf('/'), split.lastIndexOf('\\'));
                    String directory = separator < 0 ? "" : split.substring(0, separator).replace('\\', '/');
                    DensityGroup group = densityGroups.get(directory);
                    if (group == null) {
                        group = new DensityGroup();
                        densityGroups.put(directory, group);
                    }
                    if (qualifier.equals(density)) {
                        densities.add(split);
                        group.numericExact = true;
                    }
                    if (rank >= group.bestRank) {
                        // Keep all tied aliases in this directory, regardless of ZIP order.
                        if (rank > group.bestRank) group.fallbacks.clear();
                        group.bestRank = rank;
                        group.fallbacks.add(split);
                    }
                }
                if (rank < 0 && language.equals(splitLanguage)) languages.add(split);
            }
            // Never drop every native library or every density when no exact match exists.
            abiFallback = architectures.isEmpty() && !allAbis.isEmpty();
            if (abiFallback) architectures.addAll(allAbis);
            for (DensityGroup group : densityGroups.values())
                if (!group.numericExact) densities.addAll(group.fallbacks);
        }

        private static final class DensityGroup {
            int bestRank = -1;
            boolean numericExact;
            final List<String> fallbacks = new ArrayList<>();
        }

        public boolean includes(String split) {
            return bases.contains(split) || required.contains(split)
                    || architecture(split) || density(split) || language(split);
        }

        public boolean architecture(String split) { return architectures.contains(split); }
        public boolean density(String split) { return densities.contains(split); }
        public boolean language(String split) { return languages.contains(split); }
    }

    private static String configurationQualifier(String split) {
        String name = leaf(split).toLowerCase(Locale.ROOT);
        if (name.endsWith(".apk")) name = name.substring(0, name.length() - 4);
        Matcher prefix = CONFIG_PREFIX.matcher(name);
        return prefix.find() ? name.substring(prefix.end()) : null;
    }

    private static String configurationLanguage(String qualifier) {
        if (qualifier == null) return null;
        Pattern pattern = qualifier.startsWith("b+") ? BCP47_LANGUAGE : LEGACY_LANGUAGE;
        Matcher match = pattern.matcher(qualifier);
        if (!match.matches()) return null;
        String language = canonicalLanguage(match.group(1));
        return ISO_LANGUAGES.contains(language) ? language : null;
    }

    private static String canonicalLanguage(String language) {
        switch (language) {
            case "in": return "id";
            case "iw": return "he";
            case "ji": return "yi";
            default: return language;
        }
    }

    /** Returns the best architecture split to keep when all were deselected. */
    public static String bestArchitectureSplit(List<String> splits) {
        String deviceAbi = compactAbi(primaryAbi());
        String fallback = null;
        for (String split : splits) {
            String abi = extractAbi(split);
            if (abi == null)
                continue;
            if (fallback == null)
                fallback = split;
            if (deviceAbi.length() != 0 && compactAbi(abi).equals(deviceAbi))
                return split;
        }
        return fallback;
    }

    public List<String> getListOfSplits(Uri archiveUri) throws IOException {
        release();
        cachedArchive = ArchiveInput.open(context, archiveUri);
        cachedArchiveUri = archiveUri;
        return cachedArchive.names();
    }

    // Transfer the exact ZIP inspected by the picker. The merger closes it.
    public SplitArchive takeArchive(Uri uri) throws IOException {
        if (uri.equals(cachedArchiveUri) && cachedArchive != null) {
            SplitArchive archive = cachedArchive;
            cachedArchive = null;
            cachedArchiveUri = null;
            return archive;
        }
        release();
        return ArchiveInput.open(context, uri);
    }

    public void release() {
        SplitArchive archive = cachedArchive;
        cachedArchive = null;
        cachedArchiveUri = null;
        if (archive != null) {
            try {
                archive.close();
            } catch (IOException ignored) {
                // No output to recover when discarding a selection.
            }
        }
    }

    public static String leaf(String name) {
        return name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
    }

    public static boolean isArchitecture(String splitName) {
        return extractAbi(splitName) != null;
    }

    /** A whole configuration qualifier is stronger evidence than a token in a feature name. */
    public static boolean isArchitectureConfig(String splitName) {
        return isKnownCompactAbi(compactAbi(configurationQualifier(splitName)));
    }

    /**
     * Match whole ABI tokens, including feature aliases such as camera-arm64_v8a.
     */
    public static String extractAbi(String splitName) {
        if (splitName == null)
            return null;
        String name = leaf(splitName).toLowerCase(Locale.ROOT);
        for (int i = 0; i < ABI_TOKENS.length; i++) {
            if (ABI_TOKENS[i].matcher(name).find())
                return KNOWN_ABIS[i];
        }
        return null;
    }

    private static boolean isKnownCompactAbi(String compact) {
        for (String knownAbi : COMPACT_ABIS)
            if (compact.equals(knownAbi)) return true;
        return false;
    }

    private static String compactAbi(String value) {
        if (value == null)
            return "";
        StringBuilder builder = new StringBuilder(value.length());
        String lower = value.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))
                builder.append(c);
        }
        return builder.toString();
    }

    public static boolean isBaseApk(String splitName) {
        String name = leaf(splitName).toLowerCase(Locale.ROOT);
        String stem = name.endsWith(".apk") ? name.substring(0, name.length() - 4) : name;

        if (!stem.startsWith("base"))
            return !stem.startsWith("config") && !stem.startsWith("split");

        String qualifier = stem.substring("base".length());
        if (qualifier.startsWith("-") || qualifier.startsWith(".") || qualifier.startsWith("_"))
            qualifier = qualifier.substring(1);
        if (qualifier.startsWith("config")) {
            String rest = qualifier.substring("config".length());
            if (rest.startsWith("-") || rest.startsWith(".") || rest.startsWith("_"))
                rest = rest.substring(1);
            if (!rest.isEmpty())
                qualifier = rest;
        }
        if (qualifier.isEmpty())
            return true;
        return !isArchitecture(qualifier) && densityRank(qualifier) < 0
                && !isLanguageQualifier(qualifier);
    }

    private static int densityRank(String value) {
        for (int i = 0; i < DENSITIES.length; i++) {
            if (DENSITIES[i].equals(value)) return i;
        }
        return -1;
    }

    private static boolean isLanguageQualifier(String value) {
        return BASE_LANGUAGE.matcher(value).matches() || configurationLanguage(value) != null;
    }

    private static String primaryAbi() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            String[] abis = Build.SUPPORTED_ABIS;
            return abis.length == 0 ? "" : abis[0];
        }
        return Build.CPU_ABI;
    }

    private static String deviceDensity(Context context) {
        switch (context.getResources().getDisplayMetrics().densityDpi) {
            case DisplayMetrics.DENSITY_LOW:
                return "ldpi";
            case DisplayMetrics.DENSITY_MEDIUM:
            case DisplayMetrics.DENSITY_140:
                return "mdpi";
            case DisplayMetrics.DENSITY_XHIGH:
            case DisplayMetrics.DENSITY_280:
            case DisplayMetrics.DENSITY_260:
            case DisplayMetrics.DENSITY_300:
                return "xhdpi";
            case DisplayMetrics.DENSITY_340:
            case DisplayMetrics.DENSITY_360:
            case DisplayMetrics.DENSITY_390:
            case DisplayMetrics.DENSITY_400:
            case DisplayMetrics.DENSITY_420:
            case DisplayMetrics.DENSITY_440:
            case DisplayMetrics.DENSITY_450:
            case DisplayMetrics.DENSITY_XXHIGH:
                return "xxhdpi";
            case DisplayMetrics.DENSITY_520:
            case DisplayMetrics.DENSITY_560:
            case DisplayMetrics.DENSITY_600:
            case DisplayMetrics.DENSITY_XXXHIGH:
                return "xxxhdpi";
            case DisplayMetrics.DENSITY_TV:
                return "tvdpi";
            default:
                return "hdpi";
        }
    }
}
