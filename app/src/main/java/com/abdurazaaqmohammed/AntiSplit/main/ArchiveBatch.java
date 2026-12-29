package com.abdurazaaqmohammed.AntiSplit.main;

/** Archives are independent jobs. A failed archive must not discard the remaining jobs. */
final class ArchiveBatch {
    interface Work<T> { void run(T item) throws Exception; }
    interface Failure { void report(Exception error); }
    interface Cancellation { boolean requested(); }

    private ArchiveBatch() { }

    static <T> void run(Iterable<T> items, Work<T> work, Cancellation cancellation,
            Failure failure) throws Exception {
        for (T item : items) {
            if (cancellation.requested() || Thread.currentThread().isInterrupted()) return;
            try {
                work.run(item);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw error;
            } catch (Exception error) {
                if (cancellation.requested() || Thread.currentThread().isInterrupted()) return;
                failure.report(error);
            }
        }
    }
}
