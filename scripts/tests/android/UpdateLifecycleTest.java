package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.Uri;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;

/** Deterministic update ownership tests. No platform download or installer is used. */
public final class UpdateLifecycleTest {
    public interface Activities {
        Activity current();
        void recreate() throws Exception;
    }

    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        public void execute(Runnable task) { tasks.add(task); }
        void drain() {
            int count = 0;
            while (!tasks.isEmpty()) {
                if (++count > 50) throw new AssertionError("Unexpected update task loop");
                tasks.remove().run();
            }
        }
    }

    private interface Checked { void run() throws Exception; }
    private static void main(Instrumentation instrumentation, Checked action) throws Exception {
        Throwable[] error = new Throwable[1];
        instrumentation.runOnMainSync(() -> {
            try { action.run(); } catch (Throwable failure) { error[0] = failure; }
        });
        if (error[0] instanceof Error) throw (Error) error[0];
        if (error[0] != null) throw new Exception("Update lifecycle check failed", error[0]);
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getMethod(name, types);
        return method.invoke(target, args);
    }

    public static void run(Instrumentation instrumentation, Activities activities) throws Exception {
        ClassLoader loader = activities.current().getClassLoader();
        Class<?> type = Class.forName("com.abdurazaaqmohammed.AntiSplit.main.UpdateState", true, loader);
        Class<?> request = Class.forName(type.getName() + "$PendingRequest", true, loader);
        Object pending = request.getConstructor(String.class, String.class)
                .newInstance("test-version", "https://example.invalid/update.apk");
        Object[] retained = new Object[1];
        Object[] previous = new Object[1];
        main(instrumentation, () -> {
            retained[0] = field(activities.current(), "updateState");
            previous[0] = call(retained[0], "takePendingRequest", new Class<?>[0]);
            call(retained[0], "setPendingRequest", new Class<?>[]{request}, pending);
        });
        try {
            activities.recreate();
            main(instrumentation, () -> {
                Object state = field(activities.current(), "updateState");
                if (state != retained[0] || call(state, "takePendingRequest", new Class<?>[0]) != pending
                        || call(state, "takePendingRequest", new Class<?>[0]) != null)
                    throw new AssertionError("Pending permission request not retained/taken once");
                if (!"test-version".equals(request.getField("version").get(pending))
                        || !"https://example.invalid/update.apk".equals(request.getField("url").get(pending)))
                    throw new AssertionError("Pending request values changed");
                call(state, "setPendingRequest", new Class<?>[]{request}, pending);
                Method denied = activities.current().getClass().getDeclaredMethod(
                        "handlePermissionResult", int.class, boolean.class);
                denied.setAccessible(true);
                denied.invoke(activities.current(), field(activities.current(), "REQUEST_UPDATE_PERMISSION"), false);
                if (call(state, "takePendingRequest", new Class<?>[0]) != null)
                    throw new AssertionError("Permission denial did not clear pending request");
            });
        } finally {
            main(instrumentation, () -> call(retained[0], "setPendingRequest", new Class<?>[]{request}, previous[0]));
        }
        main(instrumentation, () -> checkState(loader, type, request, pending));
        main(instrumentation, () -> checkDelayedResults(activities.current(), loader));
        main(instrumentation, () -> checkDownloadReceiver(activities.current(), loader, type));
    }

    private static void checkDelayedResults(Activity activity, ClassLoader loader) throws Exception {
        Class<?> util = Class.forName("com.abdurazaaqmohammed.utils.UpdateUtil", true, loader);
        Method result = util.getDeclaredMethod("updateResult", activity.getClass(), boolean.class,
                String.class, Runnable.class);
        result.setAccessible(true);
        Object settings = call(activity, "getSettings", new Class<?>[0]);
        Field enabled = settings.getClass().getField("checkForUpdates");
        Field last = settings.getClass().getField("lastVersionChecked");
        boolean originalEnabled = enabled.getBoolean(settings);
        Object originalLast = last.get(settings);
        Queue ui = new Queue();
        int[] shown = new int[2];
        Runnable automatic = () -> shown[0]++;
        Runnable manual = () -> shown[1]++;
        try {
            enabled.setBoolean(settings, true);
            last.set(settings, null);
            ui.execute((Runnable) result.invoke(null, activity, false, "2.99", automatic));
            ui.execute((Runnable) result.invoke(null, activity, true, "2.99", manual));
            enabled.setBoolean(settings, false);
            ui.drain();
            if (shown[0] != 0 || shown[1] != 1)
                throw new AssertionError("Opt-out must suppress only the delayed automatic result");

            enabled.setBoolean(settings, true);
            ui.execute((Runnable) result.invoke(null, activity, false, "2.99", automatic));
            ui.execute((Runnable) result.invoke(null, activity, true, "2.99", manual));
            last.set(settings, "2.99");
            ui.drain();
            if (shown[0] != 0 || shown[1] != 2)
                throw new AssertionError("Seen version must suppress only the delayed automatic result");
            ui.execute((Runnable) result.invoke(null, activity, false, "2.100", automatic));
            ui.drain();
            if (shown[0] != 1) throw new AssertionError("Unseen automatic result suppressed");
        } finally {
            enabled.setBoolean(settings, originalEnabled);
            last.set(settings, originalLast);
        }
    }

    private static void checkDownloadReceiver(Activity activity, ClassLoader loader, Class<?> type) throws Exception {
        Queue worker = new Queue();
        Queue ui = new Queue();
        Object state = type.getConstructor(Executor.class, Executor.class).newInstance(worker, ui);
        Class<?> readerType = Class.forName(type.getName() + "$StatusReader", true, loader);
        Class<?> listenerType = Class.forName(type.getName() + "$Listener", true, loader);
        Class<?> outcomeType = Class.forName(type.getName() + "$Outcome", true, loader);
        Object[] outcome = {outcomeType.getMethod("pending").invoke(null)};
        int[] counts = new int[3]; // queries, ready, failed
        Uri uri = Uri.parse("content://regression/receiver-update");
        Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{listenerType}, (proxy, method, args) -> {
            if (method.getName().equals("ready")) {
                if (!uri.equals(args[0]) || ((Number) call(state, "getDownloadId", new Class<?>[0])).longValue() > 0)
                    throw new AssertionError("Receiver delivered wrong URI or unconsumed tracking");
                counts[1]++;
            } else if (method.getName().equals("failed")) counts[2]++;
            else throw new AssertionError("Unexpected receiver listener callback");
            return null;
        });
        Object reader = Proxy.newProxyInstance(loader, new Class<?>[]{readerType}, (proxy, method, args) -> {
            if (!method.getName().equals("read") || !Long.valueOf(42).equals(args[0]))
                throw new AssertionError("Receiver queried an untracked download");
            counts[0]++;
            return outcome[0];
        });
        Field stateField = activity.getClass().getDeclaredField("updateState");
        Field readerField = activity.getClass().getDeclaredField("updateStatusReader");
        Field foregroundField = activity.getClass().getDeclaredField("updateForeground");
        stateField.setAccessible(true);
        readerField.setAccessible(true);
        foregroundField.setAccessible(true);
        Object originalState = stateField.get(activity);
        Object originalReader = readerField.get(activity);
        Object originalForeground = foregroundField.get(activity);
        android.content.BroadcastReceiver receiver = (android.content.BroadcastReceiver) field(activity, "downloadReceiver");
        try {
            stateField.set(activity, state);
            readerField.set(activity, reader);
            foregroundField.set(activity, true);
            call(state, "attach", new Class<?>[]{listenerType}, listener);
            call(state, "trackDownload", new Class<?>[]{long.class}, 42L);
            String action = android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE;
            String extra = android.app.DownloadManager.EXTRA_DOWNLOAD_ID;
            receiver.onReceive(activity, new android.content.Intent(action));
            receiver.onReceive(activity, new android.content.Intent(action).putExtra(extra, 0L));
            receiver.onReceive(activity, new android.content.Intent(action).putExtra(extra, 43L));
            if (!worker.tasks.isEmpty() || !ui.tasks.isEmpty() || counts[0] != 0)
                throw new AssertionError("Unmatched completion scheduled a query");
            android.content.Intent tracked = new android.content.Intent(action).putExtra(extra, 42L);
            receiver.onReceive(activity, tracked);
            if (worker.tasks.size() != 1) throw new AssertionError("Tracked completion did not schedule one query");
            worker.drain(); ui.drain();
            if (counts[0] != 1 || counts[1] != 0 || counts[2] != 0
                    || ((Number) call(state, "getDownloadId", new Class<?>[0])).longValue() != 42
                    || !worker.tasks.isEmpty() || !ui.tasks.isEmpty())
                throw new AssertionError("Pending receiver query consumed tracking or installed");
            outcome[0] = outcomeType.getMethod("ready", Uri.class).invoke(null, uri);
            receiver.onReceive(activity, tracked);
            if (worker.tasks.size() != 1) throw new AssertionError("Second completion did not schedule one fresh query");
            worker.drain(); ui.drain();
            receiver.onReceive(activity, tracked);
            if (counts[0] != 2 || counts[1] != 1 || counts[2] != 0
                    || ((Number) call(state, "getDownloadId", new Class<?>[0])).longValue() > 0
                    || !worker.tasks.isEmpty() || !ui.tasks.isEmpty())
                throw new AssertionError("Receiver replay queried or delivered more than once");
        } finally {
            stateField.set(activity, originalState);
            readerField.set(activity, originalReader);
            foregroundField.set(activity, originalForeground);
            call(state, "detach", new Class<?>[]{listenerType}, listener);
        }
    }

    private static void checkState(ClassLoader loader, Class<?> type, Class<?> request, Object pending) throws Exception {
        Queue worker = new Queue();
        Queue ui = new Queue();
        Constructor<?> constructor = type.getConstructor(Executor.class, Executor.class);
        Object state = constructor.newInstance(worker, ui);
        Class<?> readerType = Class.forName(type.getName() + "$StatusReader", true, loader);
        Class<?> listenerType = Class.forName(type.getName() + "$Listener", true, loader);
        Class<?> outcomeType = Class.forName(type.getName() + "$Outcome", true, loader);
        Object ready = outcomeType.getMethod("ready", Uri.class).invoke(null, Uri.parse("content://regression/update"));
        Object[] outcome = {ready};
        long[] expectedId = {42};
        int[] counts = new int[3]; // old owner, current ready, current failure
        boolean[] throwInstaller = {false};
        int[] queries = {0};
        Object old = Proxy.newProxyInstance(loader, new Class<?>[]{listenerType}, (proxy, method, args) -> {
            counts[0]++;
            return null;
        });
        Object owner = Proxy.newProxyInstance(loader, new Class<?>[]{listenerType}, (proxy, method, args) -> {
            if (((Number) call(state, "getDownloadId", new Class<?>[0])).longValue() > 0)
                throw new AssertionError("Tracking not consumed before owner callback");
            if (method.getName().equals("ready")) {
                counts[1]++;
                if (args[0] == null) throw new AssertionError("Null URI delivered as ready");
                if (throwInstaller[0]) throw new IllegalStateException("Injected installer failure");
            } else if (method.getName().equals("failed")) counts[2]++;
            else throw new AssertionError("Unexpected listener method");
            return null;
        });
        Object reader = Proxy.newProxyInstance(loader, new Class<?>[]{readerType}, (proxy, method, args) -> {
            queries[0]++;
            if (!Long.valueOf(expectedId[0]).equals(args[0])) throw new AssertionError("Wrong queried ID");
            if (outcome[0] instanceof RuntimeException) throw (RuntimeException) outcome[0];
            return outcome[0];
        });
        call(state, "setPendingRequest", new Class<?>[]{request}, pending);
        // Denial consumes the immutable request without enqueueing it.
        if (call(state, "takePendingRequest", new Class<?>[0]) != pending
                || call(state, "takePendingRequest", new Class<?>[0]) != null)
            throw new AssertionError("Denied permission left a pending request");
        call(state, "trackDownload", new Class<?>[]{long.class}, 42L);
        call(state, "attach", new Class<?>[]{listenerType}, old);
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        call(state, "detach", new Class<?>[]{listenerType}, old);
        worker.drain(); ui.drain();
        if (counts[0] != 0 || counts[1] != 0) throw new AssertionError("Detached owner received install");
        call(state, "attach", new Class<?>[]{listenerType}, owner);
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        worker.drain(); ui.drain();
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        worker.drain(); ui.drain();
        if (counts[1] != 1 || counts[2] != 0) throw new AssertionError("Resume delivery not exactly once");

        call(state, "trackDownload", new Class<?>[]{long.class}, 42L);
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        worker.drain(); // Old completion is queued on UI.
        call(state, "trackDownload", new Class<?>[]{long.class}, 43L);
        expectedId[0] = 43;
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        ui.drain();
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        if (((Number) call(state, "getDownloadId", new Class<?>[0])).longValue() != 43 || worker.tasks.size() != 1)
            throw new AssertionError("Stale completion consumed new tracking/query");
        outcome[0] = outcomeType.getMethod("pending").invoke(null);
        worker.drain(); ui.drain();
        // The explicit trigger above may request one followup for generation 43.
        if (worker.tasks.size() != 1) throw new AssertionError("New generation lost its coalesced trigger");
        worker.drain(); ui.drain();
        if (!worker.tasks.isEmpty() || !ui.tasks.isEmpty())
            throw new AssertionError("Pending outcome retried without another trigger");
        for (Object retainedOutcome : new Object[]{outcome[0], outcomeType.getMethod("retry").invoke(null),
                new IllegalStateException("Injected query failure")}) {
            outcome[0] = retainedOutcome;
            call(state, "reconcile", new Class<?>[]{readerType}, reader);
            worker.drain(); ui.drain();
            if (((Number) call(state, "getDownloadId", new Class<?>[0])).longValue() != 43)
                throw new AssertionError("Pending/retry/query error consumed tracking");
        }
        outcome[0] = ready;
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        worker.drain(); ui.drain();
        if (counts[1] != 2) throw new AssertionError("Query did not recover");
        // A completion broadcast can arrive after a PENDING read but before its UI delivery.
        call(state, "trackDownload", new Class<?>[]{long.class}, 43L);
        outcome[0] = outcomeType.getMethod("pending").invoke(null);
        int beforeQueries = queries[0];
        int beforeReady = counts[1];
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        worker.drain(); // PENDING is now queued on main, with the query still in flight.
        for (int trigger = 0; trigger < 3; trigger++)
            call(state, "reconcile", new Class<?>[]{readerType}, reader);
        if (!worker.tasks.isEmpty() || ui.tasks.size() != 1 || queries[0] != beforeQueries + 1)
            throw new AssertionError("In-flight triggers started concurrent queries");
        outcome[0] = ready;
        ui.drain();
        if (worker.tasks.size() != 1 || counts[1] != beforeReady)
            throw new AssertionError("Completion trigger was not coalesced into one followup");
        worker.drain(); ui.drain();
        if (queries[0] != beforeQueries + 2 || counts[1] != beforeReady + 1
                || !worker.tasks.isEmpty() || !ui.tasks.isEmpty()
                || ((Number) call(state, "getDownloadId", new Class<?>[0])).longValue() > 0)
            throw new AssertionError("Completion race lost ready delivery or retried without a trigger");
        for (Object failed : new Object[]{outcomeType.getMethod("failed").invoke(null),
                outcomeType.getMethod("ready", Uri.class).invoke(null, new Object[]{null})}) {
            call(state, "trackDownload", new Class<?>[]{long.class}, 43L);
            outcome[0] = failed;
            int before = counts[2];
            call(state, "reconcile", new Class<?>[]{readerType}, reader);
            worker.drain(); ui.drain();
            call(state, "reconcile", new Class<?>[]{readerType}, reader);
            worker.drain(); ui.drain();
            if (counts[2] != before + 1) throw new AssertionError("Failed/missing URI not consumed once");
        }
        call(state, "trackDownload", new Class<?>[]{long.class}, 43L);
        outcome[0] = ready;
        throwInstaller[0] = true;
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        worker.drain();
        try { ui.drain(); } catch (IllegalStateException expected) { /* tracking must already be gone */ }
        int delivered = counts[1];
        call(state, "reconcile", new Class<?>[]{readerType}, reader);
        worker.drain(); ui.drain();
        if (counts[1] != delivered || ((Number) call(state, "getDownloadId", new Class<?>[0])).longValue() > 0)
            throw new AssertionError("Throwing installer left retryable tracking");
        call(state, "detach", new Class<?>[]{listenerType}, owner);
    }
}
