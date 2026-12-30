# Complete merge-and-sign benchmark

This benchmark compares the synchronous archive merge path in two debug APKs.
It uses generated split APKs and local app code. It downloads no fixtures and
changes no signing algorithms.

The timed interval covers archive opening, extraction, APK loading, resource
merging, manifest cleanup, writing, signing, and input closure. Activity launch,
fixture generation, output validation, and final destination saving are outside
timing. This is not a measurement of picker interaction or user-perceived time.

## Run

Build the candidate debug APK first. Keep a debug APK from before the changes.
From the repository root in PowerShell:

```powershell
& ./scripts/benchmarks/complete/run.ps1 -BaselineApk build/dex-benchmark/baseline.apk
```

The runner needs a JDK, Python, SDK platforms 28 and 36, build-tools 36.0.0,
and the existing candidate Java classes. It does not run Gradle. Defaults are
`emulator-5554`, two warmups, and five measured rounds per process. Use `-Serial`,
`-Sdk`, `-CandidateApk`, `-Warmups`, or `-Trials` to change these values.

To leave a release install untouched, build **both** APKs with
`-PisolatedDebug`, install the isolated candidate, and add `-IsolatedDebug`
to the benchmark command. The runner then checks and restores only the debug
package ending in `.regression`.

Process order is baseline, candidate, candidate, baseline. Each process uses
fresh working directories. Logs, fixed fixtures, output APKs, hashes, and the
preference backup remain in `build/complete-benchmark/<GUID>/`.

The fixed fixture has a real DEX copied once from the candidate APK, resource
tables with default/English/French configurations, and an 8 MiB compressed
synthetic native-library payload. DEX input is STORED. The native payload is
not executable, and copied app code does not establish fixture installability.
Every round checks DEX/native bytes and Android resource resolution outside
timing, including distinct French values and default fallback for omitted IDs.

## Compare resource-table work in one process

Use the `assets` directory from a completed run. Replace `<GUID>` with the run ID.

```powershell
$assets = 'build/complete-benchmark/<GUID>/assets'
$classes = 'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes'
$android = "$env:LOCALAPPDATA/Android/Sdk/platforms/android-28/android.jar"
$out = 'build/paired-table'
New-Item -ItemType Directory -Force $out | Out-Null
javac -encoding UTF-8 -cp "$classes;$android" -d $out scripts/benchmarks/complete/BundleTableBench.java
java -Xmx96m -cp "$out;$classes;$android" BundleTableBench $assets 12 30
```

The last two arguments are warmup pairs and measured pairs. Each pair runs
both paths on fresh modules and alternates which path runs first. Timing starts
after loading the manifests and ends after writing `resources.arsc` to memory.
Every table must match the first table byte for byte. This test does not time
archive extraction, writing the final APK, signing, or saving.

## Safety and limits

The runner must restore the candidate APK and the original preferences before
it completes. It must keep a verified preference backup if restoration fails.
Do not uninstall the target app or clear its data to run the benchmark.

Preflight requires the target package ID, debuggable APKs, matching version
codes, matching signers, and a single installed base APK. The runner checks
that the target is stopped before restoring preferences. The binary-safe
bridge verifies restored preference contents. Final cleanup verifies that the
installed base APK hash matches the candidate. No app-op changes are made.
Keep the host process and emulator running until restoration finishes.

Each variant uses the same fixture bytes. A successful returned file does not
prove signing succeeded: the harness also requires a signed URI, and the host
verifies representative output signatures outside timing.

Results are specific to a warm-cache synthetic fixture on the tested device.
They do not establish performance on physical ARM devices, every input APK, or
the standalone selected-APK URI path. The app can start its normal update check
when its activity opens. This benchmark does not silently change that setting.

## Recorded comparison

Command above, API 31 x86_64 `emulator-5554`. Baseline revision: `a6ce70c`.
Candidate revision: `572370d`, including the four performance commits.
Compression level was `-1`; logging and update checks remained enabled.

| Pair | Baseline median ms | Candidate median ms | Time reduction |
| --- | ---: | ---: | ---: |
| 1 | 1952.145 | 1135.560 | 42% |
| 2 | 1999.262 | 1716.016 | 14% |

Both pairs improved, but the emulator showed substantial timing variation.
These are synchronous merge-and-sign results for this fixture, not a general
speed guarantee. All 28 warmup/measured rounds passed payload and Android
resource checks. Four retained outputs passed v1/v2/v3 signature verification
and `zipalign -c -P 16 4`. Signing compatibility was not reduced.

Output size increased from 9,200,083 to 10,363,347 bytes. Unchanged input DEX
now stays STORED instead of being recompressed. The output-size trade-off is
part of this comparison.

Local evidence: `build/complete-benchmark/624badc3f98a45a5a7da02106b0632c8/`.
The runner exited 0. `commands.log` records exact command statuses, successful
preference restoration, candidate APK hash verification, and test-APK removal.
The original preference backup remains local; do not commit it.

- Baseline APK SHA-256:
  `BAA1F1B41728C2B19136CC2B67D37B137EFEC3D524AB34BB284EED7C9D3041EA`
- Candidate APK SHA-256:
  `4BEE407DCBBBAF3B1334548379114808E0ACC36E789F2215C946AD9D0FFD7E8C`
- Fixed archive SHA-256:
  `c49f7677d023997a6fe0bc0d9cb5ab028bbc3bcc10d12ab3c83077406cc29e9a`
- Fixed DEX SHA-256:
  `af2da024a29c337b436a9eb75cfc3e7bb8e13efb3a3a9f1023375cec3c8e13a3`

Earlier harness attempts failed before producing a valid comparison. One
interrupted attempt required manual app/preference restoration, which was
verified in `build/complete-benchmark/0cfe53ed70df40b1adbec30b120580a3/manual-recovery.log`.
The runner now uploads the preference archive to a temporary file, validates
staged preferences before replacement, and bounds bridge subprocess calls.
Another attempt caught unnamed generated resources; fixture creation now
checks serialized names and values before changing the installed app.
Failed attempts are not included in the timing table.

## Base-table reuse comparison (API 37)

`BundleTableBench` ran both bundle paths on the same fixture in alternating
order. Both produced identical 291,484-byte resource tables in every pair.

| Platform | Warmup pairs | Measured pairs | Copy median | Reuse median | Faster with reuse |
| --- | ---: | ---: | ---: | ---: | ---: |
| emulator-5554, x86_64 | 6 | 20 | 274.96 ms | 244.74 ms | 18/20 |
| Host JVM, 96 MiB heap | 12 | 30 | 30.82 ms | 24.52 ms | 28/30 |

The full merge-and-sign results varied. In the isolated debug run
`d93e5b9130de422d88c0e7206b14bc52`, the two baseline process medians were
670 and 917 ms. The candidate medians were 651 and 8,775 ms. The slower
candidate process had two trials over 15 seconds. This run does not establish
an overall speedup. All four representative APKs had identical SHA-256 hashes
and passed signature and alignment checks.

Local reports: `build/speed-ui/paired/{device,host}.log` and
`build/complete-benchmark/d93e5b9130de422d88c0e7206b14bc52/`. The paired test
used the APKs in that run's `assets` directory.

## Resource and ZIP header comparison (API 31)

Baseline `0e9fc9d`, candidate `acf1162`, x86_64 `emulator-5554`. Both APKs
used `-PisolatedDebug`. The runner used two warmups and five measured rounds
per process, in baseline, candidate, candidate, baseline order.

```powershell
& ./scripts/benchmarks/complete/run.ps1 -BaselineApk build/merge-fast/0e9fc9d.apk -CandidateApk build/merge-fast/verified.apk -IsolatedDebug
```

| Pair | Baseline median ms | Candidate median ms | Time reduction |
| --- | ---: | ---: | ---: |
| 1 | 400.71 | 332.47 | 17% |
| 2 | 535.77 | 357.13 | 33% |

All 28 rounds passed the DEX, native payload and Android resource checks.
All four retained APKs were 10,363,347 bytes and had SHA-256
`44829ec7fc26334c1c14772fc791cd255f91c1204b476b23056dd2e3bfc1c24d`.
Each passed v1/v2/v3 verification and `zipalign -c -P 16 4`. The runner
verified the installed candidate and restored the isolated app's preferences.

Timing varied. One candidate warmup took 17.75 seconds, and both builds had
measured rounds over one second. These results apply to the generated archive,
not to all devices or the final save. [Separate writer measurements](../dexmerge/README.md#resource-strings-zip-headers-and-path-processing)
were mixed. Local logs: `build/complete-benchmark/0aef4ad3de4e4fc3b0757604e1b079a4/`.
