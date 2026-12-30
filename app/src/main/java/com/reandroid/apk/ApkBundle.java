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
package com.reandroid.apk;

import com.reandroid.archive.ZipEntryMap;
import com.reandroid.archive.block.ApkSignatureBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.utils.collection.ArrayCollection;

import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.*;
import java.util.zip.Deflater;

public class ApkBundle implements Closeable {
    private final Map<String, ApkModule> mModulesMap;
    private AndroidManifestBlockMerger mManifestMerger;
    private APKLogger apkLogger;
    private int compressionLevel = Deflater.DEFAULT_COMPRESSION;
    public ApkBundle(){
        this.mModulesMap=new HashMap<>();
        this.mManifestMerger = new AndroidManifestBlockMerger();
    }
    public ApkBundle(int compressionLevel){
        this();
        this.compressionLevel = compressionLevel;
    }
    public int getCompressionLevel() {
        return compressionLevel;
    }
    public void setCompressionLevel(int compressionLevel) {
        this.compressionLevel = compressionLevel;
        for(ApkModule module : mModulesMap.values()){
            module.setCompressionLevel(compressionLevel);
        }
    }

    public ApkModule mergeModules() throws IOException {
        return mergeModules(false);
    }
    public ApkModule mergeModules(boolean force) throws IOException {
        return mergeModules(force, false);
    }
    /** Consumes the input modules. The APK writer refreshes the table after manifest cleanup. */
    public ApkModule mergeForWrite(boolean force) throws IOException {
        return mergeModules(force, true);
    }
    private ApkModule mergeModules(boolean force, boolean forWrite) throws IOException {
        List<ApkModule> moduleList=getApkModuleList();
        if(moduleList.size()==0){
            throw new FileNotFoundException("Nothing to merge, empty modules");
        }
        ApkModule result = new ApkModule(generateMergedModuleName(), new ZipEntryMap());
        result.setCompressionLevel(compressionLevel);
        result.setAPKLogger(apkLogger);
        result.setLoadDefaultFramework(false);

        ApkModule base=getBaseModule();
        if(base == null){
            base = getLargestTableModule();
        } else if (forWrite && base.hasTableBlock()) {
            // Transfer the parsed base instead of rebuilding its entire resource graph.
            // Keep the copy path for package coalescing and external frameworks.
            TableBlock table = base.getTableBlock();
            if (table.getPackageArray().size() == 1 && !table.hasFramework()) {
                base.setTableBlock(null);
                result.setTableBlock(table);
                // Appending split strings can invalidate the original sorted flags.
                table.getStringPool().getHeaderBlock().setSorted(false);
                table.getPackageArray().get(0).getSpecStringPool().getHeaderBlock().setSorted(false);
                table.getPackageArray().get(0).getTypeStringPool().getHeaderBlock().setSorted(false);
            }
        }
        result.merge(base, force);
        AndroidManifestBlockMerger manifestMerger = getManifestMerger();
        if (manifestMerger != null) {
            manifestMerger.reset();
            manifestMerger.initializeBase(result.getAndroidManifest());
        }
        // The base module has the largest resource table; release it before
        // parsing any of the splits so peak memory stays low.
        if (base != null) {
            base.releaseParsedBlocks();
        }
        ApkSignatureBlock signatureBlock = null;
        for(ApkModule module:moduleList){
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            ApkSignatureBlock asb = module.getApkSignatureBlock();
            if(module==base){
                if(asb != null){
                    signatureBlock = asb;
                }
                continue;
            }
            if(signatureBlock == null){
                signatureBlock = asb;
            }
            result.merge(module, force);
            if (manifestMerger != null) {
                manifestMerger.merge(module.getAndroidManifest());
            }
            // Each module owns a fully parsed resources.arsc / AndroidManifest.xml.
            // Keeping all of them alive while merging a multi-language bundle
            // easily exhausts the (large) heap. They are no longer needed once
            // their content has been copied into the result module.
            module.releaseParsedBlocks();
        }
        if (manifestMerger != null) {
            manifestMerger.sanitize(result);
        }

        result.setApkSignatureBlock(signatureBlock);

        if(result.hasTableBlock()){
            TableBlock tableBlock=result.getTableBlock();
            tableBlock.sortPackages();
            if (!forWrite) tableBlock.refresh();
        }
        result.getZipEntryMap().autoSortApkFiles();
        return result;
    }

    public AndroidManifestBlockMerger getManifestMerger() {
        return mManifestMerger;
    }
    public void setManifestMerger(AndroidManifestBlockMerger mManifestMerger) {
        this.mManifestMerger = mManifestMerger;
    }

    private String generateMergedModuleName(){
        Set<String> moduleNames=mModulesMap.keySet();
        String merged="merged";
        int i=1;
        String name=merged;
        while (moduleNames.contains(name)){
            name=merged+"_"+i;
            i++;
        }
        return name;
    }
    private ApkModule getLargestTableModule(){
        ApkModule apkModule=null;
        int chunkSize=0;
        for(ApkModule module:getApkModuleList()){
            if(!module.hasTableBlock()){
                continue;
            }
            TableBlock tableBlock=module.getTableBlock();
            int size=tableBlock.getHeaderBlock().getChunkSize();
            if(apkModule==null || size>chunkSize){
                chunkSize=size;
                apkModule=module;
            }
        }
        return apkModule;
    }
    public ApkModule getBaseModule(){
        for(ApkModule module:getApkModuleList()){
            // A base can have no launcher activity or resource table.
            // Merger validates that exactly one non-split manifest exists.
            if(module.hasAndroidManifest() && !module.getAndroidManifest().isSplit()){
                return module;
            }
        }
        return null;
    }
    public List<ApkModule> getApkModuleList(){
        return new ArrayCollection<>(mModulesMap.values());
    }
    public void loadApkDirectory(File dir) throws IOException{
        loadApkDirectory(dir, false);
    }
    public void loadApkDirectory(File dir, boolean recursive) throws IOException {
        if(!dir.isDirectory()){
            throw new FileNotFoundException("No such directory: "+dir);
        }
        List<File> apkList;
        if(recursive){
            apkList = ApkUtil.recursiveFiles(dir, ".apk");
        }else {
            apkList = ApkUtil.listFiles(dir, ".apk");
        }
        if(apkList.size()==0){
            throw new FileNotFoundException("No '*.apk' files in directory: "+dir);
        }
        logMessage("Found apk files: "+apkList.size());
        for(File file:apkList){
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            logVerbose("Loading: "+file.getName());
            String name = ApkUtil.toModuleName(file);
            ApkModule module = ApkModule.loadApkFile(file, name);
            module.setAPKLogger(apkLogger);
            addModule(module);
        }
    }
    public void addModule(ApkModule apkModule){
        apkModule.setLoadDefaultFramework(false);
        apkModule.setCompressionLevel(compressionLevel);
        String name = apkModule.getModuleName();
        mModulesMap.remove(name);
        mModulesMap.put(name, apkModule);
    }
    public boolean containsApkModule(String moduleName){
        return mModulesMap.containsKey(moduleName);
    }
    public ApkModule removeApkModule(String moduleName){
        return mModulesMap.remove(moduleName);
    }
    public ApkModule getApkModule(String moduleName){
        return mModulesMap.get(moduleName);
    }
    public List<String> listModuleNames(){
        return new ArrayList<>(mModulesMap.keySet());
    }
    public int countModules(){
        return mModulesMap.size();
    }
    public Collection<ApkModule> getModules(){
        return mModulesMap.values();
    }
    private boolean hasOneTableBlock(){
        for(ApkModule apkModule:getModules()){
            if(apkModule.hasTableBlock()){
                return true;
            }
        }
        return false;
    }
    @Override
    public void close() throws IOException {
        Throwable failure = null;
        try {
            for(ApkModule module : mModulesMap.values()) {
                try {
                    module.close();
                } catch (IOException | RuntimeException | Error error) {
                    if (failure == null) failure = error;
                    else if (failure != error) failure.addSuppressed(error);
                }
            }
        } finally {
            mModulesMap.clear();
        }
        if (failure instanceof IOException) throw (IOException) failure;
        if (failure instanceof RuntimeException) throw (RuntimeException) failure;
        if (failure instanceof Error) throw (Error) failure;
    }
    public void setAPKLogger(APKLogger logger) {
        this.apkLogger = logger;
    }
    private void logMessage(String msg) {
        if(apkLogger!=null){
            apkLogger.logMessage(msg);
        }
    }
    private void logError(String msg, Throwable tr) {
        if(apkLogger!=null){
            apkLogger.logError(msg, tr);
        }
    }
    private void logVerbose(String msg) {
        if(apkLogger!=null){
            apkLogger.logVerbose(msg);
        }
    }
}
