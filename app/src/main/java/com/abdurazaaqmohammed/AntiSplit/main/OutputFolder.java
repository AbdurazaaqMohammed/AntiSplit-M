package com.abdurazaaqmohammed.AntiSplit.main;

import java.io.File;

/** Validates a folder before the caller commits its output settings. */
final class OutputFolder {
    private OutputFolder() {
    }

    /** Checks path syntax without accessing storage or creating a folder. */
    static String parseAbsolutePath(String input) {
        if (input == null) return null;
        String path = input.trim();
        if (path.isEmpty()) return null;
        return new File(path).isAbsolute() ? path : null;
    }

    /** Returns the trimmed path, or null if the folder cannot be used. */
    static String validateAndCreate(String input) {
        String path = parseAbsolutePath(input);
        if (path == null) return null;
        try {
            File folder = new File(path);
            if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) return null;
            return folder.isDirectory() && folder.canWrite() ? path : null;
        } catch (SecurityException e) {
            return null;
        }
    }
}
