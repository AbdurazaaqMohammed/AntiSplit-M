package com.abdurazaaqmohammed.AntiSplit.main;

/** Host regression. Compile with MergeResults.java, then run this class with java. */
public final class MergeResultsTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        MergeResults<String> results = new MergeResults<>();
        results.beginBatch();
        check(results.current() == null && !results.producedOutput(), "not empty");
        String first = new String("base.apk");
        String second = new String("base.apk");
        results.add(first);
        results.add(second);
        java.util.List<String> snapshot = results.snapshot();
        check(snapshot.size() == 2 && snapshot.get(0) == first && snapshot.get(1) == second,
                "snapshot lost identity or order");
        snapshot.clear();
        check(results.size() == 2, "snapshot mutates retained results");
        results.saved(first, "base (1).apk");
        check(results.current() == second && results.savedName() == null, "wrong save target");
        results.next();
        check(results.current() == first && results.position() == 1, "wrap around");
        check("base (1).apk".equals(results.savedName()), "provider name lost");
        System.out.println("PASS identical file names, late save, wrap around and provider rename");

        results.beginBatch();
        check(results.current() == second && results.size() == 1, "retry lost");
        check(!results.producedOutput(), "old file counted as a new output");
        String third = "new.apk";
        results.add(third);
        check(results.producedOutput() && results.current() == third, "old retry hides new APK");
        results.next();
        check(results.current() == second, "retry inaccessible");
        results.saved(second, "retry.apk");
        results.saved(third, "new.apk");
        results.beginBatch();
        check(results.size() == 0 && results.current() == null, "kept saved results");
        System.out.println("PASS cancelled saves remain reachable without hiding new results");
    }
}
