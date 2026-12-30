# Material feedback and merge reliability checks

## Changes

- Use a Snackbar for activity feedback, including errors and failed external
  actions. Route feedback to the active tracked dialog. Keep a Toast fallback
  only when a context has no activity window.
- Show the selected theme description in settings. Long-press any theme button
  to show its description without changing the theme.
- Restore all base and feature splits for the preferred ABI when all ABI
  splits were excluded.
- Close every owned APK module even if another module throws during cleanup.
  Preserve the first failure and suppress later failures.

These changes do not claim a measured merge-speed improvement.

## Main build and focused checks

Commands from the repository root:

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug :app:assembleRelease --console=plain
& ./scripts/tests/android/run-input-regression.ps1 -SkipBuild -Serial emulator-5554
& ./scripts/tests/android/run-architecture-regression.ps1 -Serial emulator-5554
```

- Gradle exited 0. Debug and release assembly passed. Debug lint reported
  0 errors and 491 warnings. The final build includes the localized theme-label
  fix. Evidence: `build/session-material/build-final.log`,
  `build-final-status.log`, and `app/build/reports/lint-results-debug.xml`.
- Input tests exited 0 on API 37 x86_64 `emulator-5554`. Both APK and archive
  ownership checks passed, including bounded inputs, pipes, cancellation, and
  provider-close failures. Evidence:
  `build/input-regression/80bd519a3d714cd4af98f9cd48c589c5/`.
- Architecture fallback passed all 8 cases on the same emulator. Evidence:
  `build/architecture-regression/e83dd35e85844756ac6b613ed89919ee/ArchitectureFallbackTest.log`.
- `ApkModuleOwnershipTest` passed 372 host checks against the built app classes.
  JVM handle counts were 361 before and 356 after repeated load failures.
  Evidence: `build/session-material/ownership-built/test.log` and `status.log`.
  The host command is documented in the Android test README.
- The same ownership test failed against the original `ApkBundle` from `HEAD`
  with `bundle attempts every module close` (exit 1). Only that class was
  replaced for this negative control. Evidence:
  `build/session-material/ownership-baseline/test.log` and `status.log`.

## Installation limit

The existing emulator app uses a different signing certificate. An attempted
debug update failed with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. The test did not
uninstall the existing app or clear its data. UI verification uses a separate
temporary application ID, not an update to that installation.

## UI checks on the isolated copy

From `build/session-material/isolated-project`:

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -Serial emulator-5554 -TestMode UiFeedback
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -Serial emulator-5554 -TestMode MergeSmoke
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -Serial emulator-5554 -TestMode ErrorPresentation
```

The command exited 0 and reported `PASS UiFeedback checks`. It checked attached
Snackbar text in the activity, settings, and a tracked Material dialog; all
four theme long presses; the selected theme description; unchanged theme
selection; and finishing/destroyed owner guards. Evidence:
`build/session-material/ui-final-run.log`.

The staged application ID is `com.abdurazaaqmohammed.AntiSplit.uitest`. All
1,352 production source files matched the main project except the isolated
FileProvider authority. The namespace and Java classes were unchanged. Evidence:
`build/session-material/isolated-settingssheet-source-checks.log`. This checks
the UI code, not upgrading the differently signed installed app.

`MergeSmoke` and `ErrorPresentation` also exited 0. The smoke check verified
archive, selected file APK, and selected content APK paths, including resource
and native payloads. A valid archive saved after an invalid archive. Error
presentation checks passed. Evidence: `build/session-material/merge-smoke-device.log`,
`merge-smoke-command.log`, `error-final-device.log`, and `error-final-command.log`.

All four saved smoke outputs passed `apksigner verify --verbose` with v1/v2/v3
signatures and `zipalign -c -P 16 4` (each command exited 0). Evidence:
`build/session-material/output-check/verification.log`.

The temporary test app and instrumentation package were removed. The original
installed APK still has SHA-256
`3644f72f588018b1120faf2f76d6f3f7bf2ad2b4d4a760a8797d76dad1dafce8`.
Evidence: `build/session-material/cleanup.log`. No original app data was cleared.

Early PowerShell invocations also stopped on normal native-tool stderr output.
The final checks above completed successfully. Failed attempts are not counted
as passing evidence.
