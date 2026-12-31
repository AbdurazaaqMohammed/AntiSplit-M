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
package com.reandroid.archive.writer;

import com.reandroid.archive.Archive;
import com.reandroid.archive.ArchiveEntry;
import com.reandroid.archive.InputSource;
import com.reandroid.archive.RenamedInputSource;
import com.reandroid.archive.block.LocalFileHeader;
import com.reandroid.archive.io.ArchiveFileEntrySource;
import com.reandroid.archive.io.ZipFileInput;
import com.reandroid.archive.io.ZipFileOutput;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;


public class ArchiveOutputSource extends FileOutputSource {
    private ArchiveFileEntrySource deferredSource;
    private long deferredSize;
    private long deferredCompressedSize;
    private long deferredCrc;

    public ArchiveOutputSource(InputSource inputSource){
        super(inputSource);
    }

    @Override
    void makeBuffer(BufferFileInput input, BufferFileOutput output) throws IOException {
        if (deferredSource != null) {
            return;
        }
        InputSource source = getInputSource();
        if (source.getMethod() == Archive.STORED &&
                ZipAligner.PREDICATE_NATIVE_LIBS.test(source.getAlias())) {
            // Only these exact classes promise that the archived bytes are unchanged.
            // Do not use getArchiveSource(): renamed sources also accept subclasses.
            while (source.getClass() == RenamedInputSource.class) {
                source = ((RenamedInputSource<?>) source).getInputSource();
            }
            if (source.getClass() == ArchiveFileEntrySource.class) {
                ArchiveFileEntrySource archived = (ArchiveFileEntrySource) source;
                ArchiveEntry entry = archived.getArchiveEntry();
                long size = entry.getSize();
                long compressedSize = entry.getCompressedSize();
                if (entry.getMethod() == Archive.DEFLATED &&
                        (entry.getLocalFileHeader().getGeneralPurposeFlag().getValue() & 1) == 0 &&
                        size >= 0 && size < 0xffffffffL &&
                        compressedSize >= 0 && compressedSize < 0xffffffffL) {
                    deferredSize = size;
                    deferredCompressedSize = compressedSize;
                    deferredCrc = entry.getCrc();
                    deferredSource = archived;
                    return;
                }
            }
        }
        super.makeBuffer(input, output);
    }

    @Override
    void writeApk(ZipFileOutput output, ZipAligner aligner) throws IOException {
        ArchiveFileEntrySource source = deferredSource;
        if (source == null) {
            super.writeApk(output, aligner);
            return;
        }
        checkInterrupted();
        LocalFileHeader header = getLocalFileHeader();
        header.setMethod(Archive.STORED);
        header.setSize(deferredSize);
        header.setCompressedSize(deferredSize);
        header.setCrc(deferredCrc);
        logLargeFileWrite();
        // The method and sizes must be final before alignment and descriptor factories.
        writeLFH(output, aligner);
        header.setFileOffset(output.position());
        inflateChecked(source, output.getOutputStream(), deferredSize, deferredCompressedSize, deferredCrc);
        getInputSource().disposeInputSource();
        writeDD(output);
    }

    @Override
    void writeInput(OutputStream output) throws IOException {
        // Recompression must not replace a corrupt entry's checksum with a valid one.
        // A transforming subclass still owns its write() implementation.
        InputSource source = getInputSource();
        while (source.getClass() == RenamedInputSource.class)
            source = ((RenamedInputSource<?>) source).getInputSource();
        if (source.getClass() == ArchiveFileEntrySource.class && getInputSource().getMethod() == Archive.DEFLATED) {
            ArchiveFileEntrySource archived = (ArchiveFileEntrySource) source;
            ArchiveEntry entry = archived.getArchiveEntry();
            if (entry.getMethod() == Archive.DEFLATED) {
                inflateChecked(archived, output, entry.getSize(), entry.getCompressedSize(), entry.getCrc());
                return;
            }
        }
        super.writeInput(output);
    }

    private static void inflateChecked(ArchiveFileEntrySource source, OutputStream output,
            long size, long compressedSize, long expectedCrc) throws IOException {
        Inflater inflater = new Inflater(true);
        CRC32 crc = new CRC32();
        byte[] compressed = new byte[64 * 1024];
        byte[] uncompressed = new byte[64 * 1024];
        long remaining = compressedSize;
        long written = 0;
        boolean sentinelSupplied = false;
        try (InputStream input = source.getZipSource().getInputStream(
                source.getArchiveEntry().getFileOffset(), remaining)) {
            while (!inflater.finished()) {
                checkInterrupted();
                if (inflater.needsInput()) {
                    if (remaining == 0) {
                        if (sentinelSupplied) {
                            throw new IOException("Truncated APK entry DEFLATE stream");
                        }
                        // nowrap zlib can require one dummy byte. It is not archive data:
                        // never read beyond the compressed slice into a descriptor.
                        sentinelSupplied = true;
                        compressed[0] = 0;
                        inflater.setInput(compressed, 0, 1);
                    } else {
                        int count = input.read(compressed, 0, (int) Math.min(compressed.length, remaining));
                        if (count <= 0) {
                            throw new IOException("APK entry ended or made no progress");
                        }
                        remaining -= count;
                        inflater.setInput(compressed, 0, count);
                    }
                }
                long before = inflater.getBytesRead();
                int count;
                try {
                    count = inflater.inflate(uncompressed);
                } catch (DataFormatException exception) {
                    throw new IOException("Invalid APK entry DEFLATE stream", exception);
                }
                if (count > size - written) {
                    throw new IOException("APK entry exceeds declared size");
                }
                checkInterrupted();
                if (count > 0) {
                    output.write(uncompressed, 0, count);
                    crc.update(uncompressed, 0, count);
                    written += count;
                } else if (!inflater.finished() && (inflater.needsDictionary() ||
                        inflater.getBytesRead() == before && !inflater.needsInput())) {
                    throw new IOException("APK entry inflater made no progress");
                }
            }
            // An unused synthetic sentinel is allowed; unused archived bytes are not.
            if (remaining != 0 || (!sentinelSupplied && inflater.getRemaining() != 0) ||
                    inflater.getBytesRead() != compressedSize || written != size) {
                throw new IOException("APK entry size mismatch");
            }
            if (crc.getValue() != expectedCrc) {
                throw new IOException("APK entry CRC mismatch");
            }
        } finally {
            inflater.end();
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("APK entry conversion cancelled");
        }
    }

    ArchiveFileEntrySource getArchiveSource(){
        return (ArchiveFileEntrySource) super.getInputSource();
    }
    @Override
    EntryBuffer makeFromEntry(){
        ArchiveFileEntrySource entrySource = getArchiveSource();
        ZipFileInput zipFileInput = entrySource.getZipSource();
        LocalFileHeader lfh = entrySource.getArchiveEntry().getLocalFileHeader();
        if(lfh.getMethod() != getInputSource().getMethod()){
            return null;
        }
        // A raw copy would bypass the requested DEFLATE level, including level 0.
        if (lfh.getMethod() == Archive.DEFLATED && getCompressionLevel() != Deflater.DEFAULT_COMPRESSION
                && !ZipAligner.PREDICATE_NATIVE_LIBS.test(getInputSource().getAlias())) {
            return null;
        }
        return new EntryBuffer(zipFileInput,
                lfh.getFileOffset(),
                lfh.getDataSize());
    }
    @Override
    LocalFileHeader createLocalFileHeader(){
        ArchiveFileEntrySource source = getArchiveSource();
        LocalFileHeader lfh = source.getArchiveEntry().getLocalFileHeader();
        return lfh.copy();
    }
}
