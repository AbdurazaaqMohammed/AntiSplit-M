param(
    [string]$Serial = 'emulator-5554',
    [string]$Sdk = "$env:LOCALAPPDATA/Android/Sdk",
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
function Check { if ($LASTEXITCODE -ne 0) { throw "Command failed: $LASTEXITCODE" } }
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$id = [guid]::NewGuid().ToString('N')
$dir = "$root/build/input-regression/$id"
$remote = "/data/local/tmp/antisplit-input-$id"
$android = "$Sdk/platforms/android-36/android.jar"
$bt = "$Sdk/build-tools/36.0.0"
$adb = "$Sdk/platform-tools/adb.exe"
Push-Location $root
try {
    if (-not $SkipBuild) { & ./gradlew.bat :app:assembleDebug --console=plain; Check }
    $apk = "$root/app/build/outputs/apk/debug/app-debug.apk"
    $classes = "$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
    New-Item -ItemType Directory -Force "$dir/classes", "$dir/dex" | Out-Null
    & javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$classes;$android" -d "$dir/classes" "$PSScriptRoot/ApkInputTest.java" "$PSScriptRoot/ArchiveInputTest.java"; Check
    & jar cf "$dir/tests.jar" -C "$dir/classes" .; Check
    & "$bt/d8.bat" --min-api 21 --lib $android --classpath $apk --output "$dir/dex" "$dir/tests.jar"; Check
    & jar cf "$dir/tests-dex.jar" -C "$dir/dex" classes.dex; Check
    & $adb -s $Serial shell "mkdir -p '$remote/apk' '$remote/archive'"; Check
    & $adb -s $Serial push "$dir/tests-dex.jar" "$remote/tests.jar"; Check
    & $adb -s $Serial push $apk "$remote/app.apk"; Check
    foreach ($test in @('ApkInputTest', 'ArchiveInputTest')) {
        $scratch = if ($test -eq 'ApkInputTest') { 'apk' } else { 'archive' }
        & $adb -s $Serial shell "CLASSPATH='$remote/tests.jar`:$remote/app.apk' app_process /system/bin com.abdurazaaqmohammed.utils.$test '$remote/$scratch'" | Tee-Object "$dir/$test.log"; Check
        if (-not (Select-String -Quiet -Path "$dir/$test.log" -Pattern '^PASS ')) { throw "$test produced no PASS result" }
    }
    Write-Output "Reports: $dir"
    Write-Output "Device scratch: $remote"
} finally { Pop-Location }
