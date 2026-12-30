/* Included from app_main.c when building the optional offline recognizer.
 * All recognizer calls are serialized on one worker. */
#include <tinyasr.h>
#include <math.h>
#include <stdint.h>
#include <string.h>
extern void bf_speech_active(int on);
extern int bf_speech_pull(int16_t *out, unsigned n);
static tinyasr_models *bf_asr_models;
static tinyasr_session *bf_asr_live;
static int16_t bf_history[18];

static void bf_session_end(void)
{
    bf_speech_active(0);
    tinyasr_session_free(bf_asr_live);
    bf_asr_live = NULL;
}

EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_SpeechBridge_open(
    JNIEnv *env, jclass cls, jstring asr, jstring vad)
{
    bf_session_end();
    tinyasr_free(bf_asr_models);
    bf_asr_models = NULL;
    const char *path = (*env)->GetStringUTFChars(env, asr, NULL);
    if (!path) return JNI_FALSE;
    const char *voice = (*env)->GetStringUTFChars(env, vad, NULL);
    if (voice) {
        char err[512] = {0};
        bf_asr_models = tinyasr_load_file(path, voice, err, sizeof(err));
        (*env)->ReleaseStringUTFChars(env,vad,voice);
    }
    (*env)->ReleaseStringUTFChars(env,asr,path);
    if (!bf_asr_models) return JNI_FALSE;
    tinyasr_set_threads(bf_asr_models,1);
    return JNI_TRUE;
}

EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_SpeechBridge_reset(
    JNIEnv *env, jclass cls, jstring hints)
{
    bf_session_end();
    if (!hints) return JNI_TRUE;
    char err[512] = {0};
    bf_asr_live = tinyasr_session_new(bf_asr_models, "en", NULL, 1, 1, err, sizeof(err));
    if (!bf_asr_live) return JNI_FALSE;
    const char *terms = (*env)->GetStringUTFChars(env,hints,NULL);
    if (!terms) return JNI_FALSE;
    if (terms[0]) tinyasr_session_set_context(bf_asr_live,terms,NULL,NULL,1.5f);
    (*env)->ReleaseStringUTFChars(env,hints,terms);
    memset(bf_history,0,sizeof(bf_history));
    bf_speech_active(1);
    return JNI_TRUE;
}

EXPORT JNIEXPORT jbyteArray JNICALL Java_com_rfandango_haku_1x_SpeechBridge_poll(
    JNIEnv *env, jclass cls)
{
    if (!bf_asr_live) return NULL;
    // 80 ms. Low pass before decimation by 3. Preserve filter history across blocks.
    int16_t chunk[3840+18];
    int n = bf_speech_pull(chunk+18,3840);
    if (n < 0) return (*env)->NewByteArray(env,0);
    if (!n) return NULL;
    memcpy(chunk,bf_history,sizeof(bf_history));
    memcpy(bf_history,chunk+3840,sizeof(bf_history));
    float signal[1280];
    static const float fir[19] = {0.002651814f,0.003605493f,0.000799777f,-0.011942086f,-0.028819318f,-0.023671856f,0.032320842f,0.137030705f,0.243587515f,0.288874229f,0.243587515f,0.137030705f,0.032320842f,-0.023671856f,-0.028819318f,-0.011942086f,0.000799777f,0.003605493f,0.002651814f};
    for (int i=0;i<1280;++i) {
        float sum=0;
        for (int j=0;j<19;++j) sum+=fir[j]*chunk[3*i+j];
        signal[i]=fminf(1.f,fmaxf(-1.f,sum/32768.f));
    }
    const char *events=tinyasr_session_push(bf_asr_live,signal,1280);
    if (!events) return (*env)->NewByteArray(env,0);
    jsize len=(jsize)strlen(events);
    jbyteArray bytes=(*env)->NewByteArray(env,len);
    if (bytes) (*env)->SetByteArrayRegion(env,bytes,0,len,(const jbyte*)events);
    return bytes;
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_SpeechBridge_close(
    JNIEnv *env, jclass cls)
{
    bf_session_end();
    tinyasr_free(bf_asr_models);
    bf_asr_models=NULL;
}
