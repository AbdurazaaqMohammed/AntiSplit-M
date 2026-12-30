# Picker and density regression checks

## Changes

- Prefer an exact `base.apk` filename in the split picker, even if a feature-like
  filename sorts first. Keep the previous heuristic when no exact name exists.
- Select numeric densities per archive directory. An exact base density must not
  remove another directory's only numeric-density split. Keep universal densities
  and the existing fallback rank order.
- Use Material settings dropdowns. Mark app icons as decorative. Show the active
  installed-app sort option and keep the search filter when sorting.

Directory grouping does not identify modules from manifests. Ambiguous root
filenames retain the existing classification. These changes do not claim a
measured merge-speed improvement or manual TalkBack verification.

## Build and negative control

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug :app:assembleRelease --console=plain
```

The command exited 0. Lint reported 0 errors and 490 warnings. Evidence:
`build/session-improvements/build-final.log` and `build-final.status`.

The updated density test failed against the original `DeviceSpecsUtil` from
`efc1f9c`, with `AssertionError: en/config.xxhdpi.apk`. Compilation exited 0 and
the test exited 1, as expected. This confirms that the test detects the dropped
nested density. Evidence: `build/session-improvements/density-negative/`.

The runner passed PowerShell syntax parsing. `git diff --check` exited 0.
Evidence: `build/session-improvements/runner-syntax.log` and
`diff-check.status`.

## Host and emulator checks

The host `DeviceSelectionTest` passed with a 24 MiB heap. It kept one input
traversal: 2,048 reads for 2,048 entries. Compilation and execution exited 0.
See `build/session-improvements/verification-commands.log:17–20` and
`DeviceSelectionTest-run.log`.

The isolated application ID was `com.abdurazaaqmohammed.AntiSplit.uitest`.
From `build/session-material/isolated-project`, these commands each exited 0:

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -Serial emulator-5554 -TestMode PickerAccessibility
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -Serial emulator-5554 -TestMode DensitySelection
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -Serial emulator-5554 -TestMode MergeSmoke
```

Each mode produced its required PASS marker. Logs are under
`build/session-improvements/`, named `<mode>-runner.log`,
`<mode>-device-test.log`, and `<mode>-instrumentation-command.log`.
The density output retained the nested split's resource marker. The smoke test
covered archive, selected file APK, and selected content APK inputs, plus a valid
archive after a broken archive. These checks used API 37 on `emulator-5554`.

All five retained outputs passed SDK signature verification and 16 KiB alignment
checks. Each command exited 0. See `output-check/commands-exits.log` in the same
evidence folder. This does not establish correctness for every third-party APK.

The outer wrapper exited 1 because it tried to read missing empty cleanup logs.
This was not a test failure. A later package listing exited 0 and confirmed all
three temporary packages absent; see `cleanup-final.log`. The original app's
APK path and SHA-256 stayed unchanged; see `original-before.log` and
`original-after.log`. Tests did not target or clear the original app's data.
