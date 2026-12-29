package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Exercises installer launches without opening an installer or changing settings. */
public final class InstallLaunchTest {
    private InstallLaunchTest() {}

    private enum Scenario {
        PRIMARY_SUCCESS, PRIMARY_DENIED, FALLBACK_SUCCESS, FALLBACK_DENIED
    }

    private static final class LaunchContext extends ContextWrapper {
        final Scenario scenario;
        final List<Intent> attempts = new ArrayList<>();

        LaunchContext(Activity activity, Scenario scenario) {
            // Resource and service lookups for Toast still use the real activity.
            super(activity);
            this.scenario = scenario;
        }

        @Override public void startActivity(Intent intent) {
            attempts.add(new Intent(intent));
            if (attempts.size() == 1) {
                if (scenario == Scenario.PRIMARY_DENIED) {
                    throw new SecurityException("Primary installer denied");
                }
                if (scenario == Scenario.FALLBACK_SUCCESS
                        || scenario == Scenario.FALLBACK_DENIED) {
                    throw new ActivityNotFoundException("Primary installer missing");
                }
            } else if (scenario == Scenario.FALLBACK_DENIED) {
                throw new SecurityException("Fallback installer denied");
            }
            // Never delegate: no real activity may be launched by this test.
        }

        @Override public void startActivity(Intent intent, Bundle options) {
            startActivity(intent);
        }
    }

    /** Callable from the instrumentation worker or the main thread. */
    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        final Throwable[] failure = new Throwable[1];
        Runnable tests = () -> {
            try {
                runCases(activity);
            } catch (Throwable error) {
                failure[0] = error;
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            tests.run();
        } else {
            instrumentation.runOnMainSync(tests);
        }
        if (failure[0] instanceof Error) throw (Error) failure[0];
        if (failure[0] instanceof Exception) throw (Exception) failure[0];
        if (failure[0] != null) throw new AssertionError(failure[0]);
    }

    private static void runCases(Activity activity) throws Exception {
        Method install = Class.forName("com.abdurazaaqmohammed.utils.InstallUtil", true,
                activity.getClassLoader()).getMethod("installApk", Context.class, Uri.class);
        Uri uri = Uri.parse("content://dev.antisplit.regression/install/launch-test.apk");
        for (Scenario scenario : Scenario.values()) {
            LaunchContext context = new LaunchContext(activity, scenario);
            try {
                install.invoke(null, context, uri);
            } catch (InvocationTargetException error) {
                throw new AssertionError(scenario + ": installApk threw", error.getCause());
            }
            boolean fallback = scenario == Scenario.FALLBACK_SUCCESS
                    || scenario == Scenario.FALLBACK_DENIED;
            if (context.attempts.size() != (fallback ? 2 : 1)) {
                throw new AssertionError(scenario + ": wrong launch count: "
                        + context.attempts.size());
            }
            checkIntent(scenario, context.attempts.get(0), Intent.ACTION_INSTALL_PACKAGE, uri);
            if (fallback) {
                Intent intent = context.attempts.get(1);
                checkIntent(scenario, intent, Intent.ACTION_VIEW, uri);
                if (!"application/vnd.android.package-archive".equals(intent.getType())) {
                    throw new AssertionError(scenario + ": wrong fallback MIME type");
                }
            }
        }
        System.out.println("PASS installer success, denial, fallback success and fallback denial");
    }

    private static void checkIntent(Scenario scenario, Intent intent, String action, Uri uri) {
        if (!action.equals(intent.getAction())) {
            throw new AssertionError(scenario + ": wrong launch action: " + intent.getAction());
        }
        if (!uri.equals(intent.getData())) {
            throw new AssertionError(scenario + ": wrong launch URI: " + intent.getData());
        }
        if ((intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) {
            throw new AssertionError(scenario + ": missing URI read grant");
        }
    }
}
