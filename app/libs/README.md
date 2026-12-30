# Vendored dependency sources

ARSCLib is compiled from `app/src/main/java/com/reandroid`, not from a JAR.
Do not add an ARSCLib JAR to the app classpath. It would duplicate these classes.
The unused `ARSCLib-1.3.9.jar` was removed.

## Upstream revisions

- Repository: https://github.com/REAndroid/ARSCLib
- Official V1.4.0: `8807c5f63a00028d57adbf6de86137afcee3d595`.
- The existing source sync already contained newer September and October 2026
  changes. These are retained, including DEX handler renames, dynamic resource
  types, and collection growth fixes. This is a patched source distribution,
  not a byte-for-byte V1.4.0 release.
- Additional fixes were selected from upstream HEAD
  `b6ef97555e0fde37e4eebf193a5e8ab3d96b4996` (2026-12-11).
  This is not a full HEAD sync. The incompatible core overhaul and
  `ValueType` to `DataType` migration are not included.
- License: Apache-2.0. Keep the upstream license headers in the source files.

## Selected HEAD fixes

- `b2801c1d00d0000ef0b7f1cc8d8537a5a50a5d85`: compare XML attribute resource
  IDs as unsigned values.
- `80308bbd5784e479a4c755b9ff9f7da1f2ee9577`: recompute positional XML
  attributes after a name or ID change. Generate package-specific namespace
  URIs when a table contains multiple non-Android packages. Adapted to the
  existing package array API.
- `8e1128deb72a45e5fe2c16b755de57f386bb7ccc`: accept a package namespace URI
  during package lookup. Keep the existing library-name fallback for callers.
- `828feeb934b5358f7f37eaa7f9d96ca6ff5df63d`: adapt the strict full-read
  behavior to the existing BlockReader API. Reject truncated reads with an
  EOFException and an available/requested byte count. Validate destination
  ranges and use arraycopy instead of a per-byte loop. The old method names
  remain available.

The merge and ZIP diffs after the October source baseline were reviewed.
`ApkBundle` has only formatting changes upstream in this range. ZIP changes
mainly follow the incompatible core block API overhaul; these were not copied
without that overhaul. No newer standalone ZIP writer fix was found in this
range. Existing app ZIP writer changes remain in place.

## App patches retained

- API 19: local Consumer, Function, and Predicate interfaces; Android Base64
  and XmlResourceParser integration; existing replacements for newer Java APIs.
  Core library desugaring remains disabled.
- Compression-level propagation through ApkBundle, ApkModule, and ApkWriter.
- Native library storage/alignment behavior and zero-copy archive handling.
- Parsed-block release after each module merge, deferred table refresh, and
  reduced alias-map allocation.
- Merge-local resource configuration indexes for cold-cache merges. Existing
  caches keep their original lookup and mutation behavior.
- Bulk sparse-entry merging for sorted, unique IDs. The merge retains
  destination entries and copies source values through the existing entry API.
  Duplicate or unsorted IDs use the original insertion path.
- Other existing app-specific changes are retained; this update does not
  replace the existing source tree with the release tag.
- ApkBundle.getBaseModule now selects a manifest without a split marker even
  if it has no launcher activity or resource table. The app Merger validates
  that there is exactly one non-split base before it calls the bundle merger.
  ApkModule.isBaseModule is unchanged for other callers.
- `ApkBundle.mergeForWrite` transfers the parsed base table for a single
  package without linked frameworks. Other tables use the copy path. The
  writer refreshes the final table before serialization. The normal
  `mergeModules` methods still copy and refresh the table before returning.
- Split cleanup removes the `com.android.vending.splits` manifest declaration.
  It keeps the resource IDs and XML file because other references can use them.
- ApkModule.loadApkFile closes its archive if module or external-framework
  setup fails. Cleanup failures do not replace the original error.
- ApkBundle.close attempts every module close after an I/O error, runtime
  exception, or error. It clears ownership and preserves the first failure.

## APKEditor comparison

Compared merge code from https://github.com/REAndroid/APKEditor at V1.4.9,
`57d10e494cda9707fa6883aa84a62f833317c238`.
The upstream merger handles manifest split cleanup, split resource removal,
native-library extraction settings, and final table/manifest refreshes.
It calls `mergeModules(options.validateModules)`; this source tree keeps its
existing `mergeModules()` and `mergeModules(boolean)` API. The top-level app
`com/reandroid/Merger.java` is maintained separately and was not changed by
this dependency update.

## Checks and limits

Focused Java 8 compilation uses the local Android API 28 stub JAR and the
vendored XmlPull interfaces. This checks source compatibility, not API 19
runtime behavior. An API 19 SDK and device run were not available for this
update. No full Gradle build or emulator test was run by this dependency task.
