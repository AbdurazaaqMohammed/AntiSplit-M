param(
    [string]$Serial = 'emulator-5554',
    [string]$Sdk = "$env:LOCALAPPDATA/Android/Sdk",
    [string]$BuildTools = '36.0.0',
    [switch]$SkipBuild,
    [switch]$FixtureSetupOnly
)

# Run from Windows with a JDK on PATH. This installs the debug app and a test APK.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$dir = "$root/build/merge-integration"
$bt = "$Sdk/build-tools/$BuildTools"
$adb = "$Sdk/platform-tools/adb.exe"
$android = "$Sdk/platforms/android-36/android.jar"
$package = 'com.abdurazaaqmohammed.AntiSplit'
$fixturePackage = 'dev.antisplit.regression.sample'
$fixtureInstalled = $false
$testAttempted = $false
function Check { if ($LASTEXITCODE -ne 0) { throw "Command failed: $LASTEXITCODE" } }

Push-Location $root
try {
    $existing = & $adb -s $Serial shell pm list packages $fixturePackage
    Check
    if ($existing -contains "package:$fixturePackage") { throw "Refusing to replace existing fixture package $fixturePackage" }
    if (-not $SkipBuild -and -not $FixtureSetupOnly) { & ./gradlew.bat :app:assembleDebug --console=plain; Check }
    New-Item -ItemType Directory -Force "$dir/classes", "$dir/dex", "$dir/assets", "$dir/modules" | Out-Null
    $appClasses = "$root/app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
    $hostAndroid = "$Sdk/platforms/android-28/android.jar"
    New-Item -ItemType Directory -Force "$dir/fixture-classes" | Out-Null
    & javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$appClasses;$hostAndroid" -d "$dir/fixture-classes" scripts/tests/android/ResourceFixture.java; Check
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
    } finally { $zip.Dispose() }
    Compress-Archive -Force -Path "$dir/modules/base.apk", "$dir/modules/config.en.apk" -DestinationPath "$dir/Sample.zip"
    Move-Item -Force "$dir/Sample.zip" "$dir/assets/Sample.apks"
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
    Move-Item -Force "$dir/Feature.zip" "$dir/assets/Feature.apks"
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
    if ($FixtureSetupOnly) { return }
    @'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.antisplit.regression"><uses-sdk android:minSdkVersion="21" android:targetSdkVersion="31"/><application android:label="Merge regression"><provider android:name="dev.antisplit.regression.MetadataFailureProvider" android:authorities="dev.antisplit.regression.metadata" android:exported="true" android:grantUriPermissions="true"/></application><instrumentation android:name="dev.antisplit.regression.MergeBatchTest" android:targetPackage="com.abdurazaaqmohammed.AntiSplit"/></manifest>
'@ | Set-Content -Encoding UTF8 "$dir/AndroidManifest.xml"
    javac -encoding UTF-8 --release 8 -Xlint:-options -cp $android -d "$dir/classes" scripts/tests/android/MergeBatchTest.java scripts/tests/android/MetadataFailureProvider.java scripts/tests/android/InstallLaunchTest.java
    Check
    jar cf "$dir/test.jar" -C "$dir/classes" .
    Check
    & "$bt/d8.bat" --lib $android --min-api 21 --output "$dir/dex" "$dir/test.jar"
    Check
    & "$bt/aapt.exe" package -f -M "$dir/AndroidManifest.xml" -I $android -A "$dir/assets" -F "$dir/test-unsigned.apk"
    Check
    Push-Location "$dir/dex"
    try { & "$bt/aapt.exe" add "$dir/test-unsigned.apk" classes.dex; Check } finally { Pop-Location }
    & "$bt/apksigner.bat" sign --ks "$env:USERPROFILE/.android/debug.keystore" --ks-pass pass:android --out "$dir/test.apk" "$dir/test-unsigned.apk"
    Check
    & $adb -s $Serial install -r app/build/outputs/apk/debug/app-debug.apk
    Check
    $testAttempted = $true
    & $adb -s $Serial install -r "$dir/test.apk"
    Check
    $permission = & $adb -s $Serial shell appops get $package MANAGE_EXTERNAL_STORAGE
    Check
    $mode = 'default'
    if (($permission -join "`n") -match 'MANAGE_EXTERNAL_STORAGE:\s*(allow|ignore|deny|default|foreground)') { $mode = $Matches[1] }
    try {
        & $adb -s $Serial shell appops set $package MANAGE_EXTERNAL_STORAGE allow
        Check
        & $adb -s $Serial shell am force-stop $package
        Check
        & $adb -s $Serial shell am instrument -w dev.antisplit.regression/dev.antisplit.regression.MergeBatchTest | Tee-Object "$dir/device-test.log"
        Check
        if (-not (Select-String -Quiet -Path "$dir/device-test.log" -Pattern '^PASS all merge/save integration checks$')) {
            throw "Device regression failed. See $dir/device-test.log"
        }
    } finally {
        & $adb -s $Serial shell appops set $package MANAGE_EXTERNAL_STORAGE $mode
    }
} finally {
    if ($testAttempted) { & $adb -s $Serial uninstall dev.antisplit.regression }
    if ($fixtureInstalled) {
        & $adb -s $Serial uninstall $fixturePackage 2>&1 | Tee-Object "$dir/fixture-cleanup.log"
    }
    Pop-Location
}
