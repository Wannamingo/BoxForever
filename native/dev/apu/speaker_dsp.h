#ifndef BOXFOREVER_AUDIO_DSP_H
#define BOXFOREVER_AUDIO_DSP_H
#include <math.h>
#include <stdint.h>
#include <stdbool.h>
#include <string.h>

/* Stereo 48 kHz. Only the output consumer owns filter history. */
typedef struct {
    float bass[2], body[2], env;
    float low, mid, high, gain;
    uint32_t previous;
    unsigned phase;
    int ppm;
} BfDsp;

static inline uint32_t bf_sound(int gain, int low, int mid, int high, int flags)
{
    return (gain & 15) | (((low + 12) & 31) << 4) | (((mid + 12) & 31) << 9) |
           (((high + 12) & 31) << 14) | ((flags & 15) << 19);
}

static inline float bf_amp(int db) { return exp2f((float)db * 0.166096405f); }

static inline int16_t bf_limit(float v)
{
    /* Unity slope up to -1.4 dBFS, asymptotic ceiling and no wraparound. */
    float a = fabsf(v);
    if (a > 28000.f) a = 28000.f + 4767.f * ((a - 28000.f) / (a - 23233.f));
    return (int16_t)copysignf(a, v);
}

static inline void bf_mix(BfDsp *d, uint32_t config, int16_t *pcm, int frames, int volume)
{
    unsigned fx = (config >> 19) & 7;
    bool flat = !config || (config & 0x7ffff) == bf_sound(0,0,0,0,0);
    if (!config || (flat && !(fx & 3)) || !volume) {
        d->previous = 0;
        if (!volume) memset(pcm, 0, (size_t)frames * 4);
        else if (volume != 100 || (fx & 4)) {
            for (int i = 0; i < frames * 2; i += 2) {
                if (fx & 4) pcm[i] = pcm[i+1] = (int16_t)(((int)pcm[i]+pcm[i+1])/2);
                pcm[i] = (int16_t)(pcm[i]*volume/100);
                pcm[i+1] = (int16_t)(pcm[i+1]*volume/100);
            }
        }
        return;
    }
    if (config != d->previous) {
        d->gain = bf_amp(config & 15);
        d->low = bf_amp((int)((config >> 4) & 31) - 12 + ((fx & 1) ? 6 : 0));
        d->mid = bf_amp((int)((config >> 9) & 31) - 12);
        d->high = bf_amp((int)((config >> 14) & 31) - 12);
        d->env = 0;
        for (int c=0; c<2; ++c) d->bass[c] = d->body[c] = 0;
        d->previous = config;
    }
    const float gain = d->gain * volume * 0.01f;
    for (int i=0; i<frames*2; i+=2) {
        float v[2];
        for (int c=0; c<2; ++c) {
            float x = pcm[i+c];
            d->bass[c] += 0.020727f*(x-d->bass[c]);  /* 160 Hz */
            d->body[c] += 0.324768f*(x-d->body[c]);  /* 3 kHz */
            v[c] = d->bass[c]*d->low + (d->body[c]-d->bass[c])*d->mid + (x-d->body[c])*d->high;
        }
        if (fx & 4) v[0] = v[1] = (v[0]+v[1])*0.5f;
        float scale = gain;
        if (fx & 2) {
            float peak = fmaxf(fabsf(v[0]),fabsf(v[1]));
            d->env += (peak-d->env) * (peak > d->env ? 0.015f : 0.00015f);
            scale *= 2.0f / (1.0f + d->env / 10000.f);
        }
        pcm[i] = bf_limit(v[0]*scale);
        pcm[i+1] = bf_limit(v[1]*scale);
    }
}

/* Drift only. Slew at most 200 ppm per callback, limited to +/- 0.5%.
 * Read interpolated stereo from the consumer's snapshot of the ring. */
static inline unsigned bf_resample(BfDsp *d, const int16_t *ring, unsigned cap,
    unsigned at, unsigned available, unsigned target, int16_t *out, unsigned requested, unsigned *consumed)
{
    int error = (int)available - (int)target;
    int wanted = error > 1250 ? 5000 : error < -1250 ? -5000 : error*4;
    int change = wanted - d->ppm;
    d->ppm += change > 200 ? 200 : change < -200 ? -200 : change;
    unsigned n=0, pos=0, frac=d->phase;
    while (n < requested && pos < available) {
        unsigned a = ((at+pos)%cap)*2;
        unsigned b = pos+1 < available ? ((at+pos+1)%cap)*2 : a;
        for (int c=0;c<2;++c) {
            float x = ring[a+c], y = ring[b+c];
            out[2*n+c] = (int16_t)(x + (y-x)*(frac*0.000001f));
        }
        frac += (unsigned)(1000000+d->ppm);
        pos += frac/1000000;
        frac %= 1000000;
        n++;
    }
    *consumed = pos < available ? pos : available;
    d->phase = pos < available ? frac : 0;
    return n;
}
#endif
