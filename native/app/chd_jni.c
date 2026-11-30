#include <jni.h>
#include <libchdr/chd.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

typedef struct BoxChd {
    FILE *file;
    chd_file *disc;
    uint8_t *hunk;
    uint32_t hunk_size, cached_hunk;
    uint64_t size;
} BoxChd;

static void close_disc(BoxChd *disc)
{
    if (!disc) return;
    if (disc->disc) chd_close(disc->disc);
    if (disc->file) fclose(disc->file);
    free(disc->hunk);
    free(disc);
}

JNIEXPORT jlong JNICALL Java_com_rfandango_haku_1x_data_ChdDisc_openFd(JNIEnv *env, jclass cls, jint fd)
{
    const int owned = dup(fd);
    if (owned < 0) return 0;
    FILE *input = fdopen(owned, "rb");
    if (!input) {
        close(owned);
        return 0;
    }
    const uint32_t sector = 2048;
    const uint64_t max_size = UINT64_C(16) << 30;
    chd_header header;
    if (chd_read_header_file(input, &header) != CHDERR_NONE || header.version != 5 ||
        header.unitbytes != sector || !header.logicalbytes || header.logicalbytes > max_size ||
        header.logicalbytes % sector || !header.hunkbytes || header.hunkbytes % sector ||
        header.hunkbytes > (1u << 20)) {
        fclose(input);
        return 0;
    }
    BoxChd *disc = calloc(1, sizeof(*disc));
    if (!disc) {
        fclose(input);
        return 0;
    }
    disc->file = input;
    disc->size = header.logicalbytes;
    disc->hunk_size = header.hunkbytes;
    disc->cached_hunk = UINT32_MAX;
    disc->hunk = malloc(disc->hunk_size);
    char dvd_tag[1];
    if (!disc->hunk || chd_open_file(input, CHD_OPEN_READ, NULL, &disc->disc) != CHDERR_NONE ||
        chd_get_metadata(disc->disc, DVD_METADATA_TAG, 0, dvd_tag, sizeof(dvd_tag), NULL, NULL, NULL) != CHDERR_NONE) {
        close_disc(disc);
        return 0;
    }
    return (jlong)(intptr_t)disc;
}

JNIEXPORT jlong JNICALL Java_com_rfandango_haku_1x_data_ChdDisc_length(JNIEnv *env, jclass cls, jlong handle)
{
    const BoxChd *disc = (BoxChd *)(intptr_t)handle;
    return (jlong)disc->size;
}

JNIEXPORT jint JNICALL Java_com_rfandango_haku_1x_data_ChdDisc_read(JNIEnv *env, jclass cls,
    jlong handle, jlong start, jint size, jbyteArray out)
{
    BoxChd *disc = (BoxChd *)(intptr_t)handle;
    if (start < 0 || size < 0 || size > (*env)->GetArrayLength(env, out)) return -1;
    uint64_t offset = (uint64_t)start;
    if (offset >= disc->size || size == 0) return 0;
    const size_t length = (uint64_t)size > disc->size - offset ? (size_t)(disc->size - offset) : (size_t)size;
    jbyte *data = (*env)->GetByteArrayElements(env, out, NULL);
    if (!data) return -1;
    size_t copied = 0;
    while (copied < length) {
        const uint32_t hunk = (uint32_t)(offset / disc->hunk_size);
        const uint32_t within = (uint32_t)(offset % disc->hunk_size);
        size_t n = disc->hunk_size - within;
        if (n > length - copied) n = length - copied;
        if (disc->cached_hunk != hunk) {
            disc->cached_hunk = UINT32_MAX;
            if (chd_read(disc->disc, hunk, disc->hunk) != CHDERR_NONE) {
                (*env)->ReleaseByteArrayElements(env, out, data, JNI_ABORT);
                return -1;
            }
            disc->cached_hunk = hunk;
        }
        memcpy(data + copied, disc->hunk + within, n);
        offset += n;
        copied += n;
    }
    (*env)->ReleaseByteArrayElements(env, out, data, 0);
    return (jint)copied;
}

JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_data_ChdDisc_close(JNIEnv *env, jclass cls, jlong handle)
{
    close_disc((BoxChd *)(intptr_t)handle);
}
