# Error dialog ownership checks

## Changes

Each error reporter keeps at most one visible dialog. Normal merge errors, save
errors, and out-of-memory messages use the same ownership check. Queued callbacks
check ownership when they run, not when the failure arrives.

Later failures still update inline diagnostics. The first dialog keeps its
contents and report actions until dismissal. A later failure can then open a new
dialog. This does not suppress all subsequent reports for an entire batch.

`clear()` invalidates queued presentations and dismisses only the reporter's
dialog. `clearError()` changes inline text only. Activity destruction calls
`dispose()` after capturing retained text. Disposal keeps the diagnostic fields.
Public reports retain their existing privacy limits: no exception messages,
provider URIs, or file logs are added.

## Focused coverage

`ErrorPresentationTest` covers queued and visible bursts, normal/OOM and
merge/save orders, stable first contents, latest inline text, dismissal recovery,
visible and queued cleanup, and an unrelated window that must stay open.

The tests simulate disposal. They do not establish real Activity recreation,
actual memory exhaustion, or every third-party provider failure. They do not
open a browser, use the clipboard, or inspect report-button payloads.

## Build and negative control

The main debug build, debug lint, release build, and isolated debug build exited
0. Lint reported 0 errors and 490 warnings. Evidence:
`build/session-improvements/error-final/main-build.log`, `staged-build.log`, and
`commands.log`.

The updated test reproduced three stacked dialogs against the pre-fix app.
The runner exited 1 with `Queued burst stacked dialogs: 3`, as expected. See
`build/session-improvements/error-final/negative-ErrorPresentation-device-test.log`.

The first candidate run failed a combined dialog-content assertion. It is not
counted as a pass. The test now checks dialog identity, visibility, title,
diagnostic, and action labels separately after idle. This avoids comparing a
whole window snapshot captured before layout. The original failure alone does
not establish a production defect or prove that layout timing caused it.

## Final emulator checks

From `build/session-material/isolated-project`, both focused commands exited 0:

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -Serial emulator-5554 -TestMode ErrorPresentation
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -Serial emulator-5554 -TestMode MergeSmoke
```

The final test reported `PASS error presentation checks`. The merge smoke test
passed archive, selected file APK, and selected content APK paths. A valid archive
saved after a broken archive. Logs and command exits are under
`build/session-improvements/error-semantic/`. The timeout stayed at 300 seconds.

All four smoke outputs passed `apksigner verify --verbose` and
`zipalign -c -P 16 4`, each with exit 0. See `commands.log:15–36` and
`output-check/` in that folder. The main and staged build evidence was reused:
only the instrumentation test changed after those successful builds.

Preference restoration completed. Temporary test packages were removed. The
original app's APK path and SHA-256 stayed unchanged. See the runner logs,
`packages-after.log`, and `original-before-hash.log` / `original-after-hash.log`.
Tests used a separate application ID and did not clear the original app's data.
