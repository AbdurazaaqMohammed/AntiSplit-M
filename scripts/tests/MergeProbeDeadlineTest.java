import dev.antisplit.regression.MergeProbeDeadline;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class MergeProbeDeadlineTest {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    private static final class Queue implements MergeProbeDeadline.Dispatcher {
        Runnable queued;
        boolean removed;
        public boolean post(Runnable callback) { queued = callback; return true; }
        public void remove(Runnable callback) { check(callback == queued, "remove own callback"); removed = true; }
    }
    private static long now() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()); }
    public static void main(String[] args) throws Exception {
        AtomicLong clock = new AtomicLong(10);
        Queue queue = new Queue();
        boolean[] ran = {false};
        // A blocked dispatcher holds the callback. Advance uptime deterministically on post.
        MergeProbeDeadline.Dispatcher blocked = new MergeProbeDeadline.Dispatcher() {
            public boolean post(Runnable callback) { queue.post(callback); clock.set(20); return true; }
            public void remove(Runnable callback) { queue.remove(callback); }
        };
        long start = now();
        check(!MergeProbeDeadline.probe(blocked, clock::get, 20, () -> ran[0] = true), "blocked dispatcher expires");
        check(now() - start < 1000, "blocked dispatcher finite budget");
        check(queue.removed, "expired callback removed");
        clock.set(10); // Even if removal races with dispatch, cancellation prevents execution.
        queue.queued.run();
        check(!ran[0], "cancelled queued callback skipped");
        Queue alreadyExpired = new Queue();
        check(!MergeProbeDeadline.probe(alreadyExpired, clock::get, 10, () -> ran[0] = true), "expired before post");
        check(alreadyExpired.queued == null, "expired probe not posted");

        MergeProbeDeadline.Dispatcher immediate = new MergeProbeDeadline.Dispatcher() {
            public boolean post(Runnable callback) { callback.run(); return true; }
            public void remove(Runnable callback) { }
        };
        check(MergeProbeDeadline.probe(immediate, clock::get, 30, () -> ran[0] = true), "successful probe");
        check(ran[0], "successful action ran");
        AssertionError error = new AssertionError("expected");
        try {
            MergeProbeDeadline.probe(immediate, clock::get, 30, () -> { throw error; });
            throw new AssertionError("action Error lost");
        } catch (AssertionError caught) { check(caught == error, "same action Error"); }
        Exception exception = new Exception("expected");
        try {
            MergeProbeDeadline.probe(immediate, clock::get, 30, () -> { throw exception; });
            throw new AssertionError("action exception lost");
        } catch (RuntimeException caught) { check(caught.getCause() == exception, "same action exception cause"); }

        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        Thread[] worker = new Thread[1];
        MergeProbeDeadline.Dispatcher started = new MergeProbeDeadline.Dispatcher() {
            public boolean post(Runnable callback) {
                worker[0] = new Thread(callback, "fake-main-probe");
                worker[0].setDaemon(true);
                worker[0].start();
                return true;
            }
            public void remove(Runnable callback) { }
        };
        try {
            start = now();
            check(!MergeProbeDeadline.probe(started, MergeProbeDeadlineTest::now, start + 200, () -> {
                entered.countDown();
                release.await();
            }), "started blocked action times out");
            check(entered.getCount() == 0, "action started before timeout");
            check(now() - start < 1500, "started action does not hold caller");
        } finally {
            release.countDown();
            worker[0].join(1000);
        }
        check(!worker[0].isAlive(), "fake action cleaned up");
        Queue interrupted = new Queue();
        Thread.currentThread().interrupt();
        try {
            MergeProbeDeadline.probe(interrupted, clock::get, 30, () -> { });
            throw new AssertionError("interruption lost");
        } catch (InterruptedException expected) { check(interrupted.removed, "interrupted callback removed"); }
        interrupted.queued.run();
        System.out.println("PASS MergeProbeDeadlineTest checks=" + checks);
    }
}
