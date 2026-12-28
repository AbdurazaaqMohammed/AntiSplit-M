param(
    [Parameter(Mandatory=$true)][string]$InputDevice,
    [string]$Sdk = $env:ANDROID_SDK_ROOT,
    [string]$Serial = 'emulator-5554',
    [string]$NdkVersion = '28.2.13676358',
    [string]$BuildTools = '36.0.0'
)
$ErrorActionPreference = 'Stop'
if (!$InputDevice.StartsWith('/') -or $InputDevice.Contains("'")) { throw 'Use an absolute device path without single quotes' }
function Check { if ($LASTEXITCODE -ne 0) { throw "Command failed: $LASTEXITCODE" } }
function Replace-Exact([string]$text, [string]$old, [string]$new) {
    if (!$text.Contains($old)) { throw "Source pattern missing: $old" }
    return $text.Replace($old, $new)
}
if (!$Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $Sdk 'platform-tools\adb.exe'
$api = (& $adb -s $Serial shell getprop ro.build.version.sdk).Trim(); Check
$abi = (& $adb -s $Serial shell getprop ro.product.cpu.abi).Trim(); Check
if ($api -ne '31' -or $abi -ne 'x86_64') { throw "Requires API31 x86_64" }
$id = [guid]::NewGuid().ToString('N')
$build = Join-Path $PSScriptRoot "artifacts\production-$id"
New-Item -ItemType Directory -Path "$build\src", "$build\classes", "$build\dex", "$build\benchclasses", "$build\benchdex" -Force | Out-Null
$remote = "/data/local/tmp/asprod/jni-$id"
& $adb -s $Serial shell "ls -l '$InputDevice'"; Check
$root = Resolve-Path "$PSScriptRoot\..\..\.."
$apk = "$root\app\build\outputs\apk\debug\app-debug.apk"
if (!(Test-Path $apk)) { throw 'Run :app:assembleDebug first. This script does not run Gradle.' }
$io = "$root\app\src\main\java\com\reandroid\archive\io"
$stream = [IO.File]::ReadAllText("$io\FileChannelOutputStream.java").Replace("`r`n", "`n")
$zip = [IO.File]::ReadAllText("$io\ZipFileOutput.java").Replace("`r`n", "`n")
# Keep the current direct buffer, write, position, and flush logic. Replace only slice filling.
$stream = Replace-Exact $stream '    private long written;' "    private long written;`n    private final NativeHoles holes = new NativeHoles();`n    void releaseSources() throws IOException { holes.close(); }"
$start = $stream.IndexOf('    void copy(FileChannel input, long offset, long length) throws IOException {')
$finish = $stream.IndexOf('    @Override', $start)
if ($start -lt 0 -or $finish -lt 0) { throw 'copy method not found' }
$stream = $stream.Substring(0, $start) + @'
    void copy(ZipFileInput input, long offset, long length) throws IOException {
        holes.copy(this, buffer, input, offset, length);
    }

'@ + $stream.Substring($finish)
$stream = Replace-Exact $stream '        buffer.flip();' "        holes.fill(buffer);`n        buffer.flip();"
$zip = Replace-Exact $zip 'getOutputStream().copy(input.getFileChannel(), offset, length);' 'getOutputStream().copy(input, offset, length);'
$zip = Replace-Exact $zip '                if (outputStream != null) outputStream.flush();' @'
                if (outputStream != null) {
                    try { outputStream.flush(); } finally { outputStream.releaseSources(); }
                }
'@
[IO.File]::WriteAllText("$build\src\FileChannelOutputStream.java", $stream)
[IO.File]::WriteAllText("$build\src\ZipFileOutput.java", $zip)
$platform = Join-Path $Sdk 'platforms\android-31\android.jar'
$compileClasses = "$root\app\build\intermediates\javac\debug\compileDebugJavaWithJavac\classes"
if (!(Test-Path "$compileClasses\com\reandroid\archive\io\ZipFileInput.class")) {
    throw 'Existing javac dependency classes are required. No Gradle build is run.'
}
& javac --release 8 -classpath "$platform;$compileClasses" -d "$build\classes" "$build\src\FileChannelOutputStream.java" "$build\src\ZipFileOutput.java" "$PSScriptRoot\NativeHoles.java"; Check
& javac --release 8 -classpath "$platform;$compileClasses" -d "$build\benchclasses" "$PSScriptRoot\ProductionWriterBench.java"; Check
& "$Sdk\build-tools\$BuildTools\d8.bat" --min-api 31 --lib $platform --classpath $apk --output "$build\benchdex" "$build\benchclasses\ProductionWriterBench.class"; Check
& jar cf "$build\prod.jar" -C "$build\benchdex" classes.dex; Check
$classes = @(Get-ChildItem "$build\classes" -Recurse -Filter '*.class' | ForEach-Object { $_.FullName })
& "$Sdk\build-tools\$BuildTools\d8.bat" --min-api 31 --lib $platform --classpath $apk --output "$build\dex" @classes; Check
& jar cf "$build\overlay.jar" -C "$build\dex" classes.dex; Check
$clang = Join-Path $Sdk "ndk\$NdkVersion\toolchains\llvm\prebuilt\windows-x86_64\bin\x86_64-linux-android31-clang.cmd"
& $clang -O3 -Wall -Wextra -Werror -shared -fPIC "$PSScriptRoot\asholes.c" -o "$build\libasholes.so"; Check
& $adb -s $Serial shell "mkdir -p '$remote'"; Check
& $adb -s $Serial push "$build\overlay.jar" "$remote/overlay.jar"; Check
& $adb -s $Serial push "$build\libasholes.so" "$remote/libasholes.so"; Check
& $adb -s $Serial push "$build\prod.jar" "$remote/prod.jar"; Check
& $adb -s $Serial push $apk "$remote/javawriter.apk"; Check
"API=$api ABI=$abi NDK=$NdkVersion buildTools=$BuildTools remote=$remote" | Tee-Object "$build\results.txt"
# Four pairs alternate order. Each process supplies three warmups and seven timed writes.
foreach ($round in 1..4) {
    $order = if ($round % 2) { @('java', 'batch') } else { @('batch', 'java') }
    foreach ($method in $order) {
        "PAIR $round $method" | Tee-Object -Append "$build\results.txt"
        $classpath = "$remote/prod.jar`:$remote/javawriter.apk"
        if ($method -eq 'batch') { $classpath = "$remote/overlay.jar`:$classpath" }
        & $adb -s $Serial shell "CLASSPATH='$classpath' app_process -Djava.library.path='$remote' /system/bin ProductionWriterBench '$InputDevice' '$remote/$method-$round.apk'" | Tee-Object -Append "$build\results.txt"; Check
    }
    & $adb -s $Serial shell "sha256sum '$remote/java-$round.apk' '$remote/batch-$round.apk'; cmp '$remote/java-$round.apk' '$remote/batch-$round.apk'" | Tee-Object -Append "$build\results.txt"; Check
}
Write-Output "Artifacts and results: $build"
