param(
    [Parameter(Mandatory=$true)][string]$BaselineApk,
    [string]$CandidateApk = 'app/build/outputs/apk/debug/app-debug.apk',
    [string]$Sdk = "$env:LOCALAPPDATA/Android/Sdk",
    [string]$Serial = 'emulator-5554',
    [int]$Warmups = 2,
    [int]$Trials = 5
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
    $baseline = (Resolve-Path $BaselineApk).Path
    $candidate = (Resolve-Path $CandidateApk).Path
    & javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$classes;$android" -d "$build/classes" "$PSScriptRoot/DexMergeBench.java"; Check
    & "$bt/d8.bat" --min-api 21 --lib $android --classpath $candidate --output "$build/dex" "$build/classes/DexMergeBench.class"; Check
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
            & $adb -s $Serial shell "CLASSPATH='$remote/bench.jar`:$remote/$variant.apk' app_process /system/bin DexMergeBench '$remote/$variant' $Warmups $Trials" | Tee-Object "$build/$variant-$pair.log"; Check
            if (-not (Select-String -Quiet "$build/$variant-$pair.log" -Pattern '^PASS all output payload')) { throw 'Benchmark validation failed' }
            if ($variant -eq 'candidate' -and -not (Select-String -Quiet "$build/$variant-$pair.log" -Pattern 'methods=0,0,8$')) { throw 'Candidate changed DEX compression policy' }
        }
    }
    Write-Output "Artifacts: $build"
    Write-Output "Device scratch: $remote"
} finally { Pop-Location }
