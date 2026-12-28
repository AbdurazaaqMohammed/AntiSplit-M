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
package com.reandroid.archive.io;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

public class FileChannelOutputStream extends OutputStream {
    private final FileChannel channel;
    private final ByteBuffer buffer = ByteBuffer.allocateDirect(256 * 1024);
    private long written;

    public FileChannelOutputStream(FileChannel channel) throws IOException {
        this.channel = channel;
        written = channel.position();
    }

    long position() {
        return written + buffer.position();
    }

    void position(long offset) throws IOException {
        flush();
        channel.position(offset);
        written = offset;
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
        if (offset < 0 || length < 0 || offset > bytes.length - length)
            throw new IndexOutOfBoundsException();
        while (length > 0) {
            if (!buffer.hasRemaining()) flush();
            int count = Math.min(length, buffer.remaining());
            buffer.put(bytes, offset, count);
            offset += count;
            length -= count;
        }
    }

    @Override
    public void write(int value) throws IOException {
        if (!buffer.hasRemaining()) flush();
        buffer.put((byte) value);
    }

    // Pack unchanged, already-compressed slices alongside their ZIP headers.
    void copy(FileChannel input, long offset, long length) throws IOException {
        if (offset < 0 || length < 0 || offset > Long.MAX_VALUE - length)
            throw new IOException("Invalid entry range");
        while (length > 0) {
            if (!buffer.hasRemaining()) flush();
            int count = (int) Math.min(length, buffer.remaining());
            buffer.limit(buffer.position() + count);
            int read;
            try {
                read = input.read(buffer, offset);
            } finally {
                buffer.limit(buffer.capacity());
            }
            if (read <= 0) throw new java.io.EOFException("Truncated APK entry");
            length -= read;
            offset += read;
        }
    }

    @Override
    public void flush() throws IOException {
        buffer.flip();
        try {
            while (buffer.hasRemaining()) {
                int count = channel.write(buffer);
                if (count <= 0) throw new IOException("APK output made no progress");
                written += count;
            }
        } finally {
            buffer.clear();
        }
    }

    @Override
    public void close() throws IOException {
        // The owning ZipFileOutput closes the channel, not individual deflaters.
        flush();
    }
}
