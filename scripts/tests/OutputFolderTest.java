package com.abdurazaaqmohammed.AntiSplit.main;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/** Host regression. Compile with OutputFolder.java, then run this class with java. */
public final class OutputFolderTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("output-folder-test-");
        try {
            check(OutputFolder.parseAbsolutePath(null) == null, "parsed null");
            check(OutputFolder.parseAbsolutePath("") == null, "parsed empty path");
            check(OutputFolder.parseAbsolutePath(" \t\r\n ") == null, "parsed whitespace");
            check(OutputFolder.parseAbsolutePath("relative-output-folder") == null,
                    "parsed relative path");
            Path uncreated = root.resolve("not-created-by-parser");
            check(uncreated.toString().equals(OutputFolder.parseAbsolutePath(
                    " \t" + uncreated + " \t")), "absolute parsing failed");
            check(!Files.exists(uncreated), "parser created a directory before permission");
            System.out.println("PASS absolute-path parsing without storage changes");

            check(OutputFolder.validateAndCreate(null) == null, "accepted null");
            check(OutputFolder.validateAndCreate("") == null, "accepted empty path");
            check(OutputFolder.validateAndCreate(" \t\r\n ") == null, "accepted whitespace");
            System.out.println("PASS null, empty and whitespace paths");

            check(OutputFolder.validateAndCreate("relative-output-folder") == null,
                    "accepted relative path");
            System.out.println("PASS relative path");

            Path file = Files.createFile(root.resolve("file"));
            check(OutputFolder.validateAndCreate(file.toString()) == null, "accepted file");
            System.out.println("PASS existing file");

            String existing = root.toString();
            check(existing.equals(OutputFolder.validateAndCreate(" \t" + existing + " \t")),
                    "rejected writable directory or failed to trim path");
            System.out.println("PASS existing directory and trimmed path");

            Path created = root.resolve("new").resolve("nested");
            check(created.toString().equals(OutputFolder.validateAndCreate(created.toString())),
                    "rejected new directory");
            check(Files.isDirectory(created) && Files.isWritable(created), "directory not created");
            System.out.println("PASS created directory");

            check(OutputFolder.validateAndCreate(file.resolve("child").toString()) == null,
                    "accepted blocked parent");
            System.out.println("PASS blocked parent");
        } finally {
            // Delete only this test's unique temporary directory and its children.
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) {
                    Files.delete(path);
                }
            }
        }
    }
}
