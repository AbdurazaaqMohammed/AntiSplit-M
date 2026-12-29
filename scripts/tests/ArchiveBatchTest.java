package com.abdurazaaqmohammed.AntiSplit.main;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Compile with ArchiveBatch.java, then run with java. */
public final class ArchiveBatchTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        List<String> completed = new ArrayList<>();
        List<Exception> failures = new ArrayList<>();
        ArchiveBatch.run(Arrays.asList("first", "bad", "last"), item -> {
            if (item.equals("bad")) throw new IOException("malformed archive");
            completed.add(item);
        }, () -> false, failures::add);
        check(completed.equals(Arrays.asList("first", "last")), "remaining archive skipped");
        check(failures.size() == 1, "failure not reported exactly once");
        completed.clear();
        ArchiveBatch.run(Arrays.asList("bad", "last"), item -> {
            if (item.equals("bad")) throw new IOException("malformed archive");
            completed.add(item);
        }, () -> false, failures::add);
        check(completed.equals(Arrays.asList("last")), "first failure aborted batch");
        check(failures.size() == 2, "first failure lost");
        System.out.println("PASS bad archives at first and middle positions do not stop valid jobs");

        completed.clear();
        boolean[] cancelled = {false};
        ArchiveBatch.run(Arrays.asList("first", "last"), item -> {
            completed.add(item);
            cancelled[0] = true;
            throw new IOException("cancelled copy");
        }, () -> cancelled[0], failures::add);
        check(completed.equals(Arrays.asList("first")), "cancellation ignored");
        check(failures.size() == 2, "cancellation reported as failure");
        ArchiveBatch.run(Arrays.asList("never"), completed::add, () -> true, failures::add);
        check(completed.size() == 1, "pre-cancelled work ran");
        System.out.println("PASS cancellation stops queued jobs without reporting a false failure");

        try {
            ArchiveBatch.run(Arrays.asList("first", "last"), item -> {
                throw new InterruptedException("stop");
            }, () -> false, failures::add);
            throw new AssertionError("interruption swallowed");
        } catch (InterruptedException expected) {
            check(Thread.interrupted(), "interrupt flag not restored");
        }
        ArchiveBatch.run(Arrays.asList("first", "last"), item -> {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException();
        }, () -> false, failures::add);
        check(Thread.interrupted() && failures.size() == 2, "I/O interruption reported as failure");
        try {
            ArchiveBatch.run(Arrays.asList("first"), item -> {
                throw new AssertionError("fatal");
            }, () -> false, failures::add);
            throw new IllegalStateException("fatal error swallowed");
        } catch (AssertionError expected) {
            check("fatal".equals(expected.getMessage()), "wrong error");
        }
        System.out.println("PASS interruption and fatal errors do not continue the batch");
    }
}
