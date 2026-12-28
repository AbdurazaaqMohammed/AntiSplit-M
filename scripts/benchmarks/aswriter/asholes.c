#define _LARGEFILE64_SOURCE
#include <jni.h>
#include <errno.h>
#include <stdint.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static void fail(JNIEnv *e, const char *message) {
    (*e)->ThrowNew(e, (*e)->FindClass(e, "java/io/IOException"), message);
}

JNIEXPORT jlong JNICALL Java_com_reandroid_archive_io_NativeHoles_fillNative(
        JNIEnv *e, jclass cls, jint fd, jobject output, jint used,
        jlongArray offsets, jintArray destinations, jintArray lengths, jint count) {
    (void)cls;
    unsigned char *data = (*e)->GetDirectBufferAddress(e, output);
    jlong capacity = (*e)->GetDirectBufferCapacity(e, output);
    jlong off[1024]; jint dst[1024], len[1024];
    struct stat st;
    if (!data || used < 0 || used > capacity || count < 0 || count > 1024 ||
            (*e)->GetArrayLength(e, offsets) < count ||
            (*e)->GetArrayLength(e, destinations) < count ||
            (*e)->GetArrayLength(e, lengths) < count) {
        fail(e, "Invalid batch bounds"); return 0;
    }
    if (fstat(fd, &st)) { fail(e, strerror(errno)); return 0; }
    (*e)->GetLongArrayRegion(e, offsets, 0, count, off);
    (*e)->GetIntArrayRegion(e, destinations, 0, count, dst);
    (*e)->GetIntArrayRegion(e, lengths, 0, count, len);
    if ((*e)->ExceptionCheck(e)) return 0;
    int end = 0;
    for (int i = 0; i < count; i++) {
        if (off[i] < 0 || len[i] <= 0 || off[i] > st.st_size ||
                len[i] > st.st_size - off[i] || dst[i] < end ||
                dst[i] > used || len[i] > used - dst[i]) {
            fail(e, "Invalid hole or source range"); return 0;
        }
        end = dst[i] + len[i];
    }
    jlong total = 0;
    for (int i = 0; i < count; i++) {
        int done = 0;
        while (done < len[i]) {
            ssize_t n = pread64(fd, data + dst[i] + done, (size_t)(len[i] - done), off[i] + done);
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) { fail(e, n == 0 ? "Truncated source" : strerror(errno)); return 0; }
            done += (int)n;
        }
        total += done;
    }
    return total;
}
