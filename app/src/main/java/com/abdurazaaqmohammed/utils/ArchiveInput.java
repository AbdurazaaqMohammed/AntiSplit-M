package com.abdurazaaqmohammed.utils;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.zip.ZipException;

/** Opens only the data granted by the provider, without resolving a URI to a path. */
final class ArchiveInput {
    private ArchiveInput() {}

    static SplitArchive open(Context context, Uri uri) throws IOException {
        SplitArchive archive = null;
        try (AssetFileDescriptor asset = context.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            if (asset == null) throw new FileNotFoundException("Unable to open archive");
            archive = open(asset, context.getCacheDir());
        } catch (IOException | RuntimeException | Error failure) {
            closeAfterFailure(archive, failure);
            throw failure;
        }
        return archive;
    }

    static SplitArchive open(AssetFileDescriptor asset, File cache) throws IOException {
        ParcelFileDescriptor fd = asset.getParcelFileDescriptor();
        long size = fd.getStatSize();
        long length = asset.getDeclaredLength();
        // Never expose bytes outside an asset slice.
        if (size > 0 && asset.getStartOffset() == 0
                && (length == AssetFileDescriptor.UNKNOWN_LENGTH || length == size)) {
            try {
                return openDirect(fd);
            } catch (SplitArchive.Failure | ZipException | InterruptedIOException error) {
                throw error;
            } catch (IOException | SecurityException denied) {
                // Some providers grant read access but do not allow reopening the file.
            }
        }

        // Pipes and slices must use the original stream; the URI may be single-use.
        File copy = File.createTempFile("splits_", ".zip", cache);
        try {
            try (InputStream input = asset.createInputStream()) {
                FileUtils.copyFile(input, copy);
            }
            return new SplitArchive(copy);
        } finally {
            // Android keeps the open ZIP readable after unlinking its private copy.
            copy.delete();
        }
    }

    private static SplitArchive openDirect(ParcelFileDescriptor fd) throws IOException {
        // Android can cache ZipFile by path and timestamp. Keep the fd number
        // reserved until ZipFile closes, even after the provider asset closes.
        ParcelFileDescriptor pinned = fd.dup();
        try {
            return new SplitArchive(new File("/proc/self/fd/" + pinned.getFd()), pinned);
        } catch (IOException | RuntimeException | Error failure) {
            closeAfterFailure(pinned, failure);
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
}
