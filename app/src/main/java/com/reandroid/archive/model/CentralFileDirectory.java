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
package com.reandroid.archive.model;

import com.reandroid.archive.block.*;
import com.reandroid.archive.io.ZipInput;

import java.io.IOException;
import java.util.zip.ZipException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class CentralFileDirectory {
    private List<CentralEntryHeader> headerList;
    private EndRecord endRecord;
    private SignatureFooter signatureFooter;
    public CentralFileDirectory(){
        this.headerList = new ArrayList<>();
    }
    public int count(){
        return headerList.size();
    }
    public List<CentralEntryHeader> getHeaderList() {
        return headerList;
    }

    public SignatureFooter getSignatureFooter() {
        return signatureFooter;
    }
    public EndRecord getEndRecord() {
        return endRecord;
    }
    public void visit(ZipInput zipInput) throws IOException {
        EndRecord endRecord = new EndRecord();
        endRecord.findEndRecord(zipInput);
        long offset = endRecord.getOffsetOfCentralDirectory();
        long length = endRecord.getLengthOfCentralDirectory();
        long limit = zipInput.getLength() - endRecord.getTotalBytesCount();
        if (offset < 0 || length < 0 || offset > limit || length > limit - offset)
            throw new ZipException("Central directory outside archive");
        this.endRecord = endRecord;
        int count = endRecord.getTotalNumberOfDirectories();
        try (InputStream input = zipInput.getInputStream(offset, length)) {
            this.headerList = loadCentralFileHeaders(input, count);
        }
        Zip64Record extended = endRecord.getZip64Record();
        long expected = extended == null ? count : extended.getTotalCDRecords();
        if (expected != headerList.size())
            throw new ZipException("Incomplete ZIP directory");
        this.signatureFooter = tryFindSignatureFooter(zipInput, endRecord);
    }
    private List<CentralEntryHeader> loadCentralFileHeaders(InputStream inputStream, int capacity) throws IOException {
        List<CentralEntryHeader> headerList = new ArrayList<>(capacity);
        CentralEntryHeader ceh = new CentralEntryHeader();
        ceh.readBytes(inputStream);
        while (ceh.isValidSignature()){
            headerList.add(ceh);
            ceh = new CentralEntryHeader();
            ceh.readBytes(inputStream);
        }
        return headerList;
    }
    private SignatureFooter tryFindSignatureFooter(ZipInput zipInput, EndRecord endRecord) throws IOException {
        int length = SignatureFooter.MIN_SIZE;
        long offset = endRecord.getOffsetOfCentralDirectory() - length;
        if(offset < 0){
            return null;
        }
        InputStream inputStream = zipInput.getInputStream(offset, length);
        SignatureFooter signatureFooter = new SignatureFooter();
        signatureFooter.readBytes(inputStream);
        inputStream.close();
        if(signatureFooter.isValid()){
            return signatureFooter;
        }
        return null;
    }
}
