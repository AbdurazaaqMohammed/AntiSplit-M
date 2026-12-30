# Archive exclusion lookup checks

## Change

Archive extraction copies the exclusion list into a `HashSet` once per call.
Entry checks use that set instead of searching the original list for every APK.
Matching remains case-sensitive and uses the full archive path. The caller's
list is not changed. Each extraction takes a fresh snapshot.

## Host evidence

Run from the repository root:

```powershell
$out = 'build/exclusion-host'
New-Item -ItemType Directory -Force $out | Out-Null
javac --release 8 -d $out app/src/main/java/com/abdurazaaqmohammed/utils/SplitArchive.java scripts/tests/SplitArchiveTest.java
java -Xmx24m -cp $out SplitArchiveTest
```

The negative control used `SplitArchive` from `ca54fd0`. Its test exited 1, as
expected: 2,048 exclusions caused 2,048 list `contains` calls and 2,098,176 reads.
The fixed test exited 0: zero original-list `contains` calls and 2,048 reads.
Both compilations exited 0. Exact commands and exits are in
`build/session-improvements/exclusion-lookup/commands-and-exits.log`.

All 17 host tests passed with a 24 MiB heap, including 96 MiB streaming,
malformed inputs, cancellation, cleanup, and the archive-entry limit. Exact-path,
case, separator, duplicate, null-item, and mutable-list controls also passed.
See `build/session-improvements/exclusion-lookup/fixed-test.log`.

These counts establish less repeated lookup work, not a measured end-to-end
merge-speed improvement. The 24 MiB heap result is host-only.

## Final build and emulator checks

The main debug build, debug lint, release build, and isolated debug build exited
0. Lint reported 0 errors and 490 warnings. The host test against the final built
app classes passed all 17 cases with a 24 MiB heap. Evidence is under
`build/session-improvements/exclusion-final/`: `commands.log:7–14`,
`main-build.log`, `staged-build.log`, and `SplitArchiveTest-run.log`.

The isolated `MergeSmoke` check passed on API 37 `emulator-5554`, with exit 0
and the unchanged 300-second timeout. It checked archive, selected file APK, and
selected content APK inputs, plus recovery after a broken archive. See
`final-MergeSmoke-device-test.log` and `commands.log:15–16` in that folder.

All four saved APKs passed `apksigner verify --verbose` and
`zipalign -c -P 16 4`, each with exit 0. See `commands.log:21–42` and
`output-check/`. Earlier picker, density, and error-focused evidence was reused;
those production paths did not change in this step.

The runner restored captured preferences. Temporary packages were removed.
The original app's APK path and SHA-256 stayed unchanged. Tests used a separate
application ID and did not clear the original app's data. See the runner log,
`packages-after.log`, and the before/after path and hash logs.
