#define _FILE_OFFSET_BITS 64
#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define CAP (256 * 1024)
typedef struct { int fd; size_t used; unsigned char data[CAP]; } Buffer;
static int flush(Buffer *b) {
    size_t at = 0;
    while (at < b->used) {
        ssize_t n = write(b->fd, b->data + at, b->used - at);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return -1;
        at += (size_t)n;
    }
    b->used = 0; return 0;
}
static int append(Buffer *b, const unsigned char *data, size_t length) {
    while (length) {
        size_t n = CAP - b->used; if (n > length) n = length;
        memcpy(b->data + b->used, data, n); b->used += n; data += n; length -= n;
        if (b->used == CAP && flush(b)) return -1;
    }
    return 0;
}
JNIEXPORT void JNICALL Java_AsWriterBench_nativeBatch(JNIEnv *env, jclass cls,
        jstring input, jstring output, jbyteArray headers, jintArray starts,
        jlongArray offsets, jlongArray lengths, jbyteArray trailer) {
    (void)cls;
    const char *src = NULL, *dst = NULL; jbyte *h = NULL, *t = NULL;
    jint *s = NULL; jlong *o = NULL, *l = NULL; Buffer *b = NULL;
    int in = -1, out = -1, error = 0;
    jsize count = (*env)->GetArrayLength(env, offsets);
    src = (*env)->GetStringUTFChars(env, input, NULL); if (!src) goto cleanup;
    dst = (*env)->GetStringUTFChars(env, output, NULL); if (!dst) goto cleanup;
    h = (*env)->GetByteArrayElements(env, headers, NULL); if (!h) goto cleanup;
    t = (*env)->GetByteArrayElements(env, trailer, NULL); if (!t) goto cleanup;
    s = (*env)->GetIntArrayElements(env, starts, NULL); if (!s) goto cleanup;
    o = (*env)->GetLongArrayElements(env, offsets, NULL); if (!o) goto cleanup;
    l = (*env)->GetLongArrayElements(env, lengths, NULL); if (!l) goto cleanup;
    b = malloc(sizeof(*b)); if (!b) { error = ENOMEM; goto cleanup; }
    in = open(src, O_RDONLY | O_CLOEXEC); if (in < 0) { error = errno; goto cleanup; }
    out = open(dst, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600); if (out < 0) { error = errno; goto cleanup; }
    b->fd = out; b->used = 0;
    for (jsize i = 0; i < count; i++) {
        if (append(b, (unsigned char *)h + s[i], (size_t)(s[i + 1] - s[i]))) { error = errno; goto cleanup; }
        int64_t at = o[i], left = l[i];
        while (left > 0) {
            size_t want = CAP - b->used; if ((int64_t)want > left) want = (size_t)left;
            ssize_t n = pread(in, b->data + b->used, want, at);
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) { error = n == 0 ? EIO : errno; goto cleanup; }
            at += n; left -= n; b->used += (size_t)n;
            if (b->used == CAP && flush(b)) { error = errno; goto cleanup; }
        }
    }
    if (append(b, (unsigned char *)t, (size_t)(*env)->GetArrayLength(env, trailer)) || flush(b)) error = errno;
cleanup:
    if (in >= 0) close(in);
    if (out >= 0 && close(out) && !error) error = errno;
    free(b);
    if (l) (*env)->ReleaseLongArrayElements(env, lengths, l, JNI_ABORT);
    if (o) (*env)->ReleaseLongArrayElements(env, offsets, o, JNI_ABORT);
    if (s) (*env)->ReleaseIntArrayElements(env, starts, s, JNI_ABORT);
    if (t) (*env)->ReleaseByteArrayElements(env, trailer, t, JNI_ABORT);
    if (h) (*env)->ReleaseByteArrayElements(env, headers, h, JNI_ABORT);
    if (dst) (*env)->ReleaseStringUTFChars(env, output, dst);
    if (src) (*env)->ReleaseStringUTFChars(env, input, src);
    if (error && !(*env)->ExceptionCheck(env)) (*env)->ThrowNew(env, (*env)->FindClass(env, "java/io/IOException"), strerror(error));
}
