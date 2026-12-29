package com.abdurazaaqmohammed.utils;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import com.reandroid.apk.ApkModule;
import com.reandroid.archive.ArchiveFile;
import com.reandroid.archive.io.ZipFileInput;

import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.channels.ClosedByInterruptException;

/** Keeps each selected APK readable until its module closes. */
public final class ApkInput {
    private ApkInput() {}

    public static ApkModule open(Context context, Uri uri, File cache, String name)
            throws IOException {
        ApkModule module = null;
        try (AssetFileDescriptor asset = context.getContentResolver()
                .openAssetFileDescriptor(uri, "r")) {
            if (asset == null) throw new FileNotFoundException("Unable to open " + uri);
            module = open(asset, cache, name);
        } catch (IOException | RuntimeException | Error failure) {
            closeAfterFailure(module, failure);
            throw failure;
        }
        return module;
    }

    static ApkModule open(AssetFileDescriptor asset, File cache, String name)
            throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        ParcelFileDescriptor fd = asset.getParcelFileDescriptor();
        long size = fd.getStatSize();
        long length = asset.getDeclaredLength();
        Owner owner = null;
        if (size > 0 && asset.getStartOffset() == 0
                && (length == AssetFileDescriptor.UNKNOWN_LENGTH || length == size)) {
            Owner direct = new Owner();
            try {
                direct.pinned = fd.dup();
                direct.input = new ZipFileInput(new File("/proc/self/fd/" + direct.pinned.getFd()));
                // Force access checks now. Parse errors must not trigger a second read.
                direct.input.getFileChannel().position(0);
                owner = direct;
            } catch (InterruptedIOException | ClosedByInterruptException failure) {
                closeAfterFailure(direct, failure);
                throw failure;
            } catch (IOException | SecurityException denied) {
                closeAfterFailure(direct, denied);
                // Use the original asset below; the provider may be single-use.
                if (denied.getSuppressed().length != 0) throw denied;
            } catch (RuntimeException | Error failure) {
                closeAfterFailure(direct, failure);
                throw failure;
            }
        }
        if (owner == null) {
            owner = new Owner();
            try {
                owner.copy = File.createTempFile("apk_", ".apk", cache);
                try (InputStream input = asset.createInputStream()) {
                    FileUtils.copyFile(input, owner.copy);
                }
                owner.input = new ZipFileInput(owner.copy);
            } catch (IOException | RuntimeException | Error failure) {
                closeAfterFailure(owner, failure);
                throw failure;
            }
        }
        try {
            owner.archive = new ArchiveFile(owner.input);
            ApkModule module = new ApkModule(name, owner.archive.createZipEntryMap());
            module.setApkSignatureBlock(owner.archive.getApkSignatureBlock());
            module.setCloseable(owner);
            return module;
        } catch (IOException | RuntimeException | Error failure) {
            closeAfterFailure(owner, failure);
            throw failure;
        }
    }

    private static void closeAfterFailure(Closeable resource, Throwable failure) {
        if (resource == null) return;
        try {
            resource.close();
        } catch (IOException | RuntimeException | Error cleanup) {
            if (cleanup != failure) failure.addSuppressed(cleanup);
        }
    }

    private static final class Owner implements Closeable {
        ZipFileInput input;
        ArchiveFile archive;
        ParcelFileDescriptor pinned;
        File copy;
        boolean closed;

        @Override
        public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            // Nested resources close in this order, even when an earlier close fails.
            try (Closeable deleteCopy = () -> {
                if (copy != null && copy.exists() && !copy.delete())
                    throw new IOException("Unable to delete " + copy);
            }; Closeable descriptor = pinned;
                 Closeable zip = archive != null ? archive : input) {
                // Closing the archive must precede releasing its fallback pathname.
            }
        }
    }
}
