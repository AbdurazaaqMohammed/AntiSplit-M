param(
    [Parameter(Mandatory=$true)][string]$BaselineApk,
    [string]$CandidateApk = 'app/build/outputs/apk/debug/app-debug.apk',
    [string]$Sdk = "$env:LOCALAPPDATA/Android/Sdk",
    [string]$Serial = 'emulator-5554',
    [ValidateSet('DexMergeBench', 'NativeStoreBench', 'ResourceWriteBench', 'ResourceMergeBench', 'ConfigMergeBench', 'SparseMergeBench', 'EntryMergeBench')][string]$Benchmark = 'DexMergeBench',
    [int]$Warmups = 2,
    [int]$Trials = 5,
    [switch]$AdjacentEntries
)
$ErrorActionPreference = 'Stop'
function Check { if ($LASTEXITCODE -ne 0) { throw "Command failed: $LASTEXITCODE" } }
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$id = [guid]::NewGuid().ToString('N')
$build = "$root/build/dex-benchmark/$id"
$remote = "/data/local/tmp/antisplit-dex-$id"
$adb = "$Sdk/platform-tools/adb.exe"
$bt = "$Sdk/build-tools/36.0.0"
$android = "$Sdk/platforms/android-36/android.jar"
$classes = "$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
New-Item -ItemType Directory -Force "$build/classes", "$build/dex" | Out-Null
Push-Location $root
try {
    if ($Trials -lt 1 -or $Warmups -lt 0) { throw 'Invalid round counts' }
    if ($AdjacentEntries -and $Benchmark -ne 'EntryMergeBench') { throw 'AdjacentEntries requires EntryMergeBench' }
    $layout = if ($AdjacentEntries) { 'adjacent' } else { '' }
    $baseline = (Resolve-Path $BaselineApk).Path
    $candidate = (Resolve-Path $CandidateApk).Path
    & javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$classes;$android" -d "$build/classes" "$PSScriptRoot/$Benchmark.java"; Check
    & jar cf "$build/bench-classes.jar" -C "$build/classes" .; Check
    & "$bt/d8.bat" --min-api 21 --lib $android --classpath $candidate --output "$build/dex" "$build/bench-classes.jar"; Check
    & jar cf "$build/bench.jar" -C "$build/dex" classes.dex; Check
    & $adb -s $Serial shell "mkdir -p '$remote/baseline' '$remote/candidate'"; Check
    & $adb -s $Serial push "$build/bench.jar" "$remote/bench.jar"; Check
    & $adb -s $Serial push $baseline "$remote/baseline.apk"; Check
    & $adb -s $Serial push $candidate "$remote/candidate.apk"; Check
    & $adb -s $Serial shell getprop ro.build.version.sdk | Tee-Object "$build/environment.txt"; Check
    & $adb -s $Serial shell getprop ro.product.cpu.abi | Tee-Object -Append "$build/environment.txt"; Check
    Get-FileHash $baseline, $candidate | Format-List | Out-File -Append "$build/environment.txt"
    foreach ($pair in 1..2) {
        $order = if ($pair -eq 1) { @('baseline', 'candidate') } else { @('candidate', 'baseline') }
        foreach ($variant in $order) {
            & $adb -s $Serial shell "CLASSPATH='$remote/bench.jar`:$remote/$variant.apk' app_process /system/bin $Benchmark '$remote/$variant' $Warmups $Trials $layout" | Tee-Object "$build/$variant-$pair.log"; Check
            if (-not (Select-String -Quiet "$build/$variant-$pair.log" -Pattern '^PASS all ')) { throw 'Benchmark validation failed' }
            if ($Benchmark -eq 'DexMergeBench' -and $variant -eq 'candidate' -and -not (Select-String -Quiet "$build/$variant-$pair.log" -Pattern 'methods=0,0,8$')) { throw 'Candidate changed DEX compression policy' }
            if ($Benchmark -eq 'NativeStoreBench' -and $variant -eq 'candidate' -and -not (Select-String -Quiet "$build/$variant-$pair.log" -Pattern '^temporary_payload_bytes=0$')) { throw 'Candidate buffered native payloads' }
            if ($Benchmark -eq 'ResourceMergeBench' -and $variant -eq 'candidate' -and -not (Select-String -Quiet "$build/$variant-$pair.log" -Pattern 'table_strings=1000$')) { throw 'Candidate duplicated shared table strings' }
        }
        if ($Benchmark -in 'NativeStoreBench', 'EntryMergeBench') {
            $output = if ($Benchmark -eq 'EntryMergeBench') { 'entries.zip' } else { 'stored.zip' }
            & $adb -s $Serial shell "cmp '$remote/baseline/$output' '$remote/candidate/$output'"; Check
            'PASS baseline/candidate output bytes match' | Tee-Object "$build/comparison-$pair.log"
        }
    }
    Write-Output "Artifacts: $build"
    Write-Output "Device scratch: $remote"
} finally { Pop-Location }
