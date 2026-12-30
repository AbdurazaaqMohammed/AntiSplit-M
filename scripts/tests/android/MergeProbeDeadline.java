package dev.antisplit.regression;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Test-only main-queue probe with an existing uptime deadline. */
public final class MergeProbeDeadline {
    public interface Clock { long uptimeMillis(); }
    public interface Dispatcher {
        boolean post(Runnable callback);
        void remove(Runnable callback);
    }
    public interface Action { void run() throws Exception; }

    public static boolean probe(Dispatcher dispatcher, Clock clock, long deadline, Action action)
            throws InterruptedException {
        if (clock.uptimeMillis() >= deadline) return false;
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger state = new AtomicInteger(); // queued, started, or cancelled
        Throwable[] failure = new Throwable[1];
        Runnable callback = () -> {
            if (clock.uptimeMillis() >= deadline || !state.compareAndSet(0, 1)) return;
            try { action.run(); }
            catch (Throwable error) { failure[0] = error; }
            finally { done.countDown(); }
        };
        try {
            if (!dispatcher.post(callback)) return false;
            for (;;) {
                long remaining = deadline - clock.uptimeMillis();
                if (remaining <= 0) return false;
                if (!done.await(Math.min(remaining, 100), TimeUnit.MILLISECONDS)) continue;
                if (clock.uptimeMillis() >= deadline) return false;
                if (failure[0] instanceof Error) throw (Error) failure[0];
                if (failure[0] != null) throw new RuntimeException(failure[0]);
                return true;
            }
        } finally {
            state.compareAndSet(0, 2);
            dispatcher.remove(callback);
        }
    }
}
