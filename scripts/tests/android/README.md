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
It also converts a 48 MiB payload. Host execution with a 24 MiB heap establishes
bounded-memory behavior; the Android runner does not impose that heap limit.
Reports are under `build/writer-regression/<GUID>/`.

The script writes `build/merge-integration/device-test.log`. Its output names
the private device folder that contains the fixtures and merged APKs. User
preferences are not saved by these tests. The debug app remains installed.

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
