# Unchanged-entry writer prototype

This benchmark uses no Gradle build and changes no production code.
It builds C/JNI with NDK 28, compiles Java with `javac` and `d8`, and runs
`app_process` on an API 31 x86_64 emulator. It needs no app or UI.

## Run

From the repository root in PowerShell:

```powershell
& '.\scripts\benchmarks\aswriter\run.ps1'
# Longer run, with a new unique device directory:
& '.\scripts\benchmarks\aswriter\run.ps1' -Warmups 5 -Trials 12
```

Parameters include `-Sdk`, `-Serial`, `-NdkVersion`, and `-BuildTools`.
Defaults use NDK `28.2.13676358` and build-tools `36.0.0`.
The script checks API and ABI before building. It retains local build files
and logs in ignored `artifacts/<GUID>/`, and device files in
`/data/local/tmp/aswriter/<GUID>/`. No shared device files are removed.

## What is measured

- `transfer`: the current ARSCLib call pattern from `ArchiveFileEntrySource`
  and `ZipFileOutput`: write each header, set input position, get output
  position, loop on `output.transferFrom`, then set output position.
  This is a standalone reproduction, not an invocation of production code.
- `java`: one reusable 256 KiB byte array. Copy headers and source slices
  into this array, then write full buffers. Use `RandomAccessFile.seek/read`.
- `jni`: one JNI call for the full plan. C uses `pread` for source slices
  and combines headers and payloads in a 256 KiB output buffer. Reads and
  writes handle short results and EINTR. JNI array access, native allocation,
  open, truncate, write, and close are inside the measured interval.

The Java array survives trials. C allocates its buffer per batch. Each method
opens one input and one output for each trial. Plan creation and ZIP metadata
creation are outside timing for all methods. This prototype accepts only the
trusted generated plan; it is not a hardened native API for arbitrary callers.

Inputs are deterministic valid STORED ZIPs, like uncompressed APK entries.
Each output reorders the unchanged entries in reverse source order, using
small local headers plus offset/length slices from one input file. This
exercises non-sequential source offsets. No compression or signing is timed.

- Small: 12,000 entries, 256–2,048 payload bytes each; 15,180,341 output bytes.
- Large: 128 entries, 256 KiB–1 MiB payloads; 81,632,774 output bytes.

Methods rotate starting position each round. Default: three warmup rounds
and nine measured rounds. After **every** round, the three output files are
compared byte for byte outside timing. After each scenario, the input and
all outputs are read with `ZipFile`; all entry sizes and CRCs are checked.

This is a warm-cache benchmark with no `fsync`/`force`. Validation warms the
cache. Results do not measure durable writes, cold reads, ARM devices, ZIP64,
compressed-entry handling, or end-to-end APK merging. Each trial truncates
the method's output file. Emulator storage stalls can dominate large writes.

## Recorded runs

Environment: API 31 `emulator-5554`, x86_64, NDK `28.2.13676358`, build-tools
`36.0.0`, host javac 25 with `--release 8`. C built with
`-O3 -Wall -Wextra -Werror -shared -fPIC`; compilation passed.
javac emitted only obsolete Java 8 source/target warnings.

First command: `& '.\scripts\benchmarks\aswriter\run.ps1'`.
All byte comparisons and ZIP CRC checks passed.

| Scenario | transfer ms | Java ms | JNI ms |
| --- | ---: | ---: | ---: |
| Small, median of 9 | 288.898 | 62.942 | 47.247 |
| Large, median of 9 | 497.890 | 444.537 | 387.531 |

Repeat command reused the built binaries and unique directory:

```powershell
$remote='/data/local/tmp/aswriter/66b017498b854a29bb7aeb2092836567'
& "$env:ANDROID_SDK_ROOT\platform-tools\adb.exe" -s emulator-5554 shell "CLASSPATH='$remote/classes.dex' app_process -Djava.library.path='$remote' /system/bin AsWriterBench '$remote' 5 12"
```

All repeat byte comparisons and ZIP CRC checks also passed.
For even trial counts, the program's `median_ms` field reports the upper
middle sample, not the average of the two middle samples.

| Scenario | transfer ms | Java ms | JNI ms |
| --- | ---: | ---: | ---: |
| Small, upper median of 12 | 293.869 | 72.308 | 53.206 |
| Large, upper median of 12 | 337.152 | 271.696 | 298.232 |
| Small, min–max | 228.656–388.158 | 61.073–94.798 | 43.428–81.577 |
| Large, min–max | 222.985–23800.713 | 225.816–1902.057 | 251.862–16742.682 |

The first large run also had a 73.6-second JNI outlier. No outliers were
discarded. Large-entry rankings are not stable enough to select a native
implementation. Raw per-trial logs are retained locally at
`artifacts/66b017498b854a29bb7aeb2092836567/results.txt` and
`results-repeat.txt`.

## Recommendation

Try reusable Java buffering first for many small unchanged entries. It was
4.1–4.6 times faster than the current transfer pattern here, without adding
an ABI or native error-handling surface. JNI was fastest for small entries
(about 24–26% less time than buffered Java), but this incremental gain needs
physical ARM device and end-to-end validation before production integration.
Do not choose JNI for larger entries from these noisy emulator results.
No production integration, physical-device test, durability test, or Gradle
test was done. No commits were made.

## Comparison in the actual APK writer

Build `:app:assembleDebug`, then run `run.ps1` above. Use its printed device
folder in place of `<GUID>`:

```powershell
& '.\scripts\benchmarks\aswriter\run-production-jni.ps1' -InputDevice '/data/local/tmp/aswriter/<GUID>/small-input.apk'
```

This second experiment times `ApkFileWriter.write()` (including ZIP headers,
alignment, and central directory) but not parsing, resource merging or signing.
It compares the app's direct buffer to a benchmark-only overlay. The overlay
reserves space for file slices, then fills those ranges with batched JNI `pread64`
before flushing. No native library is packaged in the app.

On the same emulator, the original writer took 551 ms and the direct-buffer
writer took 122 ms (separate runs, medians of seven after three warmups).
Their output was byte-identical. Four alternating pairs comparing the direct
buffer to JNI produced these medians for 12,000 small entries:

| Pair | Java ms | JNI ms |
| --- | ---: | ---: |
| 1 | 136 | 136 |
| 2 | 141 | 147 |
| 3 | 176 | 156 |
| 4 | 724 | 129 |

Pair 4 included severe Java stalls. Each JNI write used 55 native calls for
12,051 slices. The script checks entry sizes, CRCs and paired output bytes.
The native advantage in the isolated prototype was not consistent here.
Keep the direct buffer until device measurements justify another backend.
