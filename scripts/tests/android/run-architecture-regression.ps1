param(
    [ValidateSet('emulator-5554')][string]$Serial = 'emulator-5554',
    [string]$Sdk = "$env:LOCALAPPDATA/Android/Sdk",
    [switch]$CompileOnly
)
# Uses an existing debug build. Does not build or install the app, or change preferences.
$ErrorActionPreference = 'Stop'
function Invoke-Native {
    param([string]$Executable, [string[]]$NativeArguments)
    $command = Get-Command $Executable -CommandType Application -ErrorAction Stop | Select-Object -First 1
    $savedErrorActionPreference = $ErrorActionPreference
    try {
        # Windows PowerShell wraps native stderr in ErrorRecord objects. Emit text
        # so progress and warnings can reach the console and log without Stop errors.
        $ErrorActionPreference = 'Continue'
        & $command.Source @NativeArguments 2>&1 | ForEach-Object { $_.ToString() }
        $nativeExitCode = $LASTEXITCODE
        if ($nativeExitCode -ne 0) { throw "Command failed: $nativeExitCode ($Executable)" }
    } finally {
        $ErrorActionPreference = $savedErrorActionPreference
    }
}
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$id = [guid]::NewGuid().ToString('N')
$dir = "$root/build/architecture-regression/$id"
$remote = "/data/local/tmp/antisplit-architecture-$id"
$android = "$Sdk/platforms/android-36/android.jar"
$bt = "$Sdk/build-tools/36.0.0"
$adb = "$Sdk/platform-tools/adb.exe"
$apk = "$root/app/build/outputs/apk/debug/app-debug.apk"
$classes = "$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
New-Item -ItemType Directory -Force "$dir/classes", "$dir/dex" | Out-Null
Invoke-Native -Executable 'javac' -NativeArguments @('--release', '8', '-Xlint:-options', '-encoding', 'UTF-8', '-cp', "$classes;$android", '-d', "$dir/classes", "$PSScriptRoot/ArchitectureFallbackTest.java") | Tee-Object "$dir/compile.log"
Write-Output "Reports: $dir"
if ($CompileOnly) { return }
Invoke-Native -Executable 'jar' -NativeArguments @('cf', "$dir/tests.jar", '-C', "$dir/classes", '.')
Invoke-Native -Executable "$bt/d8.bat" -NativeArguments @('--min-api', '21', '--lib', $android, '--classpath', $classes, '--output', "$dir/dex", "$dir/tests.jar")
Invoke-Native -Executable 'jar' -NativeArguments @('cf', "$dir/tests-dex.jar", '-C', "$dir/dex", 'classes.dex')
Invoke-Native -Executable $adb -NativeArguments @('-s', $Serial, 'shell', "mkdir -p '$remote'")
Invoke-Native -Executable $adb -NativeArguments @('-s', $Serial, 'push', "$dir/tests-dex.jar", "$remote/tests.jar")
Invoke-Native -Executable $adb -NativeArguments @('-s', $Serial, 'push', $apk, "$remote/app.apk")
Invoke-Native -Executable $adb -NativeArguments @('-s', $Serial, 'shell', "CLASSPATH='$remote/tests.jar`:$remote/app.apk' app_process /system/bin dev.antisplit.regression.ArchitectureFallbackTest") | Tee-Object "$dir/ArchitectureFallbackTest.log"
if (-not (Select-String -Quiet -Path "$dir/ArchitectureFallbackTest.log" -Pattern '^PASS ArchitectureFallbackTest checks=11 ')) { throw 'No PASS result' }
Write-Output "Device scratch: $remote"
