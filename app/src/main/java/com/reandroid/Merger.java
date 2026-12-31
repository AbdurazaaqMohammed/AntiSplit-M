/*
 *  Copyright (C) 2022 github.com/REAndroid
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.reandroid;

import android.app.Activity;
import android.annotation.SuppressLint;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Build;

import androidx.core.content.FileProvider;
import androidx.appcompat.app.AlertDialog;

import com.abdurazaaqmohammed.AntiSplit.R;
import com.abdurazaaqmohammed.AntiSplit.main.MyAPKLogger;
import com.abdurazaaqmohammed.utils.DeviceSpecsUtil;
import com.abdurazaaqmohammed.utils.SignUtil;
import com.abdurazaaqmohammed.utils.SplitArchive;
import com.android.apksig.internal.apk.v1.V1SchemeSigner;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.reandroid.apk.ApkBundle;
import com.reandroid.apk.ApkModule;
import com.reandroid.apkeditor.common.AndroidManifestHelper;
import com.reandroid.app.AndroidManifest;
import com.reandroid.archive.InputSource;
import com.reandroid.archive.ZipEntryMap;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlElement;
import com.reandroid.arsc.container.SpecTypePair;
import com.reandroid.arsc.model.ResourceEntry;
import com.reandroid.arsc.value.Entry;
import com.reandroid.arsc.value.ResValue;
import com.reandroid.arsc.value.ValueType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class Merger {

    private static final long PAIRIP_DIALOG_TIMEOUT_MINUTES = 10;
    private static final String PAIRIP_LIBRARY = "/libpairipcore.so";

    private final File workingDirectory;
    private final DeviceSpecsUtil deviceSpecs;
    private final Activity activity;
    private final Resources resources;
    private final MyAPKLogger logger;
    private final int compressionLevel;

    private Uri signedApkUri;

    public Merger(File workingDirectory, DeviceSpecsUtil deviceSpecs, Activity activity, Resources resources,
            MyAPKLogger logger, int compressionLevel) {
        this.workingDirectory = workingDirectory;
        this.deviceSpecs = deviceSpecs;
        this.activity = activity;
        this.resources = resources;
        this.logger = logger;
        this.compressionLevel = compressionLevel;
    }

    public Uri getSignedApkUri() {
        return signedApkUri;
    }

    public File run(Uri splitApkUri, List<String> splitsToNotInclude, boolean signApk,
            boolean force) throws Exception {
        logger.logMessage(R.string.searching);
        try (ApkBundle bundle = new ApkBundle(compressionLevel)) {
            bundle.setAPKLogger(logger);
            if (splitApkUri == null) {
                bundle.loadApkDirectory(workingDirectory);
            } else {
                loadArchive(splitApkUri, splitsToNotInclude, bundle);
            }
            return run(bundle, signApk, force);
        }
    }

    public File run(ApkBundle bundle, boolean signApk, boolean force) throws Exception {
        logger.logMessage("Found modules: " + bundle.getApkModuleList().size());

        validateModules(bundle, force);
        signedApkUri = null;
        boolean sign = signApk;
        if (containsPairipIntegrity(bundle)) {
            if (!confirmPairipWarning())
                return null;
            sign = false;
        }

        File mergedApk = mergeAndSanitize(bundle, force);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        return sign ? sign(mergedApk) : mergedApk;
    }

    private void validateModules(ApkBundle bundle, boolean force) throws IOException {
        String packageName = null;
        Integer version = null;
        int versionMajor = 0;
        boolean base = false;
        java.util.Set<String> splits = new java.util.HashSet<>();
        for (ApkModule module : bundle.getApkModuleList()) {
            AndroidManifestBlock manifest = module.getAndroidManifest();
            if (manifest == null || manifest.getPackageName() == null)
                throw new java.util.zip.ZipException("Missing APK manifest");
            if (!force && packageName != null && (!packageName.equals(manifest.getPackageName())
                    || !java.util.Objects.equals(version, versionCode(manifest))
                    || versionMajor != versionCodeMajor(manifest)))
                throw new SplitArchive.Failure(SplitArchive.Problem.MIXED);
            packageName = manifest.getPackageName();
            version = versionCode(manifest);
            versionMajor = versionCodeMajor(manifest);
            if (!splits.add(manifest.getSplit()))
                throw new SplitArchive.Failure(SplitArchive.Problem.MIXED);
            if (!manifest.isSplit())
                base = true;
        }
        if (!base)
            throw new SplitArchive.Failure(SplitArchive.Problem.MISSING_BASE);
    }

    private static Integer versionCode(AndroidManifestBlock manifest) {
        ResXmlElement element = manifest.getManifestElement();
        if (element == null) return null;
        ResXmlAttribute attribute = element.searchAttributeByResourceId(android.R.attr.versionCode);
        // Preserve absence separately from an explicit zero, regardless of integer encoding.
        if (attribute == null || (attribute.getValueType() != ValueType.DEC
                && attribute.getValueType() != ValueType.HEX)) return null;
        return attribute.getData();
    }

    @SuppressLint("InlinedApi")
    private static int versionCodeMajor(AndroidManifestBlock manifest) {
        ResXmlElement element = manifest.getManifestElement();
        if (element == null) return 0;
        // Compile-time resource ID, not an API 28 runtime call: safe for API 19 parsing.
        ResXmlAttribute attribute = element.searchAttributeByResourceId(android.R.attr.versionCodeMajor);
        // Binary XML can encode the integer major component as DEC or HEX.
        if (attribute == null || (attribute.getValueType() != ValueType.DEC
                && attribute.getValueType() != ValueType.HEX)) return 0;
        return attribute.getData();
    }

    private void loadArchive(Uri splitApkUri, List<String> splitsToNotInclude, ApkBundle bundle)
            throws IOException {
        try (SplitArchive archive = deviceSpecs.takeArchive(splitApkUri)) {
            archive.extract(workingDirectory, keepArchitectureSplit(archive.names(), splitsToNotInclude));
        }
        bundle.loadApkDirectory(workingDirectory);
    }

    /**
     * Native libraries live exclusively in the architecture split. If all ABI
     * splits were deselected, the merged APK would have no lib/ directory and the
     * app would crash at runtime with "couldn't find DSO to load". Re-include the
     * best matching ABI's splits, including feature modules, so native code is
     * never silently lost.
     */
    private List<String> keepArchitectureSplit(List<String> entries, List<String> excludedSplits) {
        if (excludedSplits == null)
            return null;
        List<String> archSplits = new ArrayList<>();
        boolean foundConfig = false;
        for (String name : entries) {
            // Only use ambiguous feature aliases if there are no explicit ABI configs.
            if (DeviceSpecsUtil.isArchitectureConfig(name)) {
                if (!foundConfig) archSplits.clear();
                foundConfig = true;
                archSplits.add(name);
            } else if (!foundConfig && DeviceSpecsUtil.isArchitecture(name)) {
                archSplits.add(name);
            }
        }
        if (archSplits.isEmpty())
            return excludedSplits;
        for (String split : archSplits) {
            if (!excludedSplits.contains(split))
                return excludedSplits;
        }
        String keep = DeviceSpecsUtil.bestArchitectureSplit(archSplits);
        if (keep == null)
            return excludedSplits;
        String keepAbi = DeviceSpecsUtil.extractAbi(keep);
        logger.logMessage("Keeping architecture split for native libraries: " + keep);
        List<String> result = new ArrayList<>(excludedSplits);
        for (int i = result.size() - 1; i >= 0; i--) {
            if (keepAbi.equals(DeviceSpecsUtil.extractAbi(result.get(i))))
                result.remove(i);
        }
        return result;
    }

    private File mergeAndSanitize(ApkBundle bundle, boolean force) throws Exception {
        try (ApkModule mergedModule = bundle.mergeModules(!force)) {
            // Input signatures describe the individual splits, not this new APK.
            mergedModule.setApkSignatureBlock(null);
            mergedModule.getZipEntryMap().removeIf(source -> {
                String path = source.getAlias();
                return path.startsWith("META-INF/") && !path.endsWith("/")
                        && !V1SchemeSigner.isJarEntryDigestNeededInManifest(path);
            });
            ensureNativeLibraries(mergedModule, bundle);
            if (mergedModule.hasAndroidManifest())
                sanitizeManifest(mergedModule);

            logger.logMessage(R.string.saving);
            File mergedApk = new File(workingDirectory,
                    "merged_" + System.currentTimeMillis() + ".apk");
            mergedModule.writeApk(mergedApk);
            return mergedApk;
        }
    }

    /** Defensive check: copy over any .so that the merge did not carry across. */
    private void ensureNativeLibraries(ApkModule merged, ApkBundle bundle) {
        int restored = 0;
        for (ApkModule module : bundle.getApkModuleList()) {
            for (InputSource source : module.listNativeLibraryFiles()) {
                String alias = source.getAlias();
                if (merged.getZipEntryMap().contains(alias))
                    continue;
                merged.getZipEntryMap().add(source);
                restored++;
            }
        }
        if (restored > 0)
            logger.logMessage("Restored " + restored + " native libraries");
    }

    private File sign(File unsignedApk) {
        logger.logMessage(R.string.signing);
        File signedApk = new File(workingDirectory,
                "signed_" + System.currentTimeMillis() + ".apk");
        try {
            SignUtil.signDebugKey(activity, unsignedApk, signedApk);
            signedApkUri = FileProvider.getUriForFile(activity,
                    activity.getPackageName() + ".fileprovider", signedApk);
            if (!unsignedApk.delete())
                logger.logMessage("Unable to delete unsigned APK");
            return signedApk;
        } catch (Exception e) {
            if (Thread.currentThread().isInterrupted()) return null;
            logger.logMessage(R.string.sign_failed);
            com.abdurazaaqmohammed.utils.UiFeedback.show(activity, R.string.sign_failed);
            logger.logMessage(e.toString());
            signedApk.delete();
            return unsignedApk;
        }
    }

    private boolean containsPairipIntegrity(ApkBundle bundle) {
        for (ApkModule module : bundle.getApkModuleList()) {
            for (String abi : supportedAbis()) {
                if (module.containsFile("lib/" + abi + PAIRIP_LIBRARY))
                    return true;
            }
        }
        return false;
    }

    private boolean confirmPairipWarning() throws InterruptedException {
        if (activity.isFinishing() || activity.isDestroyed())
            return false;

        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] proceed = {false};
        final AtomicBoolean closed = new AtomicBoolean(false);
        final AlertDialog[] dialogHolder = {null}; // Access only on the UI thread.
        try {
            activity.runOnUiThread(() -> {
                if (closed.get() || activity.isFinishing() || activity.isDestroyed()) {
                    latch.countDown();
                    return;
                }
                try {
                    dialogHolder[0] = new MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.warning)
                            .setMessage(R.string.pairip_warning)
                            .setCancelable(false)
                            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                                proceed[0] = true;
                                latch.countDown();
                            })
                            .setNegativeButton(R.string.cancel, (dialog, which) -> latch.countDown())
                            .setOnDismissListener(dialog -> latch.countDown())
                            .create();
                    if (!closed.get() && !activity.isFinishing() && !activity.isDestroyed()) {
                        dialogHolder[0].show();
                    } else {
                        latch.countDown();
                    }
                } catch (Exception e) {
                    latch.countDown();
                }
            });

            if (!latch.await(PAIRIP_DIALOG_TIMEOUT_MINUTES, TimeUnit.MINUTES))
                return false;
            return proceed[0];
        } finally {
            closed.set(true);
            activity.runOnUiThread(() -> {
                if (dialogHolder[0] != null) {
                    dialogHolder[0].dismiss();
                    dialogHolder[0] = null;
                }
            });
        }
    }

    private void sanitizeManifest(ApkModule mergedModule) {
        AndroidManifestBlock manifest = mergedModule.getAndroidManifest();
        logger.logMessage(R.string.sanitizing_manifest);

        AndroidManifestHelper.removeAttributeFromManifestById(manifest,
                AndroidManifest.ID_requiredSplitTypes, logger);
        AndroidManifestHelper.removeAttributeFromManifestById(manifest,
                AndroidManifest.ID_splitTypes, logger);
        AndroidManifestHelper.removeAttributeFromManifestByName(manifest,
                AndroidManifest.NAME_requiredSplitTypes, logger);
        AndroidManifestHelper.removeAttributeFromManifestByName(manifest,
                AndroidManifest.NAME_splitTypes, logger);
        AndroidManifestHelper.removeAttributeFromManifestAndApplication(manifest,
                AndroidManifest.ID_extractNativeLibs, logger,
                AndroidManifest.NAME_extractNativeLibs);
        AndroidManifestHelper.removeAttributeFromManifestAndApplication(manifest,
                AndroidManifest.ID_isSplitRequired, logger,
                AndroidManifest.NAME_isSplitRequired);

        removeSplitMetadata(mergedModule, manifest);
        manifest.refresh();
    }

    private void removeSplitMetadata(ApkModule mergedModule, AndroidManifestBlock manifest) {
        ResXmlElement application = manifest.getApplicationElement();
        if (application == null)
            return;

        boolean splitsRemoved = false;
        for (ResXmlElement meta : AndroidManifestHelper.listSplitRequired(application)) {
            if (!splitsRemoved)
                splitsRemoved = removeSplitMetadataEntry(mergedModule, meta);
            logger.logMessage("Removed-element : <" + meta.getName() + "> name=\""
                    + AndroidManifestBlock.getAndroidNameValue(meta) + "\"");
            application.remove(meta);
        }
    }

    private boolean removeSplitMetadataEntry(ApkModule mergedModule, ResXmlElement meta) {
        ResXmlAttribute nameAttribute = meta.searchAttributeByResourceId(AndroidManifest.ID_name);
        if (nameAttribute == null
                || !"com.android.vending.splits".equals(nameAttribute.getValueAsString()))
            return false;

        ResXmlAttribute valueAttribute =
                meta.searchAttributeByResourceId(AndroidManifest.ID_value);
        if (valueAttribute == null)
            valueAttribute = meta.searchAttributeByResourceId(AndroidManifest.ID_resource);
        if (valueAttribute == null || valueAttribute.getValueType() != ValueType.REFERENCE
                || !mergedModule.hasTableBlock())
            return false;

        TableBlock tableBlock = mergedModule.getTableBlock();
        ResourceEntry resourceEntry = tableBlock.getResource(valueAttribute.getData());
        if (resourceEntry == null)
            return false;

        ZipEntryMap zipEntryMap = mergedModule.getZipEntryMap();
        for (Entry entry : resourceEntry) {
            if (entry == null)
                continue;
            ResValue resValue = entry.getResValue();
            if (resValue == null)
                continue;
            String path = resValue.getValueAsString();
            if (path != null) {
                logger.logMessage(resources.getString(R.string.removed_table_entry) + " " + path);
                zipEntryMap.remove(path);
            }
            entry.setNull(true);
            if (entry.getTypeBlock() != null) {
                SpecTypePair specTypePair = entry.getTypeBlock().getParentSpecTypePair();
                if (specTypePair != null)
                    specTypePair.removeNullEntries(entry.getId());
            }
        }
        return true;
    }

    private static String[] supportedAbis() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP)
            return Build.SUPPORTED_ABIS;
        return new String[]{Build.CPU_ABI, Build.CPU_ABI2};
    }
}
