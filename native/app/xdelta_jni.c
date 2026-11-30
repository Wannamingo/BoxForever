#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <xdelta3.h>

JNIEXPORT jbyteArray JNICALL Java_com_rfandango_haku_1x_data_GameDelta_decode(JNIEnv *env, jclass cls,
    jbyteArray source, jbyteArray patch, jint limit)
{
    const jsize source_size = (*env)->GetArrayLength(env, source);
    const jsize patch_size = (*env)->GetArrayLength(env, patch);
    if (source_size <= 0 || patch_size <= 0 || limit <= 0 || limit > (64 << 20)) return NULL;
    jbyte *from = (*env)->GetByteArrayElements(env, source, NULL);
    jbyte *delta = (*env)->GetByteArrayElements(env, patch, NULL);
    uint8_t *output = malloc((size_t)limit);
    jbyteArray result = NULL;
    usize_t size = 0;
    if (from && delta && output &&
        xd3_decode_memory((const uint8_t *)delta, (usize_t)patch_size, (const uint8_t *)from,
            (usize_t)source_size, output, &size, (usize_t)limit, 0) == 0 && size > 0) {
        result = (*env)->NewByteArray(env, (jsize)size);
        if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)size, (const jbyte *)output);
    }
    if (from) (*env)->ReleaseByteArrayElements(env, source, from, JNI_ABORT);
    if (delta) (*env)->ReleaseByteArrayElements(env, patch, delta, JNI_ABORT);
    free(output);
    return result;
}
