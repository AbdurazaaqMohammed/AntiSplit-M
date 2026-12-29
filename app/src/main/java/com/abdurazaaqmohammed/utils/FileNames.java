package com.abdurazaaqmohammed.utils;

import java.io.File;

/** Filename handling that can also run without Android. */
public final class FileNames {
    public static final int MAX_UTF8_BYTES = 240;
    // Keep ordinary extensions, but do not let an arbitrary extension use the whole budget.
    private static final int MAX_EXTENSION_BYTES = 16;

    private FileNames() {
    }

    public static String sanitizeFileName(String name) {
        if (name == null)
            return "merged.apk";
        String sanitized = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_")
                .replaceAll("^\\.+", "_")
                .trim();
        return boundedName(sanitized.isEmpty() ? "merged.apk" : sanitized, "");
    }

    /** Returns an unused path; callers must still create it atomically if used concurrently. */
    public static File getUnusedFile(File file) {
        String fullName = file.getName();
        File parent = file.getParentFile();
        String bounded = boundedName(fullName, "");
        File candidate = new File(parent, bounded);
        if (!candidate.exists())
            return candidate;

        int dot = extensionStart(fullName);
        String stem = dot > 0 ? fullName.substring(0, dot) : fullName;
        String extension = dot > 0 ? fullName.substring(dot) : "";
        stem = stem.replaceFirst("_\\d+$", "");
        for (long index = 1; ; index++) {
            String newName = boundedParts(stem, extension, "_" + index);
            candidate = new File(parent, newName);
            if (!candidate.exists())
                return candidate;
        }
    }

    private static String boundedName(String name, String suffix) {
        int dot = extensionStart(name);
        String extension = dot > 0 ? name.substring(dot) : "";
        String stem = dot > 0 ? name.substring(0, dot) : name;
        return boundedParts(stem, extension, suffix);
    }

    private static String boundedParts(String stem, String extension, String suffix) {
        int budget = MAX_UTF8_BYTES - utf8Length(extension) - utf8Length(suffix);
        return prefix(stem, budget) + suffix + extension;
    }

    private static int extensionStart(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 && utf8Length(name.substring(dot)) <= MAX_EXTENSION_BYTES ? dot : -1;
    }

    private static int utf8Length(String value) {
        int bytes = 0;
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            bytes += utf8Width(codePoint);
            i += Character.charCount(codePoint);
        }
        return bytes;
    }

    private static String prefix(String value, int budget) {
        int end = 0;
        while (end < value.length()) {
            int codePoint = value.codePointAt(end);
            int width = utf8Width(codePoint);
            if (width > budget)
                break;
            budget -= width;
            end += Character.charCount(codePoint);
        }
        return value.substring(0, end);
    }

    private static int utf8Width(int codePoint) {
        if (codePoint <= 0x7f || (codePoint >= 0xd800 && codePoint <= 0xdfff))
            return 1;
        if (codePoint <= 0x7ff)
            return 2;
        return codePoint <= 0xffff ? 3 : 4;
    }
}
