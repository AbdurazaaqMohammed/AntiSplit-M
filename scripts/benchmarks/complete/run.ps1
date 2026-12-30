param(
    [Parameter(Mandatory=$true)][string]$BaselineApk,
    [string]$CandidateApk = 'app/build/outputs/apk/debug/app-debug.apk',
    [string]$Sdk = "$env:LOCALAPPDATA/Android/Sdk",
    [string]$Serial = 'emulator-5554',
    [int]$Warmups = 2,
    [int]$Trials = 5,
    [switch]$IsolatedDebug
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$build = "$root/build/complete-benchmark/$([guid]::NewGuid().ToString('N'))"
$adb = "$Sdk/platform-tools/adb.exe"
$bt = "$Sdk/build-tools/36.0.0"
$android = "$Sdk/platforms/android-36/android.jar"
$android28 = "$Sdk/platforms/android-28/android.jar"
$classes = "$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
$package = 'com.abdurazaaqmohammed.AntiSplit'
if ($IsolatedDebug) { $package += '.regression' }
$testPackage = 'dev.antisplit.completebench'
$backupReady = $false; $deviceTouched = $false; $testInstalled = $false
$failures = [System.Collections.Generic.List[string]]::new()
New-Item -ItemType Directory -Force "$build/host", "$build/classes", "$build/dex", "$build/assets", "$build/base", "$build/split" | Out-Null
function Run([string]$exe, [string[]]$arguments) {
    $nativeCommand = (Get-Command $exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $savedErrorActionPreference = $ErrorActionPreference
    try {
        # Windows PowerShell 5 wraps native stderr as ErrorRecord objects.
        # Capture these messages without treating a warning as a failed command.
        $ErrorActionPreference = 'Continue'
        $global:LASTEXITCODE = $null
        $output = & $nativeCommand @arguments 2>&1
        $status = $global:LASTEXITCODE
    } finally {
        $ErrorActionPreference = $savedErrorActionPreference
    }
    "COMMAND $exe $($arguments -join ' ')`nEXIT $status`n$($output -join "`n")" | Out-File -Append "$build/commands.log"
    if ($null -eq $status -or $status -ne 0) { throw "Command failed ($status): $exe $($arguments -join ' ')`n$($output -join "`n")" }
    return ($output -join "`n")
}
function Adb([string[]]$arguments) { Run $adb (@('-s', $Serial) + $arguments) }
function Bridge([string]$action, [string]$local, [string]$remote = '') {
    $a = @("$PSScriptRoot/bridge.py", $adb, $Serial, $package, $action, $local)
    if ($remote) { $a += $remote }
    Run 'python' $a
}
function Stop-Target {
    Adb @('shell','am','force-stop',$package) | Out-Null
    $check = Adb @('shell',"pids=`$(pidof $package); rc=`$?; if [ `"`$rc`" -eq 1 ] && [ -z `"`$pids`" ]; then echo COMPLETE_TARGET_STOPPED; else echo TARGET_STOP_CHECK_FAILED; exit 1; fi")
    if ($check.Trim() -ne 'COMPLETE_TARGET_STOPPED') { throw 'Target stop not verified; preferences must not be changed' }
}
function Installed-Base {
    $paths = Adb @('shell','pm','path',$package)
    $m = [regex]::Match($paths.Trim(), '\Apackage:(/data/app/[^\r\n]+/base\.apk)\z')
    if (-not $m.Success) { throw 'Require one installed base APK, with no installed splits' }
    return $m.Groups[1].Value
}
function Apk-Identity([string]$apk, [string]$expectedPackage) {
    $badging = Run "$bt/aapt.exe" @('dump','badging',$apk)
    $badging | Out-File -Append "$build/input-badging.txt"
    $m = [regex]::Match($badging, "(?m)^package: name='([^']+)' versionCode='([0-9]+)'")
    if (-not $m.Success -or $m.Groups[1].Value -cne $expectedPackage) { throw "Wrong package: $apk" }
    if ($badging -notmatch '(?m)^application-debuggable\s*$') { throw "APK is not debuggable: $apk" }
    return $m.Groups[2].Value
}
function Apk-Signer([string]$apk) {
    $certs = Run "$bt/apksigner.bat" @('verify','--verbose','--print-certs',$apk)
    $certs | Out-File -Append "$build/input-signatures.txt"
    $matches = [regex]::Matches($certs, '(?m)^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$')
    if ($matches.Count -ne 1) { throw "Require exactly one signer: $apk" }
    return $matches[0].Groups[1].Value.ToLowerInvariant()
}
Push-Location $root
try {
    if ($Warmups -lt 0 -or $Trials -lt 1) { throw 'Invalid round counts' }
    $baseline = (Resolve-Path $BaselineApk).Path; $candidate = (Resolve-Path $CandidateApk).Path
    foreach ($f in @($adb, "$bt/aapt.exe", "$bt/d8.bat", "$bt/apksigner.bat", "$bt/zipalign.exe", $android, $android28, $classes, "$env:USERPROFILE/.android/debug.keystore")) {
        if (-not (Test-Path $f)) { throw "Required existing input missing: $f. No Gradle build is run." }
    }
    # Compile and generate everything before changing the installed application.
    Run 'javac' @('--release','8','-Xlint:-options','-encoding','UTF-8','-cp',"$classes;$android28",'-d',"$build/host","$PSScriptRoot/FixtureGenerator.java")
    Run 'javac' @('--release','8','-Xlint:-options','-encoding','UTF-8','-cp',$android,'-d',"$build/classes","$PSScriptRoot/CompleteMergeInstrumentation.java")
    $baseManifest = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.antisplit.completefixture" android:versionCode="1" android:versionName="1"><uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/><application android:hasCode="true" android:extractNativeLibs="false"/></manifest>'
    $splitManifest = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.antisplit.completefixture" split="config.fr" android:versionCode="1" android:versionName="1"><uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/><application android:hasCode="false"/></manifest>'
    [IO.File]::WriteAllText("$build/base/AndroidManifest.xml", $baseManifest)
    [IO.File]::WriteAllText("$build/split/AndroidManifest.xml", $splitManifest)
    foreach ($part in @('base','split')) { Run "$bt/aapt.exe" @('package','-f','-M',"$build/$part/AndroidManifest.xml",'-I',$android28,'-F',"$build/$part-manifest.apk") }
    Run 'java' @('-cp',"$build/host;$classes;$android28",'FixtureGenerator',"$build/base-manifest.apk","$build/split-manifest.apk",$candidate,"$build/assets") | Out-File "$build/fixture-hashes.txt"
    $manifest = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.antisplit.completebench"><uses-sdk android:minSdkVersion="23" android:targetSdkVersion="28"/><application android:debuggable="true"/><instrumentation android:name="dev.antisplit.completebench.CompleteMergeInstrumentation" android:targetPackage="{0}" android:functionalTest="true"/></manifest>' -f $package
    [IO.File]::WriteAllText("$build/AndroidManifest.xml", $manifest)
    # Only the fixed archive is packaged as an asset.
    New-Item -ItemType Directory "$build/test-assets" | Out-Null
    Copy-Item "$build/assets/fixture.apks" "$build/test-assets/fixture.apks"
    Run "$bt/aapt.exe" @('package','-f','-M',"$build/AndroidManifest.xml",'-I',$android,'-A',"$build/test-assets",'-F',"$build/test-unsigned.apk")
    Run 'jar' @('cf',"$build/test-classes.jar",'-C',"$build/classes",'.')
    Run "$bt/d8.bat" @('--min-api','23','--lib',$android,'--output',"$build/dex","$build/test-classes.jar")
    Push-Location "$build/dex"
    try { Run "$bt/aapt.exe" @('add',"$build/test-unsigned.apk",'classes.dex') } finally { Pop-Location }
    Run "$bt/zipalign.exe" @('-f','4',"$build/test-unsigned.apk","$build/test-aligned.apk")
    Run "$bt/apksigner.bat" @('sign','--ks',"$env:USERPROFILE/.android/debug.keystore",'--ks-key-alias','androiddebugkey','--ks-pass','pass:android','--key-pass','pass:android','--out',"$build/test.apk","$build/test-aligned.apk")
    $baselineVersion = Apk-Identity $baseline $package
    $candidateVersion = Apk-Identity $candidate $package
    if ($baselineVersion -cne $candidateVersion) { throw 'Baseline and candidate versionCode must match' }
    $candidateHash = (Get-FileHash $candidate -Algorithm SHA256).Hash.ToLowerInvariant()
    $signer = Apk-Signer "$build/test.apk"
    foreach ($apk in @($baseline,$candidate)) {
        if ((Apk-Signer $apk) -cne $signer) { throw "Signer does not match test APK: $apk" }
    }
    Get-FileHash $baseline,$candidate -Algorithm SHA256 | Format-List | Out-File "$build/environment.txt"
    Adb @('shell','getprop','ro.build.version.sdk') | Out-File -Append "$build/environment.txt"
    Adb @('shell','getprop','ro.product.cpu.abi') | Out-File -Append "$build/environment.txt"
    $installed = Installed-Base
    $installed | Out-File -Append "$build/environment.txt"
    Adb @('shell','dumpsys','package',$package) | Out-File -Append "$build/environment.txt"
    Adb @('pull',$installed,"$build/initial-installed.apk") | Out-Null
    $installedVersion = Apk-Identity "$build/initial-installed.apk" $package
    if ($installedVersion -cne $candidateVersion) { throw 'Installed target versionCode must match candidate' }
    if ((Apk-Signer "$build/initial-installed.apk") -cne $signer) { throw 'Installed target signer does not match test APK' }
    $present = Adb @('shell','pm','list','packages',$testPackage)
    if ($present -match 'package:dev\.antisplit\.completebench') { throw 'Test package already installed; refusing to replace it' }
    Stop-Target
    Bridge 'backup' "$build/prefs.tar"
    $backupReady = $true; $deviceTouched = $true
    $testInstalled = $true
    $testInstall = Adb @('install','-r',"$build/test.apk")
    if ($testInstall -notmatch '(?m)^Success\s*$') { throw 'Test install did not report Success' }
    $index = 0
    foreach ($variant in @('baseline','candidate','candidate','baseline')) {
        $index++; $apk = if ($variant -eq 'baseline') { $baseline } else { $candidate }
        Stop-Target
        $install = Adb @('install','-r',$apk)
        if ($install -notmatch '(?m)^Success\s*$') { throw 'APK install did not report Success' }
        # Each process starts with the same original settings, without changing user choices.
        Stop-Target
        Bridge 'restore' "$build/prefs.tar"
        $log = Adb @('shell','am','instrument','-w','-r','-e','warmups',"$Warmups",'-e','trials',"$Trials","$testPackage/dev.antisplit.completebench.CompleteMergeInstrumentation")
        $log | Out-File "$build/$index-$variant.log"
        if ($log -notmatch '(?m)^PASS complete merge benchmark\s*$' -or $log -notmatch 'INSTRUMENTATION_CODE: -1') { throw "Benchmark failed: $index-$variant" }
        $match = [regex]::Match($log, '(?m)^OUTPUT_FILE=([^\r\n]+)')
        if (-not $match.Success) { throw 'Missing output path' }
        $remoteOutput = $match.Groups[1].Value.Trim()
        $localOutput = "$build/$index-$variant.apk"
        # Cleanup is allowed even when an external output check fails.
        try {
            Bridge 'pull' $localOutput $remoteOutput
            Run "$bt/apksigner.bat" @('verify','--verbose',$localOutput) | Out-File "$build/$index-$variant-signature.txt"
            Run "$bt/zipalign.exe" @('-c','-P','16','4',$localOutput) | Out-File "$build/$index-$variant-alignment.txt"
        } finally { Bridge 'cleanup' $localOutput $remoteOutput }
    }
} catch { $failures.Add($_.ToString()) } finally {
    if ($deviceTouched) {
        # Independent restoration attempts: a failed command must not skip the next step.
        try { Stop-Target } catch { $failures.Add("Final stop: $_") }
        try {
            $restored = Adb @('install','-r',$candidate)
            if ($restored -notmatch '(?m)^Success\s*$') { throw 'Candidate restore did not report Success' }
            $restoredBase = Installed-Base
            $remoteHash = Adb @('shell',"sha256sum '$restoredBase'")
            $hm = [regex]::Match($remoteHash, '\A([0-9a-fA-F]{64})\s+')
            if (-not $hm.Success -or $hm.Groups[1].Value.ToLowerInvariant() -cne $candidateHash) { throw 'Restored installed base SHA256 does not match fixed candidate' }
            "PASS restored installed candidate sha256=$candidateHash path=$restoredBase" | Out-File -Append "$build/commands.log"
        } catch { $failures.Add("Candidate restore: $_") }
        if ($backupReady) {
            try { Stop-Target; Bridge 'restore' "$build/prefs.tar" }
            catch { $failures.Add("Preferences restore skipped or failed; retain backup for recovery: $_") }
        }
        if ($testInstalled) { try { Adb @('uninstall',$testPackage) } catch { $failures.Add("Test uninstall: $_") } }
    }
    Pop-Location
    "Artifacts and verified preferences backup retained: $build"
    if ($failures.Count) { $failures | Out-File "$build/failures.txt"; throw ($failures -join "`n") }
}
