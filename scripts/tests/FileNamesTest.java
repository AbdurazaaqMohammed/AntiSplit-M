import com.abdurazaaqmohammed.utils.FileNames;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class FileNamesTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        equal("merged.apk", FileNames.sanitizeFileName(null));
        equal("merged.apk", FileNames.sanitizeFileName("  "));
        equal("_hidden.apk", FileNames.sanitizeFileName("...hidden.apk"));
        equal("app.apk", FileNames.sanitizeFileName("  app.apk  "));
        equal("a__________b.apk", FileNames.sanitizeFileName("a\\/:*?\"<>|\nb.apk"));
        equal("My app-1.2.apk", FileNames.sanitizeFileName("My app-1.2.apk"));
        equal("notes.txt", FileNames.sanitizeFileName("notes.txt"));
        equal("README", FileNames.sanitizeFileName("README"));

        String ascii = FileNames.sanitizeFileName(repeat("a", 400) + ".apk");
        equal(repeat("a", 236) + ".apk", ascii);
        bounded(ascii);
        String multi = FileNames.sanitizeFileName(repeat("\u754c", 200) + ".apk");
        equal(repeat("\u754c", 78) + ".apk", multi);
        bounded(multi);
        String emoji = FileNames.sanitizeFileName(repeat("\ud83d\ude00", 100) + ".apk");
        equal(repeat("\ud83d\ude00", 59) + ".apk", emoji);
        bounded(emoji);
        bounded(FileNames.sanitizeFileName(repeat("a", 235) + "\ud83d\ude00.apk"));
        for (String extension : new String[]{".apk", ".APK", ".txt", ".apks", ".tar.gz"}) {
            String result = FileNames.sanitizeFileName(repeat("x", 500) + extension);
            // Only the final extension is reserved, as with FileUtils.
            check(result.endsWith(extension.substring(extension.lastIndexOf('.'))), "extension lost");
            bounded(result);
        }
        bounded(FileNames.sanitizeFileName("name." + repeat("x", 500)));
        String appended = FileNames.sanitizeFileName(ascii + repeat("_appended", 100) + ".apk");
        bounded(appended);
        check(appended.endsWith(".apk"), "appended extension lost");

        Path directory = Files.createTempDirectory(new File("build").toPath(), "filename-test-");
        File ordinary = directory.resolve("ordinary.apk").toFile();
        equal(ordinary, FileNames.getUnusedFile(ordinary));
        File numbered = directory.resolve("ordinary_25.apk").toFile();
        equal(numbered, FileNames.getUnusedFile(numbered));
        byte[] original = "do not overwrite".getBytes(StandardCharsets.UTF_8);
        Files.write(ordinary.toPath(), original);
        Files.write(numbered.toPath(), original);
        for (int i = 1; i <= 12; i++)
            Files.write(directory.resolve("ordinary_" + i + ".apk"), original);
        equal(directory.resolve("ordinary_13.apk").toFile(), FileNames.getUnusedFile(ordinary));
        equal(directory.resolve("ordinary_13.apk").toFile(), FileNames.getUnusedFile(numbered));
        check(Arrays.equals(original, Files.readAllBytes(ordinary.toPath())), "original changed");
        check(Arrays.equals(original, Files.readAllBytes(numbered.toPath())), "numbered file changed");
        check(!directory.resolve("ordinary_13.apk").toFile().exists(), "helper created a file");

        for (String base : new String[]{repeat("a", 400), repeat("\u754c", 200), repeat("\ud83d\ude00", 100)}) {
            File request = directory.resolve(base + ".apk").toFile();
            File first = FileNames.getUnusedFile(request);
            bounded(first.getName());
            check(first.getName().endsWith(".apk"), "initial extension lost");
            Files.write(first.toPath(), original);
            for (int i = 1; i <= 12; i++) {
                File next = FileNames.getUnusedFile(request);
                bounded(next.getName());
                check(next.getName().endsWith("_" + i + ".apk"), "wrong collision suffix: " + next);
                check(!next.exists(), "existing collision returned");
                Files.write(next.toPath(), original);
            }
            check(Arrays.equals(original, Files.readAllBytes(first.toPath())), "bounded original changed");
        }
        File bare = directory.resolve("bare").toFile();
        Files.write(bare.toPath(), original);
        equal(directory.resolve("bare_1").toFile(), FileNames.getUnusedFile(bare));
        File onlyCounter = directory.resolve("_25.apk").toFile();
        Files.write(onlyCounter.toPath(), original);
        equal(directory.resolve("_1.apk").toFile(), FileNames.getUnusedFile(onlyCounter));
        System.out.println("PASS: " + checks + " checks; collision evidence: " + directory.toAbsolutePath());
    }

    private static String repeat(String value, int count) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < count; i++)
            result.append(value);
        return result.toString();
    }

    private static void bounded(String value) {
        check(value.getBytes(StandardCharsets.UTF_8).length <= 240, "filename exceeds UTF-8 budget");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                check(i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1)), "broken pair");
                i++;
            } else {
                check(!Character.isLowSurrogate(c), "unpaired low surrogate");
            }
        }
    }

    private static void equal(Object expected, Object actual) {
        check(expected.equals(actual), "expected " + expected + ", got " + actual);
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition)
            throw new AssertionError(message);
    }
}
