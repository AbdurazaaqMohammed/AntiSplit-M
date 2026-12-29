package com.abdurazaaqmohammed.AntiSplit.main;

import android.app.DownloadManager;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.ViewModel;

import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Main-thread state. Only download queries run on the worker. Nothing survives process death. */
public final class UpdateState extends ViewModel {
    private static final Executor WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "update-status");
        thread.setDaemon(true);
        return thread;
    });

    public static final class PendingRequest {
        public final String version;
        public final String url;

        public PendingRequest(String version, String url) {
            this.version = version;
            this.url = url;
        }
    }

    public interface StatusReader {
        Outcome read(long id) throws Exception;
    }

    public interface Listener {
        void ready(Uri uri);
        void failed();
    }

    public static final class Outcome {
        private static final int PENDING = 0, RETRY = 1, FAILED = 2, READY = 3;
        private final int kind;
        private final Uri uri;

        private Outcome(int kind, Uri uri) {
            this.kind = kind;
            this.uri = uri;
        }

        public static Outcome pending() { return new Outcome(PENDING, null); }
        public static Outcome retry() { return new Outcome(RETRY, null); }
        public static Outcome failed() { return new Outcome(FAILED, null); }
        public static Outcome ready(Uri uri) {
            return uri == null ? failed() : new Outcome(READY, uri);
        }
    }

    private final Executor worker;
    private final Executor main;
    private WeakReference<Listener> owner = new WeakReference<>(null);
    private PendingRequest pendingRequest;
    private long downloadId;
    private long generation;
    private long queryGeneration = -1;
    private boolean reconcileRequested;
    // Production readers capture only the application context, never an Activity.
    private StatusReader latestReader;
    private Uri readyUri;
    private boolean failurePending;

    public UpdateState() {
        this(WORKER, command -> new Handler(Looper.getMainLooper()).post(command));
    }

    public UpdateState(Executor worker, Executor main) {
        this.worker = worker;
        this.main = main;
    }

    public void setPendingRequest(PendingRequest request) { pendingRequest = request; }

    public PendingRequest takePendingRequest() {
        PendingRequest request = pendingRequest;
        pendingRequest = null;
        return request;
    }

    public long getDownloadId() { return downloadId; }

    public void trackDownload(long id) {
        if (id <= 0) return;
        generation++;
        downloadId = id;
        readyUri = null;
        failurePending = false;
        queryGeneration = -1;
        reconcileRequested = false;
        latestReader = null;
    }

    public void attach(Listener listener) {
        owner = new WeakReference<>(listener);
        deliver();
    }

    public void detach(Listener listener) {
        if (owner.get() == listener) owner.clear();
    }

    public void reportFailure() {
        failurePending = true;
        deliver();
    }

    public void reconcile(StatusReader reader) {
        deliver();
        if (downloadId <= 0 || readyUri != null) return;
        latestReader = reader;
        if (queryGeneration == generation) {
            reconcileRequested = true;
            return;
        }
        startQuery(reader);
    }

    private void startQuery(StatusReader reader) {
        final long id = downloadId;
        final long token = generation;
        reconcileRequested = false;
        queryGeneration = token;
        try {
            worker.execute(() -> {
                Outcome result;
                try {
                    result = reader.read(id);
                } catch (Exception e) {
                    result = Outcome.retry();
                }
                final Outcome outcome = result == null ? Outcome.retry() : result;
                main.execute(() -> completeQuery(id, token, outcome));
            });
        } catch (RuntimeException e) {
            if (generation == token && queryGeneration == token) queryGeneration = -1;
        }
    }

    private void completeQuery(long id, long token, Outcome outcome) {
        // An older worker must not clear the newer generation's in-flight marker.
        if (generation != token || downloadId != id || queryGeneration != token) return;
        queryGeneration = -1;
        if (outcome.kind == Outcome.FAILED) {
            downloadId = 0;
            generation++;
            reconcileRequested = false;
            latestReader = null;
            failurePending = true;
        } else if (outcome.kind == Outcome.READY) {
            reconcileRequested = false;
            latestReader = null;
            readyUri = outcome.uri;
        } else if (reconcileRequested) {
            // Coalesce triggers received during this query into one fresh read.
            // startQuery clears the flag, so a retry alone cannot create a loop.
            startQuery(latestReader);
        }
        deliver();
    }

    private void deliver() {
        Listener listener = owner.get();
        if (listener == null) return;
        if (readyUri != null) {
            Uri uri = readyUri;
            readyUri = null;
            downloadId = 0;
            generation++;
            queryGeneration = -1;
            reconcileRequested = false;
            latestReader = null;
            listener.ready(uri);
        }
        // A callback can detach its owner (for example, by opening an installer).
        if (failurePending && owner.get() == listener) {
            failurePending = false;
            listener.failed();
        }
    }

    public static StatusReader applicationReader(Context context) {
        final Context application = context.getApplicationContext();
        return id -> {
            DownloadManager manager = (DownloadManager) application.getSystemService(
                    Context.DOWNLOAD_SERVICE);
            if (manager == null) return Outcome.retry();
            try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(id))) {
                if (cursor == null) return Outcome.retry();
                if (!cursor.moveToFirst()) return Outcome.failed();
                int status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                if (status == DownloadManager.STATUS_SUCCESSFUL)
                    return Outcome.ready(manager.getUriForDownloadedFile(id));
                if (status == DownloadManager.STATUS_FAILED) return Outcome.failed();
                return Outcome.pending();
            }
        };
    }
}
