param(
    [string]$Serial = 'emulator-5554',
    [string]$Sdk = "$env:LOCALAPPDATA/Android/Sdk",
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
function Check { if ($LASTEXITCODE -ne 0) { throw "Command failed: $LASTEXITCODE" } }
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$id = [guid]::NewGuid().ToString('N')
$dir = "$root/build/resource-regression/$id"
$remote = "/data/local/tmp/antisplit-resource-$id"
$android = "$Sdk/platforms/android-36/android.jar"
$bt = "$Sdk/build-tools/36.0.0"
$adb = "$Sdk/platform-tools/adb.exe"
$tests = @('StringPoolMergeTest', 'ResourceStringsTest', 'CompactOffsetTest', 'SparseLookupTest', 'XmlIdTest', 'ConfigMergeTest', 'SparseMergeTest', 'TablePackageCountTest')
Push-Location $root
try {
    if (-not $SkipBuild) { & ./gradlew.bat :app:assembleDebug --console=plain; Check }
    $apk = "$root/app/build/outputs/apk/debug/app-debug.apk"
    $classes = "$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
    New-Item -ItemType Directory -Force "$dir/classes", "$dir/dex" | Out-Null
    $sources = $tests | ForEach-Object { "$PSScriptRoot/../$_.java" }
    & javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$classes;$android" -d "$dir/classes" @sources; Check
    & jar cf "$dir/tests.jar" -C "$dir/classes" .; Check
    & "$bt/d8.bat" --min-api 26 --lib $android --classpath $classes --output "$dir/dex" "$dir/tests.jar"; Check
    & jar cf "$dir/tests-dex.jar" -C "$dir/dex" classes.dex; Check
    & $adb -s $Serial shell "mkdir -p '$remote'"; Check
    & $adb -s $Serial push "$dir/tests-dex.jar" "$remote/tests.jar"; Check
    & $adb -s $Serial push $apk "$remote/app.apk"; Check
    foreach ($test in $tests) {
        & $adb -s $Serial shell "CLASSPATH='$remote/tests.jar`:$remote/app.apk' app_process /system/bin $test" | Tee-Object "$dir/$test.log"; Check
        if (-not (Select-String -Quiet -Path "$dir/$test.log" -Pattern '^PASS ')) { throw "$test produced no PASS result" }
    }
    Write-Output "Reports: $dir"
    Write-Output "Device scratch: $remote"
} finally { Pop-Location }
