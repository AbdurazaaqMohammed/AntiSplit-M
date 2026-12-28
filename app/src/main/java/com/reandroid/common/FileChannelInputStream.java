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
package com.reandroid.common;

import com.reandroid.utils.io.FileUtil;

import java.io.File;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

public class FileChannelInputStream extends InputStream {
    private final FileChannel fileChannel;
    private final long totalLength;
    private final long startOffset;
    private long markPosition;
    private long bufferStart;
    private long position;
    private final byte[] buffer;
    private int bufferPosition;
    private int bufferLength;
    private boolean mAutoClosable;
    private boolean mIsClosed;

    public FileChannelInputStream(FileChannel fileChannel, byte[] buffer, long length) throws IOException {
        if(length < 0 || buffer.length == 0 && length != 0){
            throw new IllegalArgumentException("Invalid slice length or empty buffer");
        }
        this.fileChannel = fileChannel;
        this.totalLength = length;
        this.buffer = buffer;
        this.bufferLength = 0;
        this.bufferPosition = 0;
        this.startOffset = fileChannel.position();
    }
    public FileChannelInputStream(FileChannel fileChannel, long length, int bufferSize) throws IOException {
        if(length < 0){
            throw new IllegalArgumentException("Negative slice length");
        }
        this.fileChannel = fileChannel;
        this.totalLength = length;
        if(bufferSize <= 0){
            bufferSize = 8;
        }
        if(length < bufferSize){
            bufferSize = (int) length;
        }
        this.buffer = new byte[bufferSize];
        this.bufferLength = 0;
        this.bufferPosition = 0;
        this.startOffset = fileChannel.position();
    }
    public FileChannelInputStream(FileChannel fileChannel, long length) throws IOException {
        this(fileChannel, length, DEFAULT_BUFFER_SIZE);
    }
    public FileChannelInputStream(File file, long length, int bufferSize) throws IOException {
        this(FileUtil.openReadChannel(file), length, bufferSize);
        this.mAutoClosable = true;
    }
    public FileChannelInputStream(File file, byte[] buffer, int bufferSize) throws IOException {
        this(FileUtil.openReadChannel(file), buffer, bufferSize);
        this.mAutoClosable = true;
    }
    public FileChannelInputStream(File file) throws IOException {
        this(FileUtil.openReadChannel(file), file.length());
        this.mAutoClosable = true;
    }

    @Override
    public int read(byte[] bytes) throws IOException {
        return read(bytes, 0, bytes.length);
    }
    @Override
    public int read(byte[] bytes, int offset, int length) throws IOException {
        if(offset < 0 || length < 0 || offset > bytes.length - length){
            throw new IndexOutOfBoundsException();
        }
        if(length==0){
            return 0;
        }
        int result = 0;
        while (length>0 && !isFinished()){
            loadBuffer();
            int read = readBuffer(bytes, offset, length);
            if(read == 0){
                break;
            }
            result += read;
            length = length - read;
            offset = offset + read;
        }
        return result == 0 ? -1 : result;
    }
    private int readBuffer(byte[] bytes, int offset, int length){
        int avail = bufferLength - bufferPosition;
        if(avail == 0){
            return 0;
        }
        int read = length;
        if(read > avail){
            read = avail;
        }
        System.arraycopy(buffer, bufferPosition, bytes, offset, read);
        bufferPosition += read;
        position += read;
        return read;
    }
    private void loadBuffer() throws IOException {
        if(position >= bufferStart && position < bufferStart + bufferLength){
            bufferPosition = (int) (position - bufferStart);
            return;
        }
        byte[] buffer = this.buffer;
        int length = buffer.length;
        long available = totalLength - position;
        if(length > available){
            length = (int) available;
        }
        ByteBuffer byteBuffer = ByteBuffer.wrap(buffer, 0, length);
        FileChannel fileChannel = this.fileChannel;
        fileChannel.position(startOffset + position);
        int bufferLength = 0;
        int read;
        while (bufferLength < length && (read = fileChannel.read(byteBuffer)) >= 0) {
            if(read == 0){
                if(bufferLength == 0){
                    throw new IOException("File channel made no read progress");
                }
                break;
            }
            bufferLength = bufferLength + read;
        }
        this.bufferStart = position;
        this.bufferLength = bufferLength;
        bufferPosition = 0;
    }
    private boolean isFinished() throws IOException {
        boolean finished = position >= totalLength;
        if(finished){
            closeAuto();
        }
        return finished;
    }
    @Override
    public int read() throws IOException {
        byte[] bytes = new byte[1];
        int read = read(bytes);
        if(read < 0){
            return read;
        }
        return bytes[0] & 0xff;
    }
    public long transferTo(OutputStream out) throws IOException{
        long transferred = 0;
        if(isFinished()){
            return transferred;
        }
        while (!isFinished()){
            loadBuffer();
            int offset = bufferPosition;
            int length = bufferLength - bufferPosition;
            if(length <= 0){
                break;
            }
            out.write(buffer, offset, length);
            bufferPosition += length;
            position += length;
            transferred += length;
        }
        return transferred;
    }
    @Override
    public long skip(long amount) throws IOException {
        if(amount <= 0){
            return 0;
        }
        long skipped = Math.min(amount, totalLength - position);
        position += skipped;
        // Keep the current window even when reset temporarily moves before it.
        return skipped;
    }
    public FileChannel getFileChannel() {
        return fileChannel;
    }

    /** Check the actual file before using a ZIP slice length as an array size. */
    public int checkedRemaining() throws IOException {
        long remaining = totalLength - position;
        if (remaining > fileChannel.size() - startOffset - position)
            throw new EOFException("Truncated archive slice");
        if (remaining > Integer.MAX_VALUE - 8)
            throw new IOException("Resource block too large");
        return (int) remaining;
    }

    public void setAutoClosable(boolean autoClosable) {
        this.mAutoClosable = autoClosable;
    }
    private void closeAuto() throws IOException {
        if(mAutoClosable && !mIsClosed){
            mIsClosed = true;
            fileChannel.close();
        }
    }

    @Override
    public void close() throws IOException {
        closeAuto();
    }
    @Override
    public void reset() throws IOException {
        position = markPosition;
    }
    @Override
    public int available(){
        return (int) Math.min(Integer.MAX_VALUE, totalLength - position);
    }
    @Override
    public boolean markSupported() {
        return true;
    }
    @Override
    public synchronized void mark(int readLimit){
        markPosition = position;
    }
    @Override
    public String toString(){
        return position + " / " + totalLength;
    }

    public static byte[] read(File file, int length) throws IOException{
        byte[] bytes = new byte[length];
        read(file, bytes, length);
        return bytes;
    }
    public static void read(File file, byte[] buffer, int length) throws IOException{
        if(length < 0 || length > buffer.length){
            throw new IndexOutOfBoundsException();
        }
        try(FileChannelInputStream inputStream = new FileChannelInputStream(file, length, DEFAULT_BUFFER_SIZE)){
            inputStream.read(buffer, 0, length);
        }
    }

    /** Copy exactly length bytes, including on channels without transfer support. */
    public static void transfer(FileChannel input, FileChannel output, long length) throws IOException {
        if(length < 0){
            throw new IOException("Negative transfer length");
        }
        long copied = 0;
        ByteBuffer fallback = null;
        while(copied < length){
            long count = output.transferFrom(input, copied, length - copied);
            if(count > 0){
                copied += count;
                continue;
            }
            if(fallback == null){
                fallback = ByteBuffer.allocate(8192);
            }
            fallback.clear();
            fallback.limit((int) Math.min(fallback.capacity(), length - copied));
            int read = input.read(fallback);
            if(read < 0){
                throw new EOFException("Truncated stored entry");
            }
            if(read == 0){
                throw new IOException("File channel made no read progress");
            }
            fallback.flip();
            output.position(copied);
            while(fallback.hasRemaining()){
                if(output.write(fallback) <= 0){
                    throw new IOException("File channel made no write progress");
                }
            }
            copied += read;
        }
    }

    private static final int DEFAULT_BUFFER_SIZE = 1024 * 100;
}
