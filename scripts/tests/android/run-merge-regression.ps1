param(
    [string]$Serial = 'emulator-5554',
    [string]$Sdk = "$env:LOCALAPPDATA/Android/Sdk",
    [string]$BuildTools = '36.0.0',
    [switch]$SkipBuild,
    [switch]$FixtureSetupOnly,
    [ValidateRange(1, 86400)][int]$InstrumentationTimeoutSeconds = 300,
    [ValidateSet('All', 'ErrorPresentation', 'UriSave', 'DensitySelection', 'MergeSmoke', 'VersionValidation', 'DocumentPath', 'ArchivePicker', 'UiFeedback', 'PickerAccessibility', 'StorageDenied')][string]$TestMode = 'All',
    [switch]$IsolatedDebug
)

# Run from Windows with a JDK on PATH. This installs the debug app and a test APK.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$dir = "$root/build/merge-integration"
$bt = "$Sdk/build-tools/$BuildTools"
$adb = "$Sdk/platform-tools/adb.exe"
$android = "$Sdk/platforms/android-36/android.jar"
$package = 'com.abdurazaaqmohammed.AntiSplit'
if ($IsolatedDebug) { $package += '.regression' }
$fixturePackage = 'dev.antisplit.regression.sample'
$fixtureInstalled = $false
$testAttempted = $false
$preferenceSnapshot = $null
$cleanupErrors = New-Object 'System.Collections.Generic.List[string]'
function Check { if ($LASTEXITCODE -ne 0) { throw "Command failed: $LASTEXITCODE" } }

# Use CLR callbacks, not PowerShell event handlers: output must drain while WaitForExit blocks.
if (-not ('MergeRegressionProcess' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Diagnostics;
using System.IO;
using System.Threading;
using System.Threading.Tasks;
public static class MergePreferenceProcess {
    public static int Run(string exe, string args, string input, string output, string error, int timeout) {
        using (Process p = new Process()) {
            p.StartInfo = new ProcessStartInfo(exe, args) { UseShellExecute = false, CreateNoWindow = true,
                RedirectStandardOutput = true, RedirectStandardError = true, RedirectStandardInput = true };
            using (FileStream dst = File.Create(output))
            using (FileStream err = File.Create(error)) {
                p.Start();
                Task stdout = p.StandardOutput.BaseStream.CopyToAsync(dst);
                Task stderr = p.StandardError.BaseStream.CopyToAsync(err);
                Task stdin = Task.Run(async () => {
                    try { if (!String.IsNullOrEmpty(input)) using (FileStream src = File.OpenRead(input))
                        await src.CopyToAsync(p.StandardInput.BaseStream); }
                    finally { p.StandardInput.Close(); }
                });
                try {
                    Stopwatch clock = Stopwatch.StartNew();
                    if (!p.WaitForExit(timeout)) throw new TimeoutException("Preference client timed out");
                    int left = Math.Max(0, timeout - (int)clock.ElapsedMilliseconds);
                    if (!Task.WaitAll(new Task[] { stdout, stderr, stdin }, left))
                        throw new TimeoutException("Preference streams timed out");
                    return p.ExitCode;
                } finally {
                    if (!p.HasExited) { p.Kill(); p.WaitForExit(2000); }
                }
            }
        }
    }
}
public sealed class MergeRegressionProcess : IDisposable {
    private readonly Process process = new Process();
    private readonly object gate = new object();
    private readonly StreamWriter log;
    private readonly ManualResetEvent stdoutDone = new ManualResetEvent(false);
    private readonly ManualResetEvent stderrDone = new ManualResetEvent(false);
    private bool disposed;
    public MergeRegressionProcess(string executable, string arguments, string path) {
        log = new StreamWriter(path, false, new System.Text.UTF8Encoding(false));
        log.AutoFlush = true;
        process.StartInfo = new ProcessStartInfo(executable, arguments) {
            UseShellExecute = false, CreateNoWindow = true,
            RedirectStandardOutput = true, RedirectStandardError = true
        };
        process.OutputDataReceived += (sender, e) => Receive(e.Data, stdoutDone);
        process.ErrorDataReceived += (sender, e) => Receive(e.Data, stderrDone);
        try {
            if (!process.Start()) throw new IOException("Process did not start");
            process.BeginOutputReadLine();
            process.BeginErrorReadLine();
        } catch { Dispose(); throw; }
    }
    private void Receive(string line, ManualResetEvent done) {
        lock (gate) {
            if (disposed) return;
            if (line == null) { done.Set(); return; }
            log.WriteLine(line);
            Console.WriteLine(line);
        }
    }
    public bool Wait(int milliseconds) {
        return process.WaitForExit(milliseconds);
    }
    public int ExitCode { get { return process.ExitCode; } }
    public bool Drain(int milliseconds) {
        Stopwatch elapsed = Stopwatch.StartNew();
        if (!stdoutDone.WaitOne(milliseconds)) return false;
        return stderrDone.WaitOne(Math.Max(0, milliseconds - (int)elapsed.ElapsedMilliseconds));
    }
    public void Dispose() {
        try {
            // Kill this client only, never adb's server or any unrelated process.
            if (!process.HasExited) { process.Kill(); process.WaitForExit(2000); }
        } catch (InvalidOperationException) { }
        finally {
            lock (gate) {
                disposed = true;
                log.Dispose();
            }
            process.Dispose();
            // Do not dispose event handles: a final asynchronous callback may still hold them.
        }
    }
}
'@
}

function Invoke-PreferenceCommand([string]$Command, [string]$Stem, [string]$InputPath = $null) {
    $arguments = "-s `"$Serial`" $Command"
    $inputFile = if ([string]::IsNullOrEmpty($InputPath)) { $null } else { $InputPath }
    $exitCode = [MergePreferenceProcess]::Run($adb, $arguments, $inputFile, "$Stem.out", "$Stem.err", 10000)
    "command=$Command exit=$exitCode" | Add-Content -Encoding UTF8 "$script:preferenceRun/commands.log"
    return $exitCode
}

function Get-PreferenceFile([string]$Name, [string]$Stem) {
    # Only inspect these two named preference files. Failure to inspect is never absence.
    $path = "shared_prefs/$Name"
    $probe = "if [ -e $path ] || [ -L $path ]; then test -f $path && test -r $path || exit 4; exit 0; fi; if [ -e shared_prefs ]; then test -d shared_prefs && test -r shared_prefs && test -x shared_prefs || exit 4; else test -r . && test -x . || exit 4; fi; exit 3"
    # shell-v2 propagates the remote status; -T preserves binary streams without a PTY.
    $code = Invoke-PreferenceCommand "shell -T run-as $package sh -c `"'$probe'`"" "$Stem-probe"
    if ($code -eq 3) { return @{ Name = $Name; Exists = $false } }
    if ($code -ne 0) { throw "Preference existence check failed: $Name; backup=$script:preferenceRun" }
    $code = Invoke-PreferenceCommand "shell -T run-as $package cat $path" $Stem
    if ($code -ne 0) { throw "Preference read failed: $Name; backup=$script:preferenceRun" }
    return @{ Name = $Name; Exists = $true; Path = "$Stem.out";
        Size = (Get-Item "$Stem.out").Length; Hash = (Get-FileHash -Algorithm SHA256 "$Stem.out").Hash }
}

function Save-TargetPreferences {
    $script:preferenceRun = "$dir/preference-backups/$([Guid]::NewGuid().ToString('N'))"
    New-Item -ItemType Directory -Path $script:preferenceRun | Out-Null
    if ((Invoke-PreferenceCommand "shell am force-stop $package" "$script:preferenceRun/stop-before") -ne 0) {
        throw 'Cannot stop target before preference snapshot'
    }
    $entries = @()
    foreach ($name in @('set.xml', 'set.xml.bak')) {
        $entry = Get-PreferenceFile $name "$script:preferenceRun/$name"
        ConvertTo-Json -InputObject $entry | Set-Content -Encoding UTF8 "$script:preferenceRun/$name-manifest.json"
        $check = Get-PreferenceFile $name "$script:preferenceRun/$name-verify-backup"
        if ($entry.Exists -ne $check.Exists -or ($entry.Exists -and ($entry.Hash -ne $check.Hash -or $entry.Size -ne $check.Size))) {
            throw "Preference snapshot changed during backup: $name"
        }
        $entries += $entry
    }
    ConvertTo-Json -InputObject $entries | Set-Content -Encoding UTF8 "$script:preferenceRun/manifest.json"
    return ,$entries
}

function Restore-TargetPreferences($Entries) {
    if ((Invoke-PreferenceCommand "shell am force-stop $package" "$script:preferenceRun/stop-restore") -ne 0) {
        throw "Cannot stop target for preference restore; backup=$script:preferenceRun"
    }
    $errors = New-Object 'System.Collections.Generic.List[string]'
    foreach ($entry in $Entries) {
        try {
            $name = $entry.Name
            if ($entry.Exists) {
                if ((Get-FileHash -Algorithm SHA256 $entry.Path).Hash -ne $entry.Hash) { throw 'Host backup hash changed' }
                $temp = "shared_prefs/.regression-$([Guid]::NewGuid().ToString('N')).tmp"
                $command = "mkdir -p shared_prefs && cat > $temp && chmod 600 $temp && mv -f $temp shared_prefs/$name"
                $code = Invoke-PreferenceCommand "shell -T run-as $package sh -c `"'$command'`"" "$script:preferenceRun/$name-restore" $entry.Path
            } else {
                $code = Invoke-PreferenceCommand "shell -T run-as $package rm -f shared_prefs/$name" "$script:preferenceRun/$name-restore"
            }
            if ($code -ne 0) { throw 'Restore command failed' }
            $check = Get-PreferenceFile $name "$script:preferenceRun/$name-restored"
            if ($entry.Exists -ne $check.Exists -or ($entry.Exists -and ($entry.Hash -ne $check.Hash -or $entry.Size -ne $check.Size))) {
                throw 'Restored bytes/existence do not match snapshot'
            }
            "restored=$name exists=$($entry.Exists) size=$($entry.Size) sha256=$($entry.Hash)" |
                Add-Content -Encoding UTF8 "$script:preferenceRun/restore.log"
        } catch { $errors.Add("$($entry.Name): $_") }
    }
    if ($errors.Count) { throw "Preference restore failed; backup=$script:preferenceRun; $($errors -join '; ')" }
}

function Invoke-BoundedDiagnostic([string]$Arguments, [string]$LogPath) {
    $client = $null
    try {
        $client = New-Object MergeRegressionProcess($adb, $Arguments, $LogPath)
        if ($client.Wait(5000)) {
            $drained = $client.Drain(1000)
            "adb $Arguments : exit=$($client.ExitCode), outputDrained=$drained" | Add-Content -Encoding UTF8 "$dir/instrumentation-command.log"
        } else {
            "adb $Arguments : diagnostic timed out after 5s" | Add-Content -Encoding UTF8 "$dir/instrumentation-command.log"
        }
    } catch {
        try { "adb $Arguments : diagnostic failed: $_" | Add-Content -Encoding UTF8 "$dir/instrumentation-command.log" } catch { }
    } finally {
        if ($null -ne $client) { try { $client.Dispose() } catch { } }
    }
}

function Invoke-MergeInstrumentation {
    $arguments = "-s `"$Serial`" shell am instrument -w -e testMode $TestMode dev.antisplit.regression/dev.antisplit.regression.MergeBatchTest"
    "adb $arguments ; timeoutSeconds=$InstrumentationTimeoutSeconds ; started=$([DateTime]::UtcNow.ToString('o'))" |
        Set-Content -Encoding UTF8 "$dir/instrumentation-command.log"
    $client = $null
    try {
        $client = New-Object MergeRegressionProcess($adb, $arguments, "$dir/device-test.log")
        if (-not $client.Wait($InstrumentationTimeoutSeconds * 1000)) {
            try {
                try { "instrumentation TIMEOUT after ${InstrumentationTimeoutSeconds}s" | Add-Content -Encoding UTF8 "$dir/instrumentation-command.log" } catch { }
                Invoke-BoundedDiagnostic "-s `"$Serial`" shell dumpsys activity activities" "$dir/timeout-activities.log"
                Invoke-BoundedDiagnostic "-s `"$Serial`" shell pidof $package" "$dir/timeout-pid.log"
                $targetPid = ''
                $pidText = Get-Content -Raw "$dir/timeout-pid.log" -ErrorAction SilentlyContinue
                if ($null -ne $pidText) { $targetPid = ([string]$pidText).Trim() }
                if ($targetPid -match '^\d+$') {
                    Invoke-BoundedDiagnostic "-s `"$Serial`" shell run-as $package kill -3 $targetPid" "$dir/timeout-signal.log"
                }
                Invoke-BoundedDiagnostic "-s `"$Serial`" logcat -d -t 1500" "$dir/timeout-logcat.log"
            } catch {
                try { "Timeout diagnostics failed: $_" | Add-Content -Encoding UTF8 "$dir/instrumentation-command.log" } catch { }
            } finally {
                try { Invoke-BoundedDiagnostic "-s `"$Serial`" shell am force-stop $package" "$dir/timeout-force-stop.log" } catch { }
            }
            throw "Instrumentation timed out after ${InstrumentationTimeoutSeconds}s. See $dir/device-test.log and $dir/timeout-*.log"
        }
        $drained = $client.Drain(2000)
        "instrumentation exit=$($client.ExitCode), outputDrained=$drained ; finished=$([DateTime]::UtcNow.ToString('o'))" |
            Add-Content -Encoding UTF8 "$dir/instrumentation-command.log"
        if ($client.ExitCode -ne 0 -or -not $drained) { throw "Instrumentation client failed or output did not drain. See $dir/instrumentation-command.log" }
        $expectedMarker = if ($TestMode -eq 'PickerAccessibility') { '^PASS picker accessibility and base selection checks$' } elseif ($TestMode -eq 'UiFeedback') { '^PASS UiFeedback checks$' } elseif ($TestMode -eq 'ErrorPresentation') { '^PASS error presentation checks$' } elseif ($TestMode -eq 'UriSave') { '^PASS uri save checks$' } elseif ($TestMode -eq 'DensitySelection') { '^PASS density selection checks$' } elseif ($TestMode -eq 'MergeSmoke') { '^PASS core merge smoke checks$' } elseif ($TestMode -eq 'VersionValidation') { '^PASS version validation checks$' } elseif ($TestMode -eq 'DocumentPath') { '^PASS document path checks$' } elseif ($TestMode -eq 'ArchivePicker') { '^PASS archive picker launch checks$' } else { '^PASS all merge/save integration checks$' }
        if ($TestMode -eq 'StorageDenied') { $expectedMarker = '^PASS denied storage access preserves save selection$' }
        if (-not (Select-String -Quiet -Path "$dir/device-test.log" -Pattern $expectedMarker)) {
            throw "Device regression failed. See $dir/device-test.log"
        }
    } finally {
        if ($null -ne $client) { try { $client.Dispose() } catch { } }
    }
}

Push-Location $root
try {
    $needsArchiveFixtures = $FixtureSetupOnly -or $TestMode -in @('All', 'MergeSmoke', 'DensitySelection', 'VersionValidation')
    $needsInstalledFixture = $FixtureSetupOnly -or $TestMode -eq 'All'
    if ($needsInstalledFixture) {
    $existing = & $adb -s $Serial shell pm list packages $fixturePackage
    Check
    if ($existing -contains "package:$fixturePackage") { throw "Refusing to replace existing fixture package $fixturePackage" }
    }
    if (-not $SkipBuild -and -not $FixtureSetupOnly) {
        $gradleArgs = @(':app:assembleDebug', '--console=plain')
        if ($IsolatedDebug) { $gradleArgs += '-PisolatedDebug' }
        & ./gradlew.bat @gradleArgs
        Check
    }
    # Never package assets left by a previous mode or run.
    $assets = "$dir/assets-$([Guid]::NewGuid().ToString('N'))"
    New-Item -ItemType Directory -Force "$dir/classes", "$dir/dex", "$assets" | Out-Null
    $appClasses = "$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
    if ($needsArchiveFixtures) {
    New-Item -ItemType Directory -Force "$dir/modules" | Out-Null
    $hostAndroid = "$Sdk/platforms/android-28/android.jar"
    New-Item -ItemType Directory -Force "$dir/fixture-classes" | Out-Null
    $savedPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        & javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$appClasses;$hostAndroid" -d "$dir/fixture-classes" scripts/tests/android/ResourceFixture.java
        $compileExit = $LASTEXITCODE
    } finally { $ErrorActionPreference = $savedPreference }
    if ($compileExit -ne 0) { throw "Fixture javac failed ($compileExit)" }
    # Build our own small, code-free split APKs. No downloaded fixture is needed.
    foreach ($split in @('', 'config.en')) {
        $attribute = if ($split) { 'split="config.en"' } else { '' }
        $name = if ($split) { $split } else { 'base' }
        @"
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.antisplit.regression.sample" android:versionCode="1" android:versionName="1.0" $attribute><uses-sdk android:minSdkVersion="21" android:targetSdkVersion="31"/><application android:label="Merge sample" android:hasCode="false"/></manifest>
"@ | Set-Content -Encoding UTF8 "$dir/AndroidManifest.xml"
        & "$bt/aapt.exe" package -f -M "$dir/AndroidManifest.xml" -I $android -F "$dir/modules/$name.apk"
        Check
        & java -cp "$dir/fixture-classes;$appClasses;$hostAndroid" ResourceFixture "$dir/resources.arsc" $name; Check
        Push-Location $dir
        try { & "$bt/aapt.exe" add "$dir/modules/$name.apk" resources.arsc; Check } finally { Pop-Location }
    }
    # Exercise compressed native input through merge, direct STORED writing, and signing.
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::Open("$dir/modules/config.en.apk", [IO.Compression.ZipArchiveMode]::Update)
    try {
        $entry = $zip.CreateEntry('lib/x86_64/libregression.so', [IO.Compression.CompressionLevel]::Optimal)
        $stream = $entry.Open()
        try {
            $payload = New-Object byte[] (256 * 1024)
            for ($i = 0; $i -lt $payload.Length; $i++) { $payload[$i] = [byte]($i % 251) }
            $stream.Write($payload, 0, $payload.Length)
        } finally { $stream.Dispose() }
        # Unlike native libraries, this asset should follow an explicit compression level.
        $entry = $zip.CreateEntry('assets/compression.bin', [IO.Compression.CompressionLevel]::Optimal)
        $stream = $entry.Open()
        try { $stream.Write($payload, 0, $payload.Length) } finally { $stream.Dispose() }
    } finally { $zip.Dispose() }
    Compress-Archive -Force -Path "$dir/modules/base.apk", "$dir/modules/config.en.apk" -DestinationPath "$dir/Sample.zip"
    Move-Item -Force "$dir/Sample.zip" "$assets/Sample.apks"
    # Keep the feature fixture separate from the baseline archive and installed splits.
    @'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.antisplit.regression.sample" android:versionCode="1" android:versionName="1.0" split="feature_camera"><uses-sdk android:minSdkVersion="21" android:targetSdkVersion="31"/><application android:hasCode="false"/></manifest>
'@ | Set-Content -Encoding UTF8 "$dir/AndroidManifest.xml"
    & "$bt/aapt.exe" package -f -M "$dir/AndroidManifest.xml" -I $android -F "$dir/modules/split_feature_camera.apk"
    Check
    & java -cp "$dir/fixture-classes;$appClasses;$hostAndroid" ResourceFixture "$dir/resources.arsc" feature
    Check
    Push-Location $dir
    try { & "$bt/aapt.exe" add "$dir/modules/split_feature_camera.apk" resources.arsc; Check } finally { Pop-Location }
    Compress-Archive -Force -Path "$dir/modules/base.apk", "$dir/modules/config.en.apk", "$dir/modules/split_feature_camera.apk" -DestinationPath "$dir/Feature.zip"
    Move-Item -Force "$dir/Feature.zip" "$assets/Feature.apks"
    foreach ($density in @('hdpi', 'nodpi', 'anydpi', 'xxhdpi')) {
        @"
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.antisplit.regression.sample" android:versionCode="1" android:versionName="1.0" split="config.$density"><uses-sdk android:minSdkVersion="21" android:targetSdkVersion="31"/><application android:hasCode="false"/></manifest>
"@ | Set-Content -Encoding UTF8 "$dir/AndroidManifest.xml"
        & "$bt/aapt.exe" package -f -M "$dir/AndroidManifest.xml" -I $android -F "$dir/modules/config.$density.apk"
        Check
        & java -cp "$dir/fixture-classes;$appClasses;$hostAndroid" ResourceFixture "$dir/resources.arsc" "density-$density"
        Check
        Push-Location $dir
        try { & "$bt/aapt.exe" add "$dir/modules/config.$density.apk" resources.arsc; Check } finally { Pop-Location }
    }
    $densityZip = [IO.Compression.ZipFile]::Open("$assets/Density.apks", [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($name in @('base.apk', 'config.hdpi.apk', 'config.nodpi.apk', 'config.anydpi.apk', 'config.xxhdpi.apk')) {
            $entryName = if ($name -eq 'config.xxhdpi.apk') { "feature/$name" } else { $name }
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($densityZip, "$dir/modules/$name", $entryName) | Out-Null
        }
    } finally { $densityZip.Dispose() }
    New-Item -ItemType Directory -Force "$dir/versions" | Out-Null
    $versions = @(
        @('base-major1', '', '7', 'android:versionCodeMajor="1"'),
        @('split-major2', 'config.test', '7', 'android:versionCodeMajor="2"'),
        @('split-major1', 'config.test', '7', 'android:versionCodeMajor="1"'),
        @('base-absent', '', '7', ''),
        @('split-zero', 'config.test', '7', 'android:versionCodeMajor="0"'),
        @('split-low8', 'config.test', '8', 'android:versionCodeMajor="1"'),
        @('split-unnamespaced', 'config.test', '7', 'versionCodeMajor="2"'),
        @('base-highbit', '', '7', 'android:versionCodeMajor="0x80000000"'),
        @('split-highbit', 'config.test', '7', 'android:versionCodeMajor="0x80000000"'),
        @('split-hex1', 'config.test', '7', 'android:versionCodeMajor="0x1"'),
        @('base-lowhex7', '', '0x7', 'android:versionCodeMajor="1"'),
        @('split-lowhex7', 'config.test', '0x7', 'android:versionCodeMajor="1"'),
        @('split-lowhex8', 'config.test', '0x8', 'android:versionCodeMajor="1"'),
        @('base-lowabsent', '', '', 'android:versionCodeMajor="1"'),
        @('split-lowabsent', 'config.test', '', 'android:versionCodeMajor="1"'),
        @('base-lowzero', '', '0', 'android:versionCodeMajor="1"'),
        @('split-lowhexzero', 'config.test', '0x0', 'android:versionCodeMajor="1"')
    )
    foreach ($v in $versions) {
        $splitAttribute = if ($v[1]) { 'split="' + $v[1] + '"' } else { '' }
        $lowAttribute = if ($v[2] -ne '') { 'android:versionCode="' + $v[2] + '"' } else { '' }
        @"
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.antisplit.regression.versions" $lowAttribute $($v[3]) $splitAttribute><uses-sdk android:minSdkVersion="21" android:targetSdkVersion="31"/><application android:hasCode="false"/></manifest>
"@ | Set-Content -Encoding UTF8 "$dir/AndroidManifest.xml"
        & "$bt/aapt.exe" package -f -M "$dir/AndroidManifest.xml" -I $android -F "$dir/versions/$($v[0]).apk"
        Check
        Copy-Item "$dir/versions/$($v[0]).apk" "$assets/version-$($v[0]).apk" -Force
    }
    Compress-Archive -Force -Path "$dir/versions/base-major1.apk", "$dir/versions/split-major2.apk" -DestinationPath "$dir/MajorMismatch.zip"
    Move-Item -Force "$dir/MajorMismatch.zip" "$assets/MajorMismatch.apks"
    }
    if ($needsInstalledFixture) {
    # Sign only local fixtures. No fixture component executes code or loads its marker library.
    "Fixture setup on $Serial ($fixturePackage)" | Out-File "$dir/fixture-setup.log"
    foreach ($name in @('base', 'config.en')) {
        $zip = [IO.Compression.ZipFile]::Open("$dir/modules/$name.apk", [IO.Compression.ZipArchiveMode]::Update)
        try {
            $entry = $zip.GetEntry('resources.arsc')
            $memory = New-Object IO.MemoryStream
            $input = $entry.Open()
            try { $input.CopyTo($memory) } finally { $input.Dispose() }
            [IO.File]::WriteAllBytes("$dir/resources.arsc", $memory.ToArray())
            $memory.Dispose()
        } finally { $zip.Dispose() }
        # Windows PowerShell's ZipArchive NoCompression still uses DEFLATE. jar uf0 uses STORED.
        & jar uf0 "$dir/modules/$name.apk" -C "$dir" resources.arsc
        Check
        & "$bt/zipalign.exe" -f 4 "$dir/modules/$name.apk" "$dir/$name-aligned.apk" 2>&1 | Tee-Object -Append "$dir/fixture-setup.log"
        Check
        "apksigner sign $name.apk" | Tee-Object -Append "$dir/fixture-setup.log"
        & "$bt/apksigner.bat" sign --ks "$env:USERPROFILE/.android/debug.keystore" --ks-pass pass:android --out "$dir/$name-signed.apk" "$dir/$name-aligned.apk" 2>&1 | Tee-Object -Append "$dir/fixture-setup.log"
        Check
    }
    "adb -s $Serial install-multiple -r base-signed.apk config.en-signed.apk" | Tee-Object -Append "$dir/fixture-setup.log"
    $savedPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $installOutput = & $adb -s $Serial install-multiple -r "$dir/base-signed.apk" "$dir/config.en-signed.apk" 2>&1
        $installExit = $LASTEXITCODE
    } finally { $ErrorActionPreference = $savedPreference }
    $installOutput | Out-File "$dir/fixture-install.log"
    $installOutput | Tee-Object -Append "$dir/fixture-setup.log"
    if ($installExit -ne 0) { throw "Fixture install failed ($installExit). See $dir/fixture-install.log" }
    $fixtureInstalled = $true
    }
    if ($FixtureSetupOnly) { return }
    @"
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.antisplit.regression"><uses-sdk android:minSdkVersion="21" android:targetSdkVersion="31"/><application android:label="Merge regression"><provider android:name="dev.antisplit.regression.MetadataFailureProvider" android:authorities="dev.antisplit.regression.metadata" android:exported="true" android:grantUriPermissions="true"/></application><instrumentation android:name="dev.antisplit.regression.MergeBatchTest" android:targetPackage="$package"/></manifest>
"@ | Set-Content -Encoding UTF8 "$dir/AndroidManifest.xml"
    # Windows PowerShell treats native stderr notes as errors under Stop.
    # Keep diagnostics visible, but use the native exit code for success.
    $savedPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        javac -encoding UTF-8 --release 8 -Xlint:-options -cp $android -d "$dir/classes" scripts/tests/android/MergeBatchTest.java scripts/tests/android/MetadataFailureProvider.java scripts/tests/android/InstallLaunchTest.java scripts/tests/android/StorageSettingsTest.java scripts/tests/android/ExternalActionsTest.java scripts/tests/android/UpdateLifecycleTest.java scripts/tests/android/ErrorPresentationTest.java scripts/tests/android/UiFeedbackTest.java scripts/tests/android/PickerAccessibilityTest.java scripts/tests/android/SplitPickerSelectionTest.java scripts/tests/android/UriSaveTest.java scripts/tests/android/VersionValidationTest.java scripts/tests/android/DocumentPathTest.java scripts/tests/android/ArchivePickerTest.java scripts/tests/android/MergeProbeDeadline.java
        $compileExit = $LASTEXITCODE
    } finally { $ErrorActionPreference = $savedPreference }
    if ($compileExit -ne 0) { throw "Instrumentation javac failed ($compileExit)" }
    jar cf "$dir/test.jar" -C "$dir/classes" .
    Check
    $savedPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        & "$bt/d8.bat" --lib $android --min-api 21 --output "$dir/dex" "$dir/test.jar"
        $dexExit = $LASTEXITCODE
    } finally { $ErrorActionPreference = $savedPreference }
    if ($dexExit -ne 0) { throw "Instrumentation d8 failed ($dexExit)" }
    & "$bt/aapt.exe" package -f -M "$dir/AndroidManifest.xml" -I $android -A "$assets" -F "$dir/test-unsigned.apk"
    Check
    Push-Location "$dir/dex"
    try { & "$bt/aapt.exe" add "$dir/test-unsigned.apk" classes.dex; Check } finally { Pop-Location }
    & "$bt/apksigner.bat" sign --ks "$env:USERPROFILE/.android/debug.keystore" --ks-pass pass:android --out "$dir/test.apk" "$dir/test-unsigned.apk"
    Check
    # Both variants use the same output path. Keep the checked APK unchanged through install.
    $appApk = "$root/app/build/outputs/apk/debug/app-debug.apk"
    $apkStream = [IO.File]::OpenRead($appApk)
    try {
        $badging = & "$bt/aapt.exe" dump badging $appApk
        Check
        if (($badging -join "`n") -cnotmatch "(?m)^package: name='([^']+)'" -or $Matches[1] -cne $package) {
            throw "Refusing to install $appApk. Expected package '$package'. Rebuild with the selected debug mode."
        }
        & $adb -s $Serial install -r $appApk
        Check
    } finally { $apkStream.Dispose() }
    $testAttempted = $true
    & $adb -s $Serial install -r "$dir/test.apk"
    Check
    $permission = & $adb -s $Serial shell appops get $package MANAGE_EXTERNAL_STORAGE
    Check
    $mode = 'default'
    if (($permission -join "`n") -match 'MANAGE_EXTERNAL_STORAGE:\s*(allow|ignore|deny|default|foreground)') { $mode = $Matches[1] }
    try {
        $testPermission = if ($TestMode -eq 'StorageDenied') { 'ignore' } else { 'allow' }
        & $adb -s $Serial shell appops set $package MANAGE_EXTERNAL_STORAGE $testPermission
        Check
        $preferenceSnapshot = Save-TargetPreferences
        Invoke-MergeInstrumentation
    } finally {
        try {
            if ($null -ne $preferenceSnapshot) { Restore-TargetPreferences $preferenceSnapshot }
        } catch { $cleanupErrors.Add([string]$_) }
        try {
            & $adb -s $Serial shell appops set $package MANAGE_EXTERNAL_STORAGE $mode
            Check
        } catch { $cleanupErrors.Add("Appops restore: $_") }
    }
} finally {
    $originalError = $_
    try { if ($testAttempted) { & $adb -s $Serial uninstall dev.antisplit.regression; Check } }
    catch { $cleanupErrors.Add("Instrumentation uninstall: $_") }
    try { if ($fixtureInstalled) { & $adb -s $Serial uninstall $fixturePackage 2>&1 | Tee-Object "$dir/fixture-cleanup.log"; Check } }
    catch { $cleanupErrors.Add("Fixture uninstall: $_") }
    Pop-Location
    if ($cleanupErrors.Count) {
        $cleanupErrors | Out-File -Encoding UTF8 "$dir/cleanup-errors.log"
        throw "Cleanup failed: $($cleanupErrors -join '; '); original error=$originalError"
    }
}
