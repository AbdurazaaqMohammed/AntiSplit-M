param(
    [string]$Sdk = $env:ANDROID_SDK_ROOT,
    [string]$Serial = 'emulator-5554',
    [string]$NdkVersion = '28.2.13676358',
    [string]$BuildTools = '36.0.0',
    [int]$Warmups = 3,
    [int]$Trials = 9
)
$ErrorActionPreference = 'Stop'
function Check { if ($LASTEXITCODE -ne 0) { throw "Command failed: $LASTEXITCODE" } }
if (!$Sdk) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $Sdk 'platform-tools\adb.exe'
$api = (& $adb -s $Serial shell getprop ro.build.version.sdk).Trim(); Check
$abi = (& $adb -s $Serial shell getprop ro.product.cpu.abi).Trim(); Check
if ($api -ne '31' -or $abi -ne 'x86_64') { throw "Requires API31 x86_64, got $api $abi" }
$id = [guid]::NewGuid().ToString('N')
$build = Join-Path $PSScriptRoot "artifacts\$id"
New-Item -ItemType Directory -Path "$build\classes", "$build\dex" -Force | Out-Null
$clang = Join-Path $Sdk "ndk\$NdkVersion\toolchains\llvm\prebuilt\windows-x86_64\bin\x86_64-linux-android31-clang.cmd"
& $clang -O3 -Wall -Wextra -Werror -shared -fPIC "$PSScriptRoot\aswriter.c" -o "$build\libaswriter.so"; Check
& javac --release 8 -d "$build\classes" "$PSScriptRoot\AsWriterBench.java"; Check
$classes = @(Get-ChildItem "$build\classes\*.class" | ForEach-Object { $_.FullName })
& "$Sdk\build-tools\$BuildTools\d8.bat" --min-api 31 --output "$build\dex" @classes; Check
$remote = "/data/local/tmp/aswriter/$id"
& $adb -s $Serial shell "mkdir -p '$remote'"; Check
& $adb -s $Serial push "$build\libaswriter.so" "$remote/libaswriter.so"; Check
& $adb -s $Serial push "$build\dex\classes.dex" "$remote/classes.dex"; Check
"SDK=$Sdk NDK=$NdkVersion buildTools=$BuildTools serial=$Serial API=$api ABI=$abi remote=$remote" | Tee-Object "$build\results.txt"
& $adb -s $Serial shell "CLASSPATH='$remote/classes.dex' app_process -Djava.library.path='$remote' /system/bin AsWriterBench '$remote' $Warmups $Trials" | Tee-Object -Append "$build\results.txt"; Check
Write-Output "Artifacts: $build"
Write-Output "Device files retained: $remote"
