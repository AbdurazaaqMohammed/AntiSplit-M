# Android merge regression checks

Run these commands from the repository root in PowerShell:

```powershell
& ./scripts/tests/android/run-input-regression.ps1
& ./scripts/tests/android/run-writer-regression.ps1 -SkipBuild
& ./scripts/tests/android/run-resource-regression.ps1 -SkipBuild
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild
```

These scripts use `emulator-5554` by default. Set `-Serial` or `-Sdk` if needed.
They require a JDK, SDK platform 36, and build-tools 36.0.0. `-SkipBuild` uses
the existing debug APK and its compiled Java classes. Run a build first after
production-code changes.

If you have a release build installed, use a separate debug package. These
commands leave the original app and its data alone:

```powershell
& ./gradlew.bat -PisolatedDebug :app:assembleDebug
& ./scripts/tests/android/run-merge-regression.ps1 -IsolatedDebug -SkipBuild -TestMode MergeSmoke
& ./scripts/tests/android/run-merge-regression.ps1 -IsolatedDebug -SkipBuild -TestMode PickerAccessibility
& ./scripts/tests/android/run-merge-regression.ps1 -IsolatedDebug -SkipBuild -TestMode UiFeedback
& ./scripts/tests/android/run-merge-regression.ps1 -IsolatedDebug -SkipBuild -TestMode StorageDenied
& ./scripts/tests/android/run-merge-regression.ps1 -IsolatedDebug -SkipBuild -TestMode VersionValidation
```

The debug package ends in `.regression`. Both builds use the same APK output
path. The runner checks the package ID before installation. Omit `-SkipBuild`
to rebuild for the selected mode. The debug app stays installed after the run.

`MergeSmoke` also checks progress across a failed archive and the next valid
archive. It checks that `base.apk` uses the manifest package name even when
a provider supplies the base last. It uses a temporary folder in Downloads to
check manual split choices, a custom suffix, and saving beside the archive. It
compares the same signed APK asset at compression levels 0 and 9. It also
simulates a pending theme change during a merge without changing device settings.
`PickerAccessibility` filters a 13-split
list, checks a match, tests an empty search result, and clears the search.
It checks the final exclusions as well as the visible count and presets.

Run the bundle ownership and shared XML regression on the host after building:

```powershell
$classes = 'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
$android = "$env:LOCALAPPDATA/Android/Sdk/platforms/android-28/android.jar"
$out = 'build/bundle-write-test'
New-Item -ItemType Directory -Force $out | Out-Null
javac -encoding UTF-8 -cp "$classes;$android" -d $out scripts/tests/BundleWriteTest.java
java -Xmx24m -cp "$out;$classes;$android" BundleWriteTest
```

## Picker accessibility and base selection

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -TestMode PickerAccessibility
```

This focused mode checks the Material settings dropdown classes, decorative app
icons, and the active sort option. It checks sort changes with matching and empty
search results. Synthetic split names check that an exact `base.apk` leaf takes
priority over a feature-like name. Nested paths, case differences, legacy
fallback, checkbox states, headers, and confirmation enablement are included.
These are programmatic checks, not a manual TalkBack test. No archive fixtures
are generated for this mode.

Density selection keeps an exact match or the existing numeric fallback in each
archive directory. Slash and backslash separators share the same directory key.
Universal densities stay included. Root files share one group; this does not
infer module identities from ambiguous filenames. `DeviceSelectionTest` checks
these rules in both input orders and requires one traversal of 2,048 entries.
The `DensitySelection` mode also merges a nested numeric-density split and
checks its resource marker in the output.

## Material feedback and ABI fallback

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -TestMode UiFeedback
& ./scripts/tests/android/run-architecture-regression.ps1
```

The `UiFeedback` mode checks attached Snackbar text in the activity, settings,
and a tracked Material dialog. It checks the selected theme description and
long-press help for all four themes without changing the selection. It then
checks the switches, suffix, save and compression choices, and About licenses.
It changes the theme and language through Settings and checks the background,
locale, and layout direction after activity recreation. It also checks that
finished or destroyed owners do not access a window. The merge
runner installs the debug APK. Its signer must match the installed app. Do not
uninstall an existing app or clear its data to bypass a signer mismatch.

The architecture runner does not install an app or change preferences. It uses
`app_process` to check that ABI fallback restores base and feature splits for
the preferred ABI. It also checks aliases, nested paths, duplicate exclusions,
unchanged selections, and input-list ownership. Reports are under
`build/architecture-regression/<GUID>/`.

## Input ownership

The input script runs standalone tests with `app_process`. It generates its own
ZIP fixtures. It checks whole-file descriptors, provider-descriptor closure and
reuse, bounded prefixes, offset slices, one-shot pipes, malformed inputs,
cancellation, repeated close, and cleanup after partial selection or close errors.
Reports are under `build/input-regression/<GUID>/`. Each run uses a unique
`/data/local/tmp/antisplit-input-<GUID>/` device folder.

Selected APKs use direct access only for whole, seekable files. Pipes and bounded
asset slices use a private cache copy. The module owns that copy until it closes.
Direct access does not create a snapshot: a provider can change its file during
the merge. The app does not resolve content URIs to unrestricted filesystem paths.
These tests do not establish behavior for every third-party provider or prompt
cancellation while a provider blocks inside an open or read call.

## App integration

The merge script installs the debug app and a temporary instrumentation APK.
It generates code-free base/config APKs locally, with a compressed synthetic
native-library payload. The payload is not executable native code.
It also generates resource tables with shared strings and distinct locale
markers. Android resolves the output names and values in default, English,
and French configurations, including fallback from German to default.
It runs signed archive merges,
continues past invalid archives, checks output-name collisions and long Unicode
suffixes, and merges standalone APKs through file and FileProvider URIs.
It compares non-signature output payloads between the archive and standalone
paths. The FileProvider check forbids cache copies when opening whole inputs.
It restores the storage app-op and removes its instrumentation APK afterward.

## Writer conversion

The writer script runs `NativeStoreTest` and `ArchiveWriteTest` on Android with
`app_process`. It needs API 26 or later because the test harness uses
`java.nio.file.Files`; this is not a new app runtime requirement.
It checks native-library conversion, 16 KiB alignment, data-descriptor policies,
CRC and size errors, malformed and truncated DEFLATE data, cancellation,
cleanup, unchanged raw copies, and byte/stream writer fallback behavior.
It compares a deflated asset at Default, 0 and 9, then checks that recompression
rejects a bad CRC or an incorrect uncompressed size.
It also converts a 48 MiB payload. Host execution with a 24 MiB heap establishes
bounded-memory behavior; the Android runner does not impose that heap limit.
Reports are under `build/writer-regression/<GUID>/`.

The script writes `build/merge-integration/device-test.log`. Its output names
the private device folder that contains the fixtures and merged APKs. User
preferences can be written when the Activity pauses. See the preference
preservation limit below. The debug app remains installed.

## Verified performance-change state

The input tests and app integration checks passed on API 31 x86_64
`emulator-5554`. Evidence:

- `build/input-regression/8cf6cec55f00449182eeeb51bd572289/`: both input tests passed.
- `build/merge-integration/device-test.log`: all merge/save integration checks passed.
- `build/performance-output-check/verification.log`: archive, file-URI, and
  content-URI outputs passed `apksigner verify --verbose` with v1/v2/v3 signatures.
  The same outputs passed `zipalign -c -P 16 4`.
- `build/performance-host-results.log`: ten focused Java regression programs
  passed with a 24 MiB heap, including the 96 MiB streaming test.
- `build/performance-build.log`: `:app:assembleDebug` passed.
- `build/performance-release-check.log`: `:app:lintDebug :app:assembleRelease`
  passed. Lint reported 0 errors and 491 warnings.

These generated fixtures do not establish correctness for every APK, physical
ARM-device performance, API 19 runtime behavior, or end-to-end merge speed.

### Native-library conversion follow-up

The native-library change passed these additional checks:

- `build/writer-regression/d3aabe20c1414d6ab0291654cd3317ad/`: 121 native
  conversion checks and the existing archive writer checks passed on Android.
- `build/native-final-host.log`: native conversion, archive writing, and DEX
  merging checks passed with a 24 MiB heap.
- `build/merge-integration/device-test.log`: signed merges passed with the
  compressed native-library fixture. Fixture payload bytes and STORED output
  methods were checked for every merged APK.
- `build/native-output-check/verification.log`: three outputs passed v1/v2/v3
  signature verification. They also passed `zipalign -c -P 16 4`.
- `build/native-build.log`: debug assembly passed.
- `build/native-release-check.log`: debug lint and release assembly passed.
  Lint reported 0 errors and 491 warnings.

The file writer rejects malformed direct conversions but can leave a partial
destination on failure. It closes the output and removes its temporary file;
it does not provide atomic output publication. ZIP64-sized native entries and
custom transforming source wrappers retain the existing buffered path.

## Resource-pool regression

The resource script runs string-pool merging, string encoding, compact offsets,
sparse lookup, and XML ID checks through `app_process`. Reports are under
`build/resource-regression/<GUID>/`. It checks plain-string deduplication across
reference counts and encodings without changing styled-string or type-pool
matching. The integration fixture generator also requires SDK platform 28
for host execution, in addition to platform 36 for Android test compilation.

### Serialization-buffer follow-up

- `build/serialization-host-results.log`: 42 serialization cases passed with a
  24 MiB heap, including 96 MiB synthetic entries, shared-output ownership,
  failures and deflater disposal. Native conversion, archive writing, and
  resource reading also passed. The serializer test uses host reflection and
  requires `--add-opens java.base/java.io=ALL-UNNAMED` and
  `--add-opens java.base/java.util.zip=ALL-UNNAMED` on recent JDKs.
- `build/writer-regression/2eaf71a744cd4675bd04adbd0cf3d737/`: Android native
  conversion and archive writer checks passed after the shared-writer change.
- `build/merge-integration/device-test.log`: signed archive/file/content merges
  passed. `build/serialization-output-check/verification.log` records successful
  v1/v2/v3 verification. These outputs also passed `zipalign -c -P 16 4`.
- `build/serialization-build.log` and `build/serialization-release-check.log`:
  debug assembly, debug lint, and release assembly passed. Lint reported
  0 errors and 491 warnings.

### Plain-string merge follow-up

- `build/string-host-results.log`: 5,941 string-pool checks and the string
  encoding, compact-offset, sparse-lookup, and XML-ID checks passed with a
  24 MiB heap. The pool checks include nonzero index remapping, repeated merges,
  source preservation, style/null boundaries, and unchanged lookup preference.
- `build/resource-regression/de547fb471dc4bb7bd5bf764cf8e450b/`: the same
  resource regression programs passed on Android.
- `build/merge-integration/device-test.log`: signed archive/file/content merges
  passed. Android resolved shared strings and distinct default/en/fr markers.
- `build/string-output-check/verification.log`: archive and standalone outputs
  passed v1/v2/v3 signature verification and `zipalign -c -P 16 4`.
- `build/string-build.log` and `build/string-release-check.log`: debug assembly,
  debug lint, and release assembly passed. Lint reported 0 errors and 491 warnings.

The change does not alter styled-string matching. Styled SpecString copying
retains its existing null-style limitation; the focused test records it.

## Configuration and sparse-merge checks

The resource runner also runs `ConfigMergeTest` and `SparseMergeTest`.
The configuration test compares the optimized merge with the original loop,
including duplicate qualifiers, raw configuration fallback, mutable configs,
cache lifetime, source preservation, and serialized reloads.

The sparse test compares against the original insertion loop. It checks
interleaved and overlapping IDs, null entries, malformed ordering fallback,
destination identity, source ownership, pool references, complex values, and
compact-offset overflow. The app integration fixture also merges even and odd
sparse IDs. Android resolves all eight names and values from the signed outputs
in each tested locale.

### Recorded configuration and sparse results

- `build/session-performance/debug-build.log`: debug assembly passed, exit 0.
- `build/session-performance/host-final/status.log`: seven Java 8 regression
  programs passed with a 24 MiB heap. Configuration checks: 409; sparse checks:
  1,036. Individual logs are in the same directory.
- `build/resource-regression/d0bbdb4898474ae696e2d5788fe1577e/`: all seven
  resource programs passed on API 31 x86_64 `emulator-5554`.
- `build/session-performance/merge-regression.log`: signed archive, file-URI,
  and content-URI merge/save checks passed, including Android sparse-resource
  resolution and continued processing after invalid archives.
- `build/session-performance/merged-output-check/verification.log`: five
  retained outputs passed ZIP CRC checks, v1/v2/v3 signature verification, and
  `zipalign -c -P 16 4`. All five had identical SHA-256 hashes.
- `build/session-performance/lint-release.log` and `lint-release.status`:
  debug lint and release assembly passed, exit 0. Lint reported 0 errors and
  491 warnings.
- `build/session-performance/device-final-state.log`: the installed debug APK
  hash matches the candidate. The temporary integration package is absent.
  The storage app-op is `default`.

These generated fixtures do not cover every APK, physical ARM performance,
or API 19 runtime behavior. The sparse fast path uses temporary arrays with
memory proportional to the input entry counts. Unsorted or duplicate IDs keep
the original insertion path. Merge failures do not promise rollback.

## Save lifecycle and archive ownership

The merge runner also checks save recovery across Activity recreation. It blocks
the shared worker with a latch to test queued writes without timing large files.
It checks picker success and cancellation, operation identity, ignored picker
results during a write, queued saves, and a failed save followed by a valid save.
The replacement Activity must show the failure and save each queued APK once.
These checks cover configuration recreation, not recovery after process death.

The input runner injects a provider-close failure after opening an archive. It
checks direct and copied inputs, descriptor closure, cache cleanup, and original
exception preservation. This fixture uses framework reflection under
`app_process`; it is not app runtime code.

Run the separate module-ownership host check after building the app:

```powershell
$classes = 'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
$android = "$env:LOCALAPPDATA/Android/Sdk/platforms/android-36/android.jar"
$out = 'build/module-ownership-test'
New-Item -ItemType Directory -Force $out | Out-Null
javac -encoding UTF-8 -cp "$classes;$android" -d $out scripts/tests/ApkModuleOwnershipTest.java
java -cp "$out;$classes;$android" ApkModuleOwnershipTest
```

This host-only test requires JDK 9 or later. It checks successful module
ownership, repeated framework-setup failures, and suppressed cleanup errors.
On Windows it counts JVM handles; on other supported hosts it counts open file
descriptors. The small tolerance allows unrelated runtime handle changes.

### Recorded reliability results

- `build/session-reliability/weak-owner-build.log`: debug assembly, debug lint,
  and release assembly passed. Lint reported 0 errors and 491 warnings.
- `build/session-reliability/weak-owner-merge.log`: all merge/save and Activity
  recreation checks passed on API 31 x86_64 `emulator-5554`.

- `build/session-reliability/input-fixture-fixed.log`: input checks passed,
  including both provider-close failure paths and cleanup suppression.
- `build/session-reliability/host-final/test.log`: 356 module-ownership checks
  passed. JVM handle counts were 355 before and 358 after the failure loop.
- `build/session-reliability/output-check/status.log`: seven archive, standalone,
  picker, and queued-save outputs passed signature verification and
  `zipalign -c -P 16 4`. All seven had the same SHA-256 hash.

The integration runner restored the storage app-op to `default` and removed its
temporary instrumentation package. The debug app remains installed.

## Incoming file validation

The merge runner rejects malformed stream extras and null ClipData URIs before
starting a merge. It checks that rejected shares do not change existing results.
It also merges duplicate URI selections from shares and the document picker.
Each distinct URI must appear once, in input order.

A temporary test provider rejects metadata and file access. The runner checks
that this input reports an error without discarding the next valid archive.
The provider is part of the temporary instrumentation APK, not the app.

- `build/session-reliability/incoming-build.log`: debug assembly, debug lint,
  and release assembly passed. Lint reported 0 errors and 491 warnings.
- `build/session-reliability/incoming-merge.log`: all input, merge/save, and
  recreation checks passed on API 31 x86_64 `emulator-5554`.

## Device language selection

Device presets use the primary system language, not the app's interface language.
The merge runner applies a different interface locale through the real locale
helper. It checks split selection and restores the process locale afterward.
It does not change system settings or saved preferences.

- `build/session-reliability/locale-build.log`: debug assembly, debug lint,
  and release assembly passed. Lint reported 0 errors and 491 warnings.
- `build/session-reliability/locale-merge.log`: locale acquisition and all
  merge/save integration checks passed on API 31 x86_64 `emulator-5554`.
- `build/session-reliability/locale-host/test.log`: existing ABI, density,
  language matching, and 2,048-split traversal checks passed.

The API 19–23 locale acquisition branch has not been tested on a device.

## Retained cache outputs and warning cancellation

Startup cleanup preserves folders used by retained results, the active save,
and queued saves. The integration test ages an unsaved result and an orphan
folder by 25 hours. After Activity recreation, the result must survive and the
orphan must be removed. Android can still evict files from the app cache.

The warning-dialog test interrupts a dedicated confirmation worker after the
dialog appears and before its queued show callback runs. Both paths must end
without leaving a new window attached. It does not run integrity detection or
change protection behavior. Window checks use test-only framework reflection.

- `build/session-reliability/cleanup-build.log`: debug assembly, debug lint,
  and release assembly passed. Lint reported 0 errors and 491 warnings.
- `build/session-reliability/cleanup-merge.log`: all integration checks passed
  on API 31 x86_64 `emulator-5554`, including both cleanup and warning cases.
- `build/session-reliability/cleanup-host/test.log`: result ownership checks
  passed, including defensive snapshot identity, order, and isolation.

## Save retries, cancellation status, and installer launches

Save failures belong to individual results. A successful retry clears only that
result's failure. Cancelling a retry keeps the failure. A separate merge error
still takes priority. The runner checks these cases across Activity recreation.

Cancellation-status checks invoke the merge callbacks and the Cancel button.
They cover failures with and without output, plus cancellation without a failure.
They do not establish cancellation of a provider blocked inside a read call.

The runner also installs a locally generated, code-free split app and merges it
through the installed-app path. It refuses to replace an existing fixture
package. It removes the fixture after the run. `-FixtureSetupOnly` checks fixture
installation and cleanup without running instrumentation.

Installer-launch tests inject success, missing-handler, and permission-denial
outcomes through a context wrapper. They do not open the real installer.

- `build/session-reliability/retry-build.log`: debug assembly, debug lint, and
  release assembly passed. Lint reported 0 errors and 491 warnings.
- `build/session-reliability/retry-merge.log`: all integration checks passed on
  API 31 x86_64 `emulator-5554`, including installed-app merging and save retries.
- `build/merge-integration/fixture-install.log` and `fixture-cleanup.log`:
  fixture installation and removal succeeded.

The installed debug APK matched the candidate SHA-256 hash. The storage app-op
was restored to `default`. Both temporary test packages were absent after the run.

## Conservative device presets

Device presets keep unrecognized split names. They filter only whole recognized
configuration qualifiers after standard base, config, or split prefixes. Feature
names that contain language, density, or ABI words are not configuration evidence.
Per-feature configuration names that do not match these forms remain included.
This favors complete output over smaller output when a filename is ambiguous.

`DeviceSelectionTest` checks unknown names, feature names, recognized qualifiers,
archive order, fallbacks, and a single traversal of 2,048 names. The integration
runner also generates a separate feature archive with a unique resource marker.

- `build/session-reliability/feature-build.log`: debug and release assembly and
  debug lint passed. Lint reported 0 errors and 491 warnings.
- `build/session-reliability/feature-host/java.log` and
  `feature-device/test.log`: selection checks passed on the host and Android.
- `build/session-reliability/feature-fixture-fixed-merge.log`: all integration
  checks passed on API 31 `emulator-5554`. Android resolved the feature marker
  after automatic selection and merging.

The first feature fixture had an empty resource name. Resource dumps identified
the fixture error. The corrected fixture sets the value before the entry name.
Diagnosis artifacts are under `build/session-reliability/feature-diagnosis/`.

## Offline update parsing

After building the debug APK, run:

```powershell
& ./scripts/tests/android/run-update-regression.ps1
```

The runner uses `app_process` on `emulator-5554`. It does not install an app,
contact GitHub, or download updates. Fixtures cover JSON layout and escapes,
release-local changelogs, existing asset eligibility, numeric version comparison,
and response limits. Responses may contain at most 4,194,304 UTF-8 bytes.
Eight consecutive zero-byte reads fail instead of looping without progress.

- `build/session-reliability/update-fixed-build.log`: debug and release assembly
  and debug lint passed.
- `build/session-reliability/update-fixed-device.log`: all 49 offline checks
  passed on API 31 x86_64 `emulator-5554`.

The first device run exposed a newline-formatting error. The fix escapes each
line separately, then inserts line breaks. These checks do not establish live
GitHub availability or DownloadManager behavior.

## Queued merge cancellation

The integration runner blocks the shared executor, submits a real merge, and
cancels it before its worker starts. It checks that no output or result appears.
It then runs a valid merge on the same executor and checks the saved payload.
This does not test cancellation while a provider blocks inside a read call.

`build/session-reliability/queued-cancel-merge.log` records a passing run on
API 31 x86_64 `emulator-5554`, including the recovery merge.

## Storage settings fallback

`StorageDenied` requires Android 11 or later. The runner disables all-files
access for the test package and restores the previous mode afterward. An
activity monitor intercepts the permission screen and returns a cancellation.
Both the dropdown and the saved choice must stay on **Ask each time**.

Storage-settings launch checks inject missing handlers and permission denials.
They do not open settings screens. A denied primary launch is not retried through
another action. A missing primary handler may use the generic settings screen.
If neither launch succeeds, the app treats the permission request as denied.

Separate preferences fixtures check legacy output paths. An existing regular
file selects “Ask where to save” without changing the stored path. Existing and
missing directories keep the configured save mode. Tests use isolated preference
files and remove only their own fixtures.

The test launch clears only the target app's task. This prevents a save picker
left by an interrupted run from blocking `startActivitySync` before tests start.
Thread-dump evidence for that harness failure is under
`build/session-reliability/storage-hang-diagnosis/`. No production task-launch
behavior changed.

- `build/session-reliability/storage-api-build.log`: debug and release assembly
  and debug lint passed. Lint reported 0 errors and 491 warnings.
- `build/session-reliability/bounded-storage-merge.log`: all merge, save, storage,
  and cancellation checks passed on API 31 x86_64 `emulator-5554`.
- `build/session-reliability/storage-output-check/verification.log`: archive,
  feature, installed-app, and picker outputs passed ZIP CRC checks, signature
  verification, and `zipalign -c -P 16 4`.

The runner limits instrumentation to 300 seconds by default. Set
`-InstrumentationTimeoutSeconds` to change that limit. On timeout it records
bounded diagnostics, stops only the target app, and runs fixture cleanup.
The PASS marker is still required; an adb exit code of zero is not enough.

`build/session-reliability/forced-timeout-fixed-merge.log` records an intentional
one-second timeout with exit 1. The expected timeout message survived an empty
PID response. Cleanup restored the storage app-op to `default` and removed both
temporary test packages. The normal passing run is recorded separately in
`bounded-storage-merge.log`.

## Completed-worker cancellation

The integration test also holds UI delivery until a real merge worker returns.
It cancels before the queued output callback runs. The undelivered APK must be
removed without changing an earlier unsaved result. A subsequent merge must
still save correctly. Bounded latches control this ordering; no large fixture
or timing-only delay is used.

## Preference preservation limit

Earlier interrupted runs could persist temporary test settings. No preference
snapshot from before this session was found. Do not infer the original values
from defaults or from a later successful run. Preference preservation protects
the state captured for a new run; it cannot recover the unknown earlier state.

The runner stops the target before taking a byte-exact snapshot of
`shared_prefs/set.xml` and `shared_prefs/set.xml.bak`. It records file absence
separately. Backups remain in a unique folder under
`build/merge-integration/preference-backups/`. Do not publish these files: they
can contain local paths and user settings.

After success, failure, or timeout, the runner stops the target and restores
the captured bytes and file absence. It verifies the result before reporting
cleanup success. A failed or incomplete snapshot prevents instrumentation.
A failed restore keeps the backup and reports an error. The runner does not
restart the app after restoration.

Preference transfers use `adb shell -T` and binary streams. Shell-v2 exit codes
distinguish confirmed absence from read failure. The transport was checked with
remote exit codes 0, 3, and 4, and a binary round trip containing NUL and `FF`.
These checks do not recover settings from before a backup was taken.

### Recorded preservation checks

- `build/session-reliability/preference-normal-merge.log`: all integration
  checks passed, including completed-worker cancellation and recovery.
- `build/session-reliability/preference-timeout-merge.log`: an intentional
  one-second timeout returned exit 1 and ran preference restoration.
- Both runs restored the same 776-byte `set.xml` snapshot and kept
  `set.xml.bak` absent. Each run's `restore.log` records the verified hash.
  The storage app-op returned to `default`; temporary test packages were removed.

These checks ran on API 31 x86_64 `emulator-5554`. They establish restoration
of the captured starting state, not the unknown pre-session settings.

## External actions

External-action fixtures inject missing link handlers, permission denials, and
rejected update requests. They check one failure notification and preserve the
single-launch policy. They do not open a browser or start a download.

The enqueue checks cover positive, zero, and negative download IDs, unavailable
service state, and invalid request URLs. Only a positive ID replaces the pending
download ID. These checks do not establish live DownloadManager behavior.

- `build/session-reliability/external-actions-build.log`: debug and release
  assembly and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/external-actions-merge.log`: all integration checks
  passed on API 31 x86_64 `emulator-5554`, including injected external failures.
- `build/session-reliability/external-actions-parser.log`: all 49 offline parser
  checks passed. The integration runner verified preference restoration.

## Retained update completion

Update requests awaiting storage permission retain only their version and URL,
not an Activity callback. Download tracking survives Activity recreation. Resume
and completion broadcasts use the same status-query path. Only a resumed owner
receives completion, and tracking is consumed before the installer is called.

Offline fixtures use queued executors, fake status readers, and fake completion
listeners. They cover detached owners, duplicate triggers, stale query results,
query failures, and completion arriving while a pending query is in flight.
The permission-request fixture also recreates the real Activity.

These checks do not download or install an update. Tracking does not survive
process death. Live DownloadManager and legacy-device permission behavior remain
outside these fixtures.

- `build/session-reliability/update-lifecycle-build.log`: debug and release
  assembly and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/update-lifecycle-merge.log`: all integration checks
  passed on API 31 x86_64 `emulator-5554`, including retained permission data and
  coalesced completion triggers. Preferences were restored exactly.
- `build/session-reliability/update-lifecycle-parser.log`: all 49 offline parser
  checks passed.

## Download completion broadcasts

On API 33 and later, the download receiver allows delivery from DownloadProvider,
which can run outside the system UID. A broadcast is only a query trigger: its ID
must match the tracked download, and DownloadManager must confirm completion.

The receiver fixture invokes the real callback with fake status queries. Missing,
zero, and unrelated IDs must do nothing. A matching pending download must not
install. Completion is delivered once, and replay must do nothing.

API 31 exercises callback validation, not API 33 registration or cross-UID
delivery. The newer-platform behavior is supported by Android broadcast guidance
and Android 13 DownloadProvider source; it still needs an API 33+ runtime check.

Sources: [Android broadcast guidance](https://developer.android.com/develop/background-work/background-tasks/broadcasts)
and the [Android 13 DownloadProvider manifest](https://android.googlesource.com/platform/packages/providers/DownloadProvider/+/android-13.0.0_r1/AndroidManifest.xml).

- `build/session-reliability/receiver-build.log`: debug and release assembly and
  debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/receiver-merge.log`: all integration checks passed
  on API 31 `emulator-5554`, including receiver ID and status-query validation.
  Preference bytes and backup-file absence were restored exactly.

## Merged fixture installation

`build/session-reliability/merged-install-check/commands.log` records installation
of a locally generated merged feature APK on API 31 `emulator-5554`. Signature
and alignment checks passed. Android installed one `base.apk`, with
`splits=[base]` and version 1.0. The feature resource marker remained present.
The test refused to replace an existing fixture package and removed its own
installation afterward. It did not launch the app or its synthetic native marker.

This establishes installability for the generated code-free sample, not for
every merged app or device.

## Archive entry boundaries

Extraction takes one exclusion-list snapshot per call. It uses exact,
case-sensitive full paths and does not change the caller's list. The host test
checks 2,048 excluded entries without repeated searches of the original list.
See [exclusion lookup checks](EXCLUSION_LOOKUP_RESULTS.md) for commands and
recorded results. Lookup counts do not measure end-to-end merge speed.

`SplitArchiveTest` accepts exactly 2,048 APK entries and rejects 2,049. Non-APK
entries do not count toward the limit. Generated duplicate-name ZIPs must fail
before extraction. Repeated failure checks also remove their own fixtures;
rename and deletion alone do not establish descriptor counts.

`build/session-reliability/archive-boundaries-host/java.log` records all 14
host checks passing with a 24 MiB heap, including 96 MiB streaming.

`build/session-reliability/archive-boundaries-device/device.log` records the
first 13 checks passing on API 31 `emulator-5554`. The Android run then stopped
at the heap-limit assertion: `app_process` did not establish the requested
24 MiB limit. The 96 MiB low-heap streaming claim is host-only. The assertion
was not relaxed, and no production code changed.

## Error presentation ownership

The reporter keeps at most one visible error dialog. Repeated merge, save, and
out-of-memory reports keep the first dialog's contents and actions. Inline
diagnostics still update. After dismissal, a new failure can open another dialog.
This limits simultaneous windows; it does not suppress all later batch reports.

The focused checks cover queued and visible bursts, mixed report types, dismissal
recovery, and reporter-owned cleanup. `clearError()` affects inline text only.
`clear()` also invalidates queued presentations and dismisses the owned dialog.
Activity destruction disposes that dialog after capturing retained diagnostics.
The tests simulate disposal; they do not exercise real Activity recreation for
this ownership change.

Clearing an error invalidates queued error dialogs, text notifications, and
out-of-memory messages. Clearing only inline text does not cancel unrelated
dialogs. The fixtures use a separate reporter and test text fields so that
existing merge diagnostics remain unchanged.

Issue-launch fixtures inject missing handlers and permission denial. They check
the existing copy-report fallback without opening a browser or using the clipboard.

Run only these presentation checks with:

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -TestMode ErrorPresentation
```

This mode requires `PASS error presentation checks`. It does not claim that the
merge suite ran. The normal mode still requires its full-suite PASS marker.
Both modes retain preference backup, restoration, and the instrumentation timeout.

- `build/session-reliability/error-presentation-build.log`: debug and release
  assembly and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/error-presentation-focused.log`: focused checks
  passed on API 31 `emulator-5554`. Preference bytes and backup-file absence
  were restored exactly; temporary test packages were removed.

The preceding full run reached the 300-second deadline before these checks ran.
Its logs are under `build/session-reliability/error-presentation-timeout/`.
It is not counted as a passing full run. The focused run verifies presentation
invalidation and issue-launch fallback only.

## Save-path host checks

`build/session-reliability/save-path-host/FileNamesTest.log` records 7,502
filename checks passing. `OutputFolderTest.log` in the same folder records
absolute-path parsing and existing, missing, and blocked destination checks.
Both programs ran with a 24 MiB heap. These host checks do not establish
third-party document-provider behavior.

## Source-first document saves

URI saves open the cached source before opening a destination in truncating mode.
This prevents an unavailable source from damaging an existing destination before
copying begins. The source stays open until the destination closes. Success is
recorded only after both streams close.

This is not a transactional document-provider write. A later write or close
failure can leave changed destination bytes. Keep the original source available
for another save attempt.

Run the focused checks with:

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -TestMode UriSave
```

- `build/session-reliability/uri-save-build.log`: debug and release assembly
  and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/uri-save-fixed-focused.log`: missing-source,
  readable-source, and destination-close-failure checks passed on API 31
  `emulator-5554`. Preferences were restored exactly and test packages removed.

The first readable-source control exposed a fake-provider stream error. Its
diagnostic is in `build/session-reliability/uri-save-byte-diagnosis.log`. The
corrected fixture uses the framework's whole-file stream for `UNKNOWN_LENGTH`.

## Universal-density splits

Device selection keeps recognized `nodpi` and `anydpi` splits for every screen
density. These splits do not replace numeric-density selection. When no exact
numeric density exists, the existing numeric fallback and tied modules remain.

The host regression checks exact matches, fallback, universal-only inputs, and
archive order. A separate generated archive checks resource retention through
the merge path. Filename selection cannot establish the contents of every split.

- `build/session-reliability/universal-density/baseline.log`: the original
  classifier dropped both universal splits with an exact numeric match.
- `build/session-reliability/universal-density/host/test.log`: host selection
  checks passed, including numeric fallbacks and the 2,048-read check.
- `build/session-reliability/universal-density/build.log`: debug and release
  assembly and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/universal-density/device.log`: focused selection
  and merged-resource checks passed on API 31 `emulator-5554`. Preferences were
  restored exactly; temporary test packages were removed.

## Core merge smoke test

Run the short merge check after building the debug APK:

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -TestMode MergeSmoke
```

It checks archive merging, continued processing after a malformed archive,
selected file APKs, and FileProvider APKs. All four outputs must preserve the
fixture payload and resolve its resources. This mode requires
`PASS core merge smoke checks`; it does not run the full lifecycle suite.

`build/session-reliability/merge-smoke-device.log` records a passing run on
API 31 `emulator-5554`. All four outputs passed ZIP CRC, signature, and
`zipalign -c -P 16 4` checks and had identical SHA-256 hashes. Output evidence is
in `build/session-reliability/merge-smoke-output-check/verification.log`.
Preference bytes and backup-file absence were restored exactly.

## Clean-build provenance and legacy packaging

`build/session-reliability/clean-provenance-build.log` records a clean debug and
release build plus debug lint: 0 errors and 491 warnings. The regenerated merger
reports reference this checkout. Both packaged manifests use
`androidx.multidex.MultiDexApplication`. SDK `dexdump` confirms that the bootstrap,
`MultiDex`, and its API-19 implementation are defined in primary `classes.dex`.
The debug APK contains three DEX files; the release APK contains two.

Artifact commands, manifests, hashes, and dumps are under
`build/session-reliability/clean-provenance-artifacts/`. This confirms packaging,
not execution on API 19 or 20. A legacy-device cold launch is still required.

`build/session-reliability/clean-provenance-smoke.log` records the rebuilt debug
APK passing the core merge smoke check on API 31 `emulator-5554`. All four outputs
passed CRC, signature, and 16 KiB alignment checks and had identical hashes. See
`build/session-reliability/clean-smoke-output-check/verification.log`.

## Truncated archive checks

`build/session-reliability/truncated-archive-host/java.log` records all 16
archive checks passing on the host with a 24 MiB heap. The new fixtures reject
a truncated end record and an invalid compressed payload. Failed extraction
removes the partial module but preserves an earlier completed module.
Extraction is not transactional. These new cases have not run on Android.

## Split version compatibility

Strict validation compares both `versionCode` and `versionCodeMajor`. A missing
major component means zero. The major component is read by Android attribute ID,
not by an unnamespaced attribute name. Decimal and hexadecimal integer encodings
are supported. Force still permits version mismatches; duplicate split identities
remain invalid even with Force enabled.

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -TestMode VersionValidation
```

- `build/session-reliability/version-validation-build.log`: debug and release
  assembly and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/version-validation-device.log`: eleven validator
  cases and rejection of a generated mixed-major archive passed on API 31
  `emulator-5554`. No output was published for the rejected archive.

Preferences were restored exactly and temporary test packages were removed.
These fixtures do not establish API 19 runtime behavior.

### Low-version integer encoding

The app's strict comparison reads both decimal and hexadecimal `versionCode`
values by Android attribute ID. An absent value stays distinct from explicit
zero. This does not change the vendored manifest getter or Force behavior.

The generated fixtures assert their compiled attribute types and values before
validation. The unchanged-build failure is recorded in
`build/session-reliability/low-hex-baseline.log`: unequal HEX values were accepted.

- `build/session-reliability/low-hex-build.log`: debug and release assembly and
  debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/low-hex-fixed-device.log`: all eighteen validator
  cases and the mixed-major archive check passed on API 31 `emulator-5554`.
  This includes equivalent DEC/HEX values, absent values, zero, and Force.

Preference bytes and backup-file absence were restored exactly. Storage access
returned to `default`, and temporary test packages were removed.

## External-storage document paths

External-storage document IDs separate the volume and relative path at the first
colon. Colons inside folder names remain part of the path. Missing volume or
path components are rejected instead of selecting a different folder.

The document-path fixture creates its own sibling folders named `Trips` and
`Trips:2026`. It checks URI resolution and the preferred output directory, plus
ordinary and malformed document-ID controls. It removes only files and folders
created for that run. It does not open the source through a provider.

On the tested API 31 shared-storage filesystem, regular-file creation below a
colon-named folder fails with `EPERM`, including through adb shell. The colon
case therefore uses a directory-only synthetic source path. It establishes
parser and parent-directory behavior, not selectable colon-path archive support.
The ordinary-path control uses a regular file.

- `build/session-reliability/document-path-build.log`: debug and release assembly
  and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/document-path-fixed-device.log`: focused parser and
  preferred-directory checks passed on API 31 `emulator-5554`. Preferences were
  restored exactly; temporary test packages were removed.

## Bounded channel reads

`FileChannelFeedTest` uses a fake file channel and a recording byte sink. A
channel that returns zero repeatedly fails after eight reads. Positive progress
resets the counter. Partial reads, premature EOF, and empty or invalid ranges
retain their existing behavior. No signing operation runs in these tests.

The baseline watchdog failure and repaired checks are under
`build/session-reliability/channel-feed/`. The final built-class checks passed
with a 24 MiB heap; see `final/test.log`. Debug and release assembly and lint
passed in `build/session-reliability/path-channel-build.log`.

This conditional I/O defect is not an established cause of the latest merge
smoke timeout. That run and its diagnostic rerun did not pass. The captured
worker stack was inside a signing call, with no active save or queued save.
Evidence remains under `build/session-reliability/low-hex-smoke-timeout/`.

The captured generated APK and both adjacent input modules passed host manifest
decompression and CRC checks. Their manifests were 1,272, 1,272, and 1,336 bytes.
Results are in `build/session-reliability/stalled-manifest-read/results.log`.
This rules out those specific host decompression failures, not the Android
timeout. A later launch command also timed out, but Android logged the Activity
as displayed after 25 seconds; see `build/session-reliability/launch-timeout/`.

The current built classes also passed four focused host programs with a 24 MiB
heap: channel-feed checks, all 16 archive cases, 7,502 filename checks, and
result-ownership checks. Commands returned exit 0; individual logs and statuses
are under `build/session-reliability/current-host/`. These checks do not resolve
the Android merge timeout.

The same three manifests also passed Android extraction through `ZipFile` and
the library's ZIP-record reader. Both readers returned identical bytes, lengths,
and CRCs; each read took under 127 ms. Commands, timings, and cleanup evidence
are under `build/session-reliability/android-manifest-read/`. No signing operation
ran in that check. It did not reproduce or explain the merge timeout.

The generic channel-feed checks also passed on Android; see
`build/session-reliability/channel-feed/device/test.log`. Startup logs establish
delayed frame servicing, but do not identify a specific app bottleneck.

The later current-build smoke run passed all four merge paths; see
`build/session-reliability/current-final-merge-smoke.log`. Its outputs passed
CRC, signature, and 16 KiB alignment checks, with identical SHA-256 hashes;
evidence is in `build/session-reliability/current-final-output-check/verification.log`.
Preference bytes and backup-file absence were restored exactly, storage access
returned to `default`, and temporary test packages were removed.

This passing run does not explain the earlier intermittent timeout or establish
that it cannot recur. No timeout increase was used.

### Channel-copy progress and EOF

`copyTo()` now fails immediately on EOF and after eight consecutive zero-byte
reads. Positive progress resets the counter. The destination buffer limit is
restored on success and failure. `getByteBuffer()` uses the same checked path.

- `build/session-reliability/channel-copy/baseline.log`: bounded tests reproduced
  zero-progress and EOF failures before the fix.
- `build/session-reliability/channel-copy/fixed.log`: all nine host I/O checks
  passed after the fix.
- `build/session-reliability/channel-copy/build.log`: debug and release assembly
  and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/channel-copy/device/commands.json`: all commands,
  Android I/O checks, and removal of the unique remote fixtures exited 0.

The Android checks ran on API 31 `emulator-5554`. They use fake file channels
and byte buffers, without signing or verification operations. These results do
not establish a cause or cure for the earlier intermittent merge timeout.

### Metadata-independent URI completion

URI-save completion no longer queries the destination provider for its display
name. Optional metadata must not delay a completed save or occupy the shared
worker. The result shows the suggested output name; a provider may choose a
different actual filename.

- `build/session-reliability/uri-save-metadata-build.log`: debug and release
  assembly and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/uri-save-metadata-device.log`: focused URI-save
  checks passed on API 31 `emulator-5554`. The provider received no metadata
  query, and a following worker task completed without releasing its query gate.

Missing-source preservation, exact bytes, close-failure handling, and descriptor
closure remain checked. Preferences were restored exactly and test packages
were removed. This does not make document-provider writes transactional.

### Provider failure and retry coverage

`build/session-reliability/uri-provider-failures-device.log` records six URI-save
scenarios passing on API 31 `emulator-5554`: missing source, successful copy,
destination close failure, destination open failure, flush failure, and a
successful retry of the same result. A retry clears only that result's failure.
An independent result's failure remains unchanged.

The checks inspect source descriptors, destination closure, exact bytes, and
shared-worker progress without querying metadata. The open-failure case leaves
the destination sentinel unchanged. Preferences were restored exactly, storage
access returned to `default`, and temporary test packages were removed.

## Archive-picker launch failures

The archive button handles missing document pickers and denied launches without
starting a merge. Its test intercepts the actual button's launch, checks the
intent, and injects both failures plus a successful cancelled result. It does
not open a real picker.

```powershell
& ./scripts/tests/android/run-merge-regression.ps1 -SkipBuild -TestMode ArchivePicker
```

This mode requires `PASS archive picker launch checks`, not the full-suite marker.

- `build/session-reliability/archive-picker-build.log`: debug and release assembly
  and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/archive-picker-device.log`: all three launch controls
  passed on API 31 `emulator-5554`. The runner then failed during cleanup, before
  preference restoration began. This is not a fully passing runner execution.
- `build/session-reliability/archive-picker-cleanup-recovery/verified.json`:
  recovery restored the captured 776-byte settings file exactly and confirmed
  that its backup file remained absent. Storage access was `default`, and both
  temporary test packages were absent. The original snapshot was retained.

## Focused fixture setup

`ArchivePicker`, `UriSave`, `ErrorPresentation`, and `DocumentPath` skip archive
generation and do not install the split sample app. `MergeSmoke`,
`DensitySelection`, and `VersionValidation` generate archive fixtures but do not
install that sample. `All` and `-FixtureSetupOnly` retain sample installation
and the check that refuses to replace an existing sample package.

Each run uses a new asset folder. This prevents a focused test APK from including
assets left by an earlier run. Instrumentation packaging, time limits, preference
restoration, and storage app-op restoration remain unchanged.

- `build/session-reliability/focused-fixture-plan/final-plan.log`: host checks
  passed for all eight modes, with and without `-FixtureSetupOnly`.
- `build/session-reliability/focused-archive-picker-device.log` and
  `focused-uri-save-device.log` in the same parent folder: both focused runs
  passed on API 31 `emulator-5554`, including exact preference restoration.
  The URI-save test APK contained no asset entries.
- `build/session-reliability/focused-density-timeout/`: the fixture-based
  `DensitySelection` run failed because its merge did not finish. The sampled
  worker was loading a resource table. The packaged fixtures had the expected
  table sizes and package counts, but header checks alone do not establish full
  validity or explain the timeout. Captured preferences were restored exactly;
  storage access was `default`, and temporary test packages were absent.

The density failure remains unresolved. These checks do not establish a fully
passing fixture-based integration run after the runner change.

## Resource-table package allocation

The resource-table reader creates packages from package chunks. It no longer
creates placeholder packages from the declared header count before discarding
them. Refresh still writes the actual package count to the header.

`TablePackageCountTest` uses small counts to check header reads, package IDs,
resource values, round trips, and wrong-type rejection. Mismatched declared
counts do not create extra packages or remove real package chunks. This preserves
the reader's existing treatment of count mismatches; it does not add strict
resource-table validation.

This change does not establish a cause or cure for the density timeout.

- `build/session-reliability/table-package-count/commands.log`: the bounded
  baseline test failed after creating eight placeholders. The fixed host test
  passed 230 checks with a 24 MiB heap and a 30-second external limit.
- `build/session-reliability/table-package-count/build.log`: debug and release
  assembly and debug lint passed, with 0 errors and 491 warnings.
- `build/session-reliability/table-package-count/device.status.json` and
  `device.stdout.log`: all eight focused resource tests passed on API 31
  `emulator-5554`, including 230 package-count checks. The runner exited 0
  within its 180-second external limit. `device.cleanup.json` confirms removal
  of this run's two device files and unique scratch directory.

The follow-up `DensitySelection` run against `1079cf7` failed again. Its worker
sample was in APK-writer initialization, not package-count loading. Evidence is
under `build/session-reliability/table-package-count/density-timeout/`, with
`density-status.log` in the parent folder. Instrumentation returned 0, but the
runner correctly returned 1 because the test reported a merge timeout. Captured
preferences were restored exactly, storage access was `default`, and temporary
test packages were absent. This result does not identify the timeout cause.

### Measured density follow-up

One standalone density run with temporary test-only timing samples passed.
`build/session-reliability/density-timing/device.log` records the assertions;
`device-status.log` records runner exit 0. Both time limits stayed unchanged.

The await loop recorded 53,796 ms in 15 UI-idle waits and 1,874 ms in main-thread
checks. Worker samples near 20 and 40 seconds showed different parsing stages.
For the same worker task, user CPU ticks increased from 9 to 19 and system CPU
ticks from 567 to 1,278. These are raw counters, not milliseconds. This shows
worker activity during that interval, not the cause of the earlier failures.
The wait totals overlap worker execution and must not be added to merge time.

`restore.log` records exact restoration of the captured preferences, including
the absent backup file. Storage access was `default`, and temporary test packages
were absent. This diagnostic pass does not establish that the intermittent
timeout is fixed or that the unmodified test passes reliably.

The temporary diagnostics were removed. `removal.diff.status.json` confirms
that the test source matches the committed version. `removal.compile.status.json`
records all 11 instrumentation sources compiling successfully after removal.

### Deadline-capped merge probes

The merge wait no longer waits for UI idle. It posts read-only state probes to
the main queue and caps each wait at the remaining 60-second uptime deadline.
Expired queued probes are removed and cannot start later. A probe that already
started can finish after its caller stops waiting. Timeout diagnostics use the
last completed snapshot and do not request another main-thread probe.

This bounds these probe waits, not the full instrumentation run. Other test
steps and stack collection remain outside this deadline. The runner's
300-second limit and the generic `mainChecked` helper are unchanged.

Evidence under `build/session-reliability/merge-probe-deadline/`:

- `host-test.stdout.log` and `host-test.status.json`: 17 checks passed, exit 0.
  They cover expiry, callback cancellation, success, action errors, interruption,
  and a started action that does not finish within the caller's budget.
- `instrumentation-compile.status.json`: all 12 instrumentation sources compiled,
  exit 0. `runner-parse.log` records successful PowerShell parsing.
- `density-status.log` and `device-test.log`: the focused density run still
  failed with a merge timeout, runner exit 1. This is not a performance fix.
- `restore.log`: captured preferences were restored exactly, including backup
  absence. Storage access was `default`, and temporary test packages were absent.
