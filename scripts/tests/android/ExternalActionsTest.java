package dev.antisplit.regression;

import android.app.Activity;
import android.app.DownloadManager;
import android.app.Instrumentation;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Exercises external-action seams without launching activities or downloading files. */
public final class ExternalActionsTest {
    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        Throwable[] failure = new Throwable[1];
        instrumentation.runOnMainSync(() -> {
            try { check(activity.getClassLoader()); }
            catch (Throwable error) { failure[0] = error; }
        });
        if (failure[0] instanceof Error) throw (Error) failure[0];
        if (failure[0] != null) throw new Exception("External action checks failed", failure[0]);
    }

    private static Object invoke(Method method, Object... arguments) throws Exception {
        try { return method.invoke(null, arguments); }
        catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Error) throw (Error) cause;
            if (cause instanceof Exception) throw (Exception) cause;
            throw error;
        }
    }

    private static void check(ClassLoader loader) throws Exception {
        Class<?> links = Class.forName("com.abdurazaaqmohammed.utils.ExternalLinks", true, loader);
        Class<?> launcher = Class.forName(links.getName() + "$Launcher", true, loader);
        Method launch = links.getDeclaredMethod("launch", Uri.class, launcher, Runnable.class);
        launch.setAccessible(true);
        Uri uri = Uri.parse("https://example.invalid/regression?source=test#marker");
        for (int scenario = 0; scenario < 3; scenario++) {
            final int test = scenario;
            int[] calls = new int[2];
            Object proxy = Proxy.newProxyInstance(loader, new Class<?>[]{launcher}, (object, method, args) -> {
                if (!method.getName().equals("launch")) throw new AssertionError("Unexpected link method");
                calls[0]++;
                Intent intent = (Intent) args[0];
                if (!Intent.ACTION_VIEW.equals(intent.getAction()) || !uri.equals(intent.getData()))
                    throw new AssertionError("Link action or URI changed");
                if (test == 1) throw new ActivityNotFoundException("Injected missing handler");
                if (test == 2) throw new SecurityException("Injected denial");
                return null;
            });
            boolean result = (Boolean) invoke(launch, uri, proxy, (Runnable) () -> calls[1]++);
            if (result != (test == 0) || calls[0] != 1 || calls[1] != (test == 0 ? 0 : 1))
                throw new AssertionError("Wrong link outcome: " + test);
        }

        Class<?> updates = Class.forName("com.abdurazaaqmohammed.utils.UpdateUtil", true, loader);
        Class<?> release = Class.forName(updates.getName() + "$ReleaseInfo", true, loader);
        Class<?> enqueuer = Class.forName(updates.getName() + "$DownloadEnqueuer", true, loader);
        Constructor<?> constructor = release.getDeclaredConstructor(String.class, String.class, String.class);
        constructor.setAccessible(true);
        Method enqueue = updates.getDeclaredMethod("enqueueUpdate", release, enqueuer, Runnable.class);
        enqueue.setAccessible(true);
        // Success, denied service, invalid argument, unavailable service/state, zero/negative ID,
        // and invalid URL rejected during Request construction before any enqueue call.
        for (int scenario = 0; scenario < 7; scenario++) {
            final int test = scenario;
            int[] calls = new int[2];
            Object info = constructor.newInstance("1.2.3", test == 6
                    ? "file:///invalid-update.apk" : "https://example.invalid/update.apk", "Test changes");
            Object proxy = Proxy.newProxyInstance(loader, new Class<?>[]{enqueuer}, (object, method, args) -> {
                if (!method.getName().equals("enqueue") || !(args[0] instanceof DownloadManager.Request))
                    throw new AssertionError("Expected a constructed download request");
                calls[0]++;
                if (test == 1) throw new SecurityException("Injected denial");
                if (test == 2) throw new IllegalArgumentException("Injected argument failure");
                if (test == 3) throw new IllegalStateException("Injected unavailable service");
                return test == 4 ? 0L : test == 5 ? -7L : 42L;
            });
            long result = (Long) invoke(enqueue, info, proxy, (Runnable) () -> calls[1]++);
            if ((test == 0 ? result != 42L : result != -1L)
                    || calls[0] != (test == 6 ? 0 : 1) || calls[1] != (test == 0 ? 0 : 1))
                throw new AssertionError("Wrong update enqueue outcome: " + test);
        }
    }
}
