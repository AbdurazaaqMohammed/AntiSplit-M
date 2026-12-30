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

## Compressed native-library conversion

The same runner can measure DEFLATED-to-STORED conversion:

```powershell
& ./scripts/benchmarks/dexmerge/run.ps1 -Benchmark NativeStoreBench -BaselineApk build/native-benchmark/baseline.apk
```

Save the baseline APK before rebuilding the candidate. This workload generates
two compressed 12 MiB `.so` entries: one has deterministic random bytes; the
other repeats a 512-byte block. Neither is an executable library. Each round
loads fresh modules, forces native libraries to STORED through the normal
`ApkModule` write path, writes the output, and closes the module.

Outside timing, it compares every payload byte, size and CRC, and checks 16 KiB
alignment. After each pair, the runner compares complete output files. A header
callback samples writer temporary-file sizes inside timing. Both variants pay
that diagnostic cost. The candidate must report zero temporary payload bytes.
An empty temporary file can still exist. This is not a disk-write or durability
counter. The expected saving is the uncompressed temporary write and reread,
not decompression. The same warm-cache and end-to-end limits apply.

### Recorded native-library result

On API 31 x86_64 `emulator-5554`, the command above produced:

| Alternating pair | Baseline median ms | Candidate median ms |
| --- | ---: | ---: |
| 1 | 212.077 | 84.189 |
| 2 | 195.044 | 70.703 |

Baseline revision: `4ff73cd`. All 28 rounds passed payload byte, size, CRC, and
alignment checks. Both complete output comparisons passed. Output size stayed
25,198,767 bytes. Sampled temporary payload size fell from 25,165,824 bytes to
zero. This synthetic workload ran about 2.5 to 2.8 times faster; this is not an
end-to-end speedup claim.

Local logs: `build/dex-benchmark/816f205c965e4ceb9586fa64ea83f4c8/`.
Candidate APK SHA-256:
`868C610B3413740E8F2BBBF2DE4A96757A9684ADF7CD9E85866B28C92933E6A7`.
D8 warned that the benchmark's HeaderInterceptor classpath definition was
missing. Compilation and all device executions completed successfully.

## Resource serialization

```powershell
& ./scripts/benchmarks/dexmerge/run.ps1 -Benchmark ResourceWriteBench -BaselineApk build/serialization-benchmark/baseline.apk
```

Save the baseline APK before rebuilding the candidate. This workload generates
a real resource table with 6,000 named string resources in default and French
configurations. It times table refresh and file writing through `BlockInputSource`
and `ApkFileWriter`, for STORED and DEFLATED output. Table creation, initial
serialization, and validation are outside timing. Each process reuses its table;
this is a warm-cache serializer test, not a resource-merge or complete-app test.

After every round, it checks all resource-table bytes, ZIP metadata and CRCs.
It reparses the table and checks every resource name, configuration, and value.
Compressed bytes can change when write boundaries change; payload bytes must not.
The normal app writes `resources.arsc` as STORED. The DEFLATED case also exercises
the shared writer path used for other rebuilt entries.

### Recorded serialization result

On API 31 x86_64 `emulator-5554`, baseline revision `a0abcd6` and the buffered
candidate produced these medians:

| Pair | STORED baseline/candidate ms | DEFLATED baseline/candidate ms |
| --- | ---: | ---: |
| 1 | 26.039 / 24.739 | 110.006 / 46.071 |
| 2 | 20.471 / 27.524 | 149.791 / 49.745 |

All 56 rounds passed payload and parsed-resource checks. DEFLATED serialization
was faster in both pairs. STORED results were mixed; no STORED speedup is
established. These results do not establish an end-to-end merge speedup.
STORED output remained 741,386 bytes. DEFLATED output changed from 133,923 to
133,929 bytes; uncompressed table bytes stayed identical.

Local logs: `build/dex-benchmark/163df903da2a45d9b3917e034e12b388/`.
Candidate APK SHA-256:
`AB72F4D7973DD9901B8BB96ABEC7453FCFFBFC7C799FCB9CFB2B14B024BF505E`.

## Shared resource-string merging

```powershell
& ./scripts/benchmarks/dexmerge/run.ps1 -Benchmark ResourceMergeBench -BaselineApk build/string-merge-benchmark/baseline.apk
```

Save the baseline APK before rebuilding the candidate. This workload generates
five serialized resource tables with default, French, Spanish, German, and
Italian configurations. The default has 3,000 entries; each other configuration
has 2,000. They share 1,000 text values but have different reference counts.
Table and spec pools use mixed UTF-8/UTF-16 inputs.

Fixture creation is outside timing. Each round loads fresh tables, merges them
without intermediate refreshes, then refreshes and serializes the result.
Validation reparses the result and checks every resource name, configuration,
and value outside timing. The candidate must contain exactly 1,000 table strings.
The final file write is outside timing. This measures generated resource-table
work, not APK extraction, signing, provider I/O, or end-to-end app performance.

### Recorded string-merge result

On API 31 x86_64 `emulator-5554`, baseline revision `1acd4d4` and the candidate
produced these medians:

| Alternating pair | Baseline ms | Candidate ms |
| --- | ---: | ---: |
| 1 | 604.475 | 397.684 |
| 2 | 572.835 | 355.194 |

All 28 rounds passed resource-name, configuration, and value checks. Table-string
count fell from 5,000 to 1,000. Serialized table size fell from 567,852 to
331,624 bytes. This generated workload ran about 1.5 to 1.6 times faster;
it does not establish an end-to-end merge speedup.

Local logs: `build/dex-benchmark/cb99bcb84b9f4ffb9a8758729c28bc64/`.
Candidate APK SHA-256:
`4BEE407DCBBBAF3B1334548379114808E0ACC36E789F2215C946AD9D0FFD7E8C`.

## Many resource configurations

```powershell
& ./scripts/benchmarks/dexmerge/run.ps1 -Benchmark ConfigMergeBench -BaselineApk build/session-performance/baseline-842698a.apk
```

This workload merges four generated tables with 120 configurations each and
240 configurations in the combined result. The tables overlap and contribute
different resource IDs. It reports merge time and total load, merge, refresh,
and serialization time. Each round reloads the result and checks configuration
counts, resource IDs, names, and values. Fixture creation and validation are
outside timing. It does not measure extraction, signing, saving, or app latency.

### Recorded configuration result

API 31 x86_64 `emulator-5554`, baseline revision `842698a`, two warmups and five
measured rounds per process. Process order was baseline, candidate, candidate,
baseline.

| Pair | Total baseline/candidate ms | Merge baseline/candidate ms |
| --- | ---: | ---: |
| 1 | 860.429 / 332.928 | 344.007 / 138.007 |
| 2 | 839.939 / 760.052 | 301.239 / 263.197 |

All 28 rounds passed the reload checks. Output size stayed 183,548 bytes.
Both pairs improved, but timing varied substantially. These measurements do
not establish a whole-app speedup. Logs and APK hashes:
`build/dex-benchmark/972477564a3443dc997ddc7eaca80b3e/`.

## Interleaved sparse resource IDs

```powershell
& ./scripts/benchmarks/dexmerge/run.ps1 -Benchmark SparseMergeBench -BaselineApk build/session-performance/baseline-842698a.apk
```

This workload merges 8,000 even IDs with 8,000 odd IDs in one sparse resource
configuration. It times only the entry merge and offset rebuild. Input loading,
output serialization, and validation are outside timing. Each round checks
destination object identity, source ownership and bytes, and all reloaded IDs
and numeric values. The generated entries are not an APK. Results describe this
interleaved case, not all resource tables or a complete app operation.

### Recorded sparse result

The same device, baseline, round counts, and process order produced:

| Pair | Baseline median ms | Candidate median ms |
| --- | ---: | ---: |
| 1 | 1315.681 | 96.791 |
| 2 | 2155.264 | 143.390 |

All 28 rounds passed. This interleaved merge ran about 14–15 times faster.
Timing varied substantially; this is not an end-to-end speedup claim.
Logs: `build/dex-benchmark/deccfa46bdbe416a864a36a66f3c71de/`.

Both comparisons used candidate APK SHA-256
`4D0852896E3DF8D0A42052E563B9D7972CD137FE68E45764C8B363636BD706FE`.
Windows PowerShell treated adb progress on stderr as an error in the first
resource-test attempt. Verification used invocation-only changes to keep the
original script directory and set `ErrorActionPreference` to `Continue`.
Native exit-code and PASS-marker checks remained active. No tracked runner
logic was changed for that workaround.

## Many small APK entries

```powershell
& ./scripts/benchmarks/dexmerge/run.ps1 -Benchmark EntryMergeBench -BaselineApk build/merge-tuning/1bd236a.apk -Warmups 3 -Trials 7
```

Two ZIPs contain 8,000 files in total, split evenly between STORED and
DEFLATED entries. Each round loads both modules, merges them, sorts the APK
entries, creates the file writer, writes the ZIP and closes the modules.
Preparation ends when the writer is ready. The total includes preparation.
Fixture generation and verification are outside timing. The ZIPs have no
manifest or resource table. This test does not time extraction or signing.

On API 37 x86_64 `emulator-5554`, the baseline was `1bd236a`. Both builds used
`-PisolatedDebug`. Process order was baseline, candidate, candidate, baseline.

| Pair | Preparation baseline/candidate ms | Total baseline/candidate ms |
| --- | ---: | ---: |
| 1 | 181.58 / 152.27 | 292.53 / 268.02 |
| 2 | 193.54 / 151.66 | 280.09 / 261.59 |

The total median fell by 8.4% and 6.6%. Timing varied: one candidate warmup
took 19.33 seconds. All 40 rounds passed the name, method, size and payload
CRC checks. The final 4,137,609-byte ZIPs matched byte for byte in each pair.
Local logs: `build/dex-benchmark/ed2cfcaa7dd34646bea5d9b6bbe13416/`.

### Resource writing and signing checks for the same builds

`ResourceWriteBench` gave conflicting results. In separate processes with the
same warmup and trial counts, the candidate was slower in both pairs. STORED
medians were 32.23 / 170.70 and 26.92 / 81.42 ms (baseline / candidate).
DEFLATED medians were 161.78 / 199.44 and 49.32 / 104.33 ms.

To reduce the effect of emulator stalls, a local check loaded each APK in its
own class loader in one process. It alternated which writer ran first and
verified both outputs after each pair. After eight warmup pairs, STORED
medians were 19.87 / 17.01 ms (candidate faster in 23 of 30 pairs). DEFLATED
medians were 47.44 / 45.72 ms (17 of 30). The final ZIPs matched byte for byte
for both methods. These runs do not establish a consistent DEFLATED speedup.
Logs: `build/dex-benchmark/cdca74fc5ae54f5cad90de16e979d6a1/` and
`build/merge-tuning/paired.log`.

The [complete merge-and-sign benchmark](../complete/README.md) used
`-IsolatedDebug` and the default round counts. Medians were 895.72 / 818.15 ms
and 805.90 / 889.82 ms. Neither build won both pairs. All 28 rounds passed
payload and resource checks. The four retained APKs had identical SHA-256
hashes and passed v1/v2/v3 signature and 16 KiB alignment checks.
Logs: `build/complete-benchmark/7eab7b44369645e5b372af95a8a0f330/`.

## Resource strings, ZIP headers and path processing

Comparison: `0e9fc9d` → `acf1162`, isolated debug APKs, API 31 x86_64
`emulator-5554`. Run from the repository root with the two APKs saved locally:

```powershell
$options = @{ BaselineApk = 'build/merge-fast/0e9fc9d.apk'; CandidateApk = 'build/merge-fast/verified.apk'; Warmups = 4; Trials = 9 }
& ./scripts/benchmarks/dexmerge/run.ps1 @options -Benchmark ResourceMergeBench
& ./scripts/benchmarks/dexmerge/run.ps1 @options -Benchmark EntryMergeBench
& ./scripts/benchmarks/dexmerge/run.ps1 @options -Benchmark EntryMergeBench -AdjacentEntries
```

`-AdjacentEntries` groups names by input archive and uses fixed-width numbers.
Sorting then keeps the payloads in source order. The default layout interleaves
sources and reorders entries. `write_ms` times only `ApkFileWriter.write()`.
Total time also includes preparation and module closure. Each column reports
independent medians in milliseconds, baseline / candidate.

| Workload | Pair | Preparation | Write | Total |
| --- | --- | ---: | ---: | ---: |
| Resource merge | 1 | — | — | 236.73 / 156.00 |
| Resource merge | 2 | — | — | 200.18 / 154.75 |
| Reordered | 1 | 82.72 / 74.43 | 55.19 / 58.10 | 134.24 / 129.37 |
| Reordered | 2 | 74.62 / 64.25 | 45.73 / 50.59 | 120.34 / 117.18 |
| Adjacent | 1 | 57.24 / 64.68 | 45.01 / 47.87 | 105.45 / 107.44 |
| Adjacent | 2 | 61.63 / 58.50 | 44.49 / 48.38 | 110.91 / 110.15 |

Resource work took 23–34% less time. All 52 rounds per workload passed the
checks above. The final 331,624-byte resource tables matched byte for byte.
Both ZIP layouts matched byte for byte after each pair.

Write medians increased in all four separate-process comparisons. A local
writer-only check reused loaded modules, alternated the two builds in separate
class loaders in one process, and checked every ZIP against the baseline bytes.
After 15 warmup pairs, reordered writes took 30.73 / 31.25 ms (candidate faster
in 31 of 60 pairs). Adjacent writes took 29.68 / 27.28 ms (46 of 60). These
results do not establish a consistent writer speedup. A separate read-ahead
experiment slowed reordered writes and was not included in the candidate.

Local reports under `build/dex-benchmark/`: `ee4ad689b34a48c6a0e828eedcf06421`
(resources), `868a1b766df842e6a9c7072f7bd5da65` (reordered), and
`eba004d7e49f42c29e4bc36a9cfa7019` (adjacent). The writer-only check is in
`build/merge-fast/{OnlyWriter.java,only-writer.log}`. See also the
[complete merge-and-sign results](../complete/README.md#resource-and-zip-header-comparison-api-31).
