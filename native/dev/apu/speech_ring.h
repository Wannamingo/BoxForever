/* Game-only tap. There is no waiting, allocation, JNI or inference on the
 * producer. One reader, supervised by the translation worker. */
#include <pthread.h>
#include <stdint.h>
#include <string.h>

#define BF_RING 48000
static struct {
    pthread_mutex_t lock;
    int enabled, overflow;
    unsigned count, tail;
    int16_t mono[BF_RING];
} bf_speech = { .lock = PTHREAD_MUTEX_INITIALIZER };

void bf_speech_active(int on)
{
    pthread_mutex_lock(&bf_speech.lock);
    bf_speech.count = bf_speech.tail = bf_speech.overflow = 0;
    __atomic_store_n(&bf_speech.enabled, on, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&bf_speech.lock);
}

static void bf_speech_push(const int16_t *src, unsigned frames)
{
    if (!__atomic_load_n(&bf_speech.enabled, __ATOMIC_ACQUIRE)) return;
    if (pthread_mutex_trylock(&bf_speech.lock)) return;
    if (frames > BF_RING) { src += (frames-BF_RING)*2; frames = BF_RING; }
    if (bf_speech.count + frames > BF_RING) {
        bf_speech.count = 0;
        bf_speech.overflow = 1;
    }
    unsigned at = (bf_speech.tail + bf_speech.count) % BF_RING;
    for (unsigned i = 0; i < frames; ++i) {
        bf_speech.mono[at] = (int16_t)(((int)src[2*i]+src[2*i+1])/2);
        if (++at == BF_RING) at = 0;
    }
    bf_speech.count += frames;
    pthread_mutex_unlock(&bf_speech.lock);
}

int bf_speech_pull(int16_t *out, unsigned n)
{
    int result = 0;
    pthread_mutex_lock(&bf_speech.lock);
    if (bf_speech.overflow) {
        bf_speech.overflow = 0;
        result = -1;
    } else if (bf_speech.count >= n) {
        unsigned first = BF_RING - bf_speech.tail;
        if (first > n) first = n;
        memcpy(out, bf_speech.mono + bf_speech.tail, first*sizeof(*out));
        memcpy(out+first, bf_speech.mono, (n-first)*sizeof(*out));
        bf_speech.count -= n;
        bf_speech.tail = (bf_speech.tail + n) % BF_RING;
        result = (int)n;
    }
    pthread_mutex_unlock(&bf_speech.lock);
    return result;
}
