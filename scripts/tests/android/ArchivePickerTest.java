package dev.antisplit.regression;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.view.View;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Exercises the actual button without opening a document picker. */
public final class ArchivePickerTest {
    private static Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    @SuppressWarnings("unchecked")
    public static void run(Instrumentation instrumentation, Activity activity) throws Exception {
        // A final successful launch proves both failure paths leave the button usable.
        for (int scenario = 0; scenario < 3; scenario++) {
            final int test = scenario;
            int[] attempts = {0};
            Throwable[] failure = new Throwable[1];
            Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
                @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                    attempts[0]++;
                    if (!Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())
                            || !intent.hasCategory(Intent.CATEGORY_OPENABLE)
                            || !"*/*".equals(intent.getType())
                            || !intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
                        throw new AssertionError("Wrong archive picker intent");
                    if (test == 0) throw new SecurityException("Injected picker denial");
                    if (test == 1) throw new ActivityNotFoundException("Injected missing picker");
                    return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null);
                }
            };
            instrumentation.addMonitor(monitor);
            try {
                instrumentation.runOnMainSync(() -> {
                    try {
                        Object results = field(activity, "results");
                        Object retained = field(activity, "retained");
                        List<?> files = new ArrayList<>((List<?>) field(results, "files"));
                        Map<Object, String> saved = new IdentityHashMap<>((Map<Object, String>) field(results, "savedNames"));
                        Object selected = field(results, "selected");
                        Object batchStart = field(results, "batchStart");
                        Object status = field(activity, "batchStatus");
                        Object merging = field(activity, "merging");
                        Object running = field(field(activity, "merger"), "running");
                        Object active = field(retained, "activeSave");
                        List<?> queue = new ArrayList<>((java.util.Collection<?>) field(retained, "saveQueue"));
                        View button = (View) field(activity, "decodeButton");
                        if (!button.isEnabled() || !button.performClick() || !button.isEnabled())
                            throw new AssertionError("Archive button became unusable");
                        if (attempts[0] != 1 || field(activity, "results") != results
                                || !files.equals(field(results, "files")) || !saved.equals(field(results, "savedNames"))
                                || !selected.equals(field(results, "selected")) || !batchStart.equals(field(results, "batchStart"))
                                || !status.equals(field(activity, "batchStatus")) || !merging.equals(field(activity, "merging"))
                                || !running.equals(field(field(activity, "merger"), "running"))
                                || active != field(retained, "activeSave")
                                || !queue.equals(new ArrayList<>((java.util.Collection<?>) field(retained, "saveQueue"))))
                            throw new AssertionError("Picker launch changed merge/results state");
                    } catch (Throwable error) { failure[0] = error; }
                });
                instrumentation.waitForIdleSync();
                if (failure[0] instanceof Error) throw (Error) failure[0];
                if (failure[0] != null) throw new Exception("Archive picker check failed", failure[0]);
                if (attempts[0] != 1) throw new AssertionError("Extra picker launch");
            } finally { instrumentation.removeMonitor(monitor); }
        }
    }
}
