# DEX-entry merge benchmark

This is a warm-cache synthetic DEX-entry workload. It measures archive loading,
module merging, APK writing, and module closure. It does not measure extraction,
resource merging, signing, saving through a provider, or a complete app operation.
The generated payloads are not executable DEX files.

## Run

Keep a debug APK from before the change. Build the candidate with
`:app:assembleDebug`. From the repository root, run:

```powershell
& ./scripts/benchmarks/dexmerge/run.ps1 -BaselineApk build/dex-benchmark/baseline.apk
```

The script uses emulator-5554 by default. It compiles against the candidate's
existing Java classes. It needs build-tools 36.0.0, SDK platform 36, and a JDK.
Use `-Serial`, `-Sdk`, `-CandidateApk`, `-Warmups`, or `-Trials` to change defaults.

## Workload and checks

Each process generates three input ZIPs. Each contains an 8 MiB `classes.dex`
entry with deterministic data: 75% random bytes and 25% zero bytes. The first
two entries are STORED. The third is DEFLATED. The merge renames them to
`classes.dex`, `classes2.dex`, and `classes3.dex`.

Each trial opens fresh modules and rewrites the same output file. Fixture
generation and validation are outside timing. Every warmup and measured round
checks all output payload sizes and CRCs. The runner also requires candidate
methods `0,0,8`, so a recompression regression fails validation.

Two pairs alternate baseline/candidate process order. Each process defaults to
two warmups and five measured rounds. Reported medians average the middle pair
when the trial count is even. Validation warms the cache. No `fsync` is used.

Logs, APK hashes, and the device environment are saved under
`build/dex-benchmark/<GUID>/`. Device fixtures remain in a unique
`/data/local/tmp/antisplit-dex-<GUID>/` folder. Remove only that folder when it is
no longer needed.

STORED output can be larger than the old recompressed output. Preserving the
original method avoids compression work; it does not promise smaller APKs.
Emulator results do not establish physical-device speed or end-to-end gains.

## Recorded result

Command on API 31 x86_64 `emulator-5554`:

```powershell
& ./scripts/benchmarks/dexmerge/run.ps1 -BaselineApk build/dex-benchmark/baseline.apk
```

Baseline: revision `a6ce70c`. The candidate includes DEX-method preservation,
direct selected-APK input, and bundle-close cleanup. This workload loads files
with `ApkModule.loadApkFile`, so it does not exercise the new URI-input path.

| Alternating pair | Baseline median ms | Candidate median ms |
| --- | ---: | ---: |
| 1 | 520.026 | 64.882 |
| 2 | 515.925 | 58.556 |

All 28 rounds passed payload size and CRC checks. Candidate compression methods
were `0,0,8`; baseline methods were `8,8,8`. Output size increased from 18,889,941
to 23,074,106 bytes because unchanged STORED entries now stay STORED.
This workload ran about 8–9 times faster. It is not an end-to-end speedup claim.

Local evidence: `build/dex-benchmark/14444072e15a42ec8ed044f99994f031/`.
The baseline APK SHA-256 is
`BAA1F1B41728C2B19136CC2B67D37B137EFEC3D524AB34BB284EED7C9D3041EA`.
The candidate APK SHA-256 is
`06F2BFAF367115F5F156AF8D3D04D18A00AF608E18B4CA594A1D0ED5FE43A359`.
