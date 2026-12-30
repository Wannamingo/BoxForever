/*
 * hakuX native core — the APU's output: 48 kHz 16-bit stereo on AAudio.
 *
 * The frame thread pushes each EP frame (256 samples, 1024 bytes) into a
 * ring; AAudio's data callback drains it. One producer and one consumer, so
 * the ring is two counters: the producer publishes its writes with the head
 * (release), the callback its reads with the tail. A stream lost (AAudio's
 * error callback: a headset or Bluetooth device coming or going, a route
 * change) or none opened: a thread drains the ring at the device's rate
 * instead (the sound goes nowhere, the APU keeps its timing) and opens a
 * stream again (reopen_thread).
 */
#include "native/dev/apu/apu_int.h"
#include "native/dev/apu/output_policy.h"
#include "native/dev/dev.h"
#include "native/kernel/kernel.h"

#include <aaudio/AAudio.h>
#include "native/dev/apu/speaker_dsp.h"
#ifdef BF_TINYASR
#include "native/dev/apu/speech_ring.h"
#endif
#include <time.h>

#define OUT_RATE 48000
#define OUT_FRAME_BYTES 4   /* a stereo sample: two 16-bit channels */
#define REOPEN_NS 1000000000LL  /* a failed open is tried again after this */

/* One EP block of mixed audio. Replay has its own bounded queue, so a slow
 * encoder can never hold up the APU or consume the speaker's samples. */
#define REPLAY_BYTES 1024
#define REPLAY_BLOCKS 48
static struct {
    pthread_mutex_t lock;
    bool enabled, gap;
    unsigned head, count;
    int64_t next_ns;
    struct {
        int64_t time_ns;
        uint8_t pcm[REPLAY_BYTES];
    } blocks[REPLAY_BLOCKS];
} g_replay = { .lock = PTHREAD_MUTEX_INITIALIZER };

void nc_audio_replay_enable(bool enabled)
{
    pthread_mutex_lock(&g_replay.lock);
    g_replay.head = g_replay.count = 0;
    g_replay.next_ns = 0;
    __atomic_store_n(&g_replay.gap, false, __ATOMIC_RELAXED);
    __atomic_store_n(&g_replay.enabled, enabled, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&g_replay.lock);
}

int64_t nc_audio_replay_read(void *dst, int64_t capacity)
{
    if (!dst || capacity < REPLAY_BYTES) return -1;
    int64_t timestamp = -1;
    pthread_mutex_lock(&g_replay.lock);
    if (g_replay.count) {
        unsigned slot = (g_replay.head + REPLAY_BLOCKS - g_replay.count) % REPLAY_BLOCKS;
        memcpy(dst, g_replay.blocks[slot].pcm, REPLAY_BYTES);
        timestamp = g_replay.blocks[slot].time_ns;
        g_replay.count--;
    }
    pthread_mutex_unlock(&g_replay.lock);
    return timestamp;
}

static void replay_audio(const void *frame, int bytes)
{
    if (bytes != REPLAY_BYTES || !__atomic_load_n(&g_replay.enabled, __ATOMIC_ACQUIRE)) return;
    if (pthread_mutex_trylock(&g_replay.lock) != 0) {
        __atomic_store_n(&g_replay.gap, true, __ATOMIC_RELAXED);
        return;
    }
    if (__atomic_load_n(&g_replay.enabled, __ATOMIC_RELAXED)) {
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        const int64_t t = (int64_t)now.tv_sec * 1000000000 + now.tv_nsec;
        if (__atomic_exchange_n(&g_replay.gap, false, __ATOMIC_RELAXED) ||
            !g_replay.next_ns || g_replay.next_ns + 30000000 < t) {
            g_replay.next_ns = MAX(t, g_replay.next_ns);
        }
        unsigned slot = g_replay.head;
        memcpy(g_replay.blocks[slot].pcm, frame, REPLAY_BYTES);
        g_replay.blocks[slot].time_ns = g_replay.next_ns;
        g_replay.next_ns += (int64_t)(REPLAY_BYTES / OUT_FRAME_BYTES) * 1000000000 / OUT_RATE;
        g_replay.head = (slot + 1) % REPLAY_BLOCKS;
        if (g_replay.count < REPLAY_BLOCKS) g_replay.count++;
    }
    pthread_mutex_unlock(&g_replay.lock);
}

/* Output gain only: muted audio still drains the ring and preserves APU timing. */
static int g_output_volume = 100;
static uint32_t g_sound_config;
static BfDsp g_dsp;
void nc_audio_effects(int gain, int low, int mid, int high, int flags);
void nc_audio_effects(int gain, int low, int mid, int high, int flags)
{
    __atomic_store_n(&g_sound_config, bf_sound(gain,low,mid,high,flags), __ATOMIC_RELEASE);
}
void nc_audio_set_volume(int percent, bool muted)
{
    percent = MAX(0, MIN(percent, 100));
    __atomic_store_n(&g_output_volume, muted ? 0 : percent, __ATOMIC_RELAXED);
}

static struct {
    uint8_t *buf;
    uint32_t cap;
    uint64_t head, tail;     /* bytes written, bytes read */
    int burst_frames;        /* published on stream open and route changes */
    int samples;             /* the callback's size, in frames */
    pthread_cond_t *wake;
    pthread_mutex_t mu;      /* stream, started, app_paused across producer, activity and recovery */
    AAudioStream *stream;    /* NULL: none (reopen_thread drains the ring) */
    bool started, app_paused;
    bool reopening;          /* reopen_thread runs */
    uint32_t callbacks, short_callbacks;
} g_out = { .mu = PTHREAD_MUTEX_INITIALIZER };

static uint64_t g_short_device_callbacks, g_missing_device_frames;
static bool g_rewind_buffer, g_rewind_capture;

void nc_audio_set_rewind_buffer(bool enabled)
{
    __atomic_store_n(&g_rewind_buffer, enabled, __ATOMIC_RELEASE);
}

bool apu_out_rewind_buffered(void)
{
    return __atomic_load_n(&g_rewind_buffer, __ATOMIC_ACQUIRE);
}

int apu_out_rewind_reserve(unsigned speed)
{
    const int milliseconds = speed == 200 ? 112 : 96;
    return milliseconds * (OUT_RATE / 1000) * OUT_FRAME_BYTES * speed / 100;
}

bool nc_audio_rewind_ready(void)
{
    if (!apu_out_rewind_buffered() || !g_out.cap) return true;
    /* A pending R1 press can double consumption before the ring has reached
     * the new watermark. Give the producer time to build that reserve. */
    const unsigned running = nc_ke_speed();
    const unsigned requested = nc_ke_requested_speed();
    const unsigned speed = MAX(running, requested);
    const int slack = 16 * (OUT_RATE / 1000) * OUT_FRAME_BYTES * speed / 100;
    const int minimum = MIN(apu_out_rewind_reserve(speed) - slack, (int)g_out.cap - 2 * REPLAY_BYTES);
    return apu_out_queued() >= minimum;
}

void nc_audio_rewind_capture(bool active)
{
    __atomic_store_n(&g_rewind_capture, active, __ATOMIC_RELEASE);
}

void nc_audio_report_gaps(uint64_t *callbacks, uint64_t *frames)
{
    *callbacks = __atomic_load_n(&g_short_device_callbacks, __ATOMIC_RELAXED);
    *frames = __atomic_load_n(&g_missing_device_frames, __ATOMIC_RELAXED);
}

int apu_out_burst_frames(void)
{
    return __atomic_load_n(&g_out.burst_frames, __ATOMIC_RELAXED);
}

int apu_out_queued(void)
{
    return (int)(apu_ld_acq(&g_out.head) - apu_ld_acq(&g_out.tail));
}

void apu_out_push(const void *frame, int bytes)
{
    if (__atomic_load_n(&nc_apu_timeline_enabled, __ATOMIC_RELAXED)) {
        const int16_t *samples = frame;
        int peak = 0;
        for (int i = 0; i < bytes / (int)sizeof(*samples); ++i) peak = MAX(peak, abs(samples[i]));
        NC_APU_EVENT("pcm", bytes / OUT_FRAME_BYTES, peak, apu_out_queued() / OUT_FRAME_BYTES);
    }
    const uint64_t head = g_out.head;
    assert(head + (uint64_t)bytes - apu_ld_acq(&g_out.tail) <= g_out.cap);
    const uint32_t at = (uint32_t)(head % g_out.cap);
    const uint32_t first = MIN((uint32_t)bytes, g_out.cap - at);
    memcpy(g_out.buf + at, frame, first);
    memcpy(g_out.buf, (const uint8_t *)frame + first, (uint32_t)bytes - first);
    apu_st_rel(&g_out.head, head + (uint64_t)bytes);
    replay_audio(frame, bytes);
#ifdef BF_TINYASR
    bf_speech_push(frame, (unsigned)bytes / OUT_FRAME_BYTES);
#endif
}

static int pop(uint8_t *out, int bytes)
{
    const uint64_t tail = g_out.tail;
    const int n = (int)MIN((uint64_t)bytes, apu_ld_acq(&g_out.head) - tail);
    const uint32_t at = (uint32_t)(tail % g_out.cap);
    const uint32_t first = MIN((uint32_t)n, g_out.cap - at);
    memcpy(out, g_out.buf + at, first);
    memcpy(out + first, g_out.buf, (uint32_t)n - first);
    apu_st_rel(&g_out.tail, tail + (uint64_t)n);
    return n;
}

/* Consume guest samples at the selected speed, at the device's usual rate.
 * The phase carries a half sample across callbacks at 150%. */
static int pop_fast(uint8_t *out, int bytes, unsigned rate)
{
    static unsigned phase;
    const uint64_t tail = g_out.tail;
    const uint64_t available = (apu_ld_acq(&g_out.head) - tail) / OUT_FRAME_BYTES;
    const unsigned frames = (unsigned)(bytes / OUT_FRAME_BYTES);
    unsigned n = 0;
    while (n < frames && (phase + (n + 1) * rate) / 100 <= available) {
        const uint64_t sample = (phase + n * rate) / 100;
        const uint32_t at = (uint32_t)((tail + sample * OUT_FRAME_BYTES) % g_out.cap);
        memcpy(out + n * OUT_FRAME_BYTES, g_out.buf + at, OUT_FRAME_BYTES);
        n++;
    }
    const unsigned advance = phase + n * rate;
    phase = advance % 100;
    apu_st_rel(&g_out.tail, tail + (advance / 100) * OUT_FRAME_BYTES);
    return (int)(n * OUT_FRAME_BYTES);
}

void apu_out_stats(uint32_t *callbacks, uint32_t *short_callbacks)
{
    *callbacks = apu_xchg(&g_out.callbacks, 0);
    *short_callbacks = apu_xchg(&g_out.short_callbacks, 0);
}

/* One callback's worth: what the ring has, the rest silence (a short
 * callback). It never waits: the callback runs on the device's real-time
 * thread. A rewind snapshot drains the queued samples while the APU is
 * quiesced. An ordinary pause keeps the ring untouched. */
static int fill(uint8_t *stream, int bytes)
{
    if (nc_paused() && !__atomic_load_n(&g_rewind_capture, __ATOMIC_ACQUIRE)) {
        memset(&g_dsp, 0, sizeof(g_dsp));
        memset(stream, 0, (size_t)bytes);
        return -1;
    }
    const unsigned speed = nc_ke_speed();
    const uint32_t config = __atomic_load_n(&g_sound_config, __ATOMIC_ACQUIRE);
    int n;
    if ((config & (8u << 19)) && speed == 100 &&
        !__atomic_load_n(&g_rewind_buffer, __ATOMIC_ACQUIRE) &&
        !__atomic_load_n(&g_rewind_capture, __ATOMIC_ACQUIRE)) {
        const uint64_t tail = g_out.tail;
        const unsigned avail = (unsigned)(apu_ld_acq(&g_out.head) - tail) / 4;
        unsigned taken;
        n = 4 * (int)bf_resample(&g_dsp, (const int16_t *)g_out.buf, g_out.cap/4,
            (unsigned)((tail % g_out.cap)/4), avail, MIN((unsigned)g_out.samples*2, g_out.cap/8),
            (int16_t *)stream, bytes/4, &taken);
        apu_st_rel(&g_out.tail, tail + 4u*taken);
    } else {
        g_dsp.phase = 0;
        g_dsp.ppm = 0;
        n = speed == 100 ? pop(stream, bytes) : pop_fast(stream, bytes, speed);
    }
    apu_inc(&g_out.callbacks);
    if (n < bytes) {
        apu_inc(&g_out.short_callbacks);
        memset(stream + n, 0, (size_t)(bytes - n));
    }
    const int gain = __atomic_load_n(&g_output_volume, __ATOMIC_RELAXED);
    bf_mix(&g_dsp, config, (int16_t *)stream, n/4, gain);
    pthread_cond_broadcast(g_out.wake);
    return n;
}

static aaudio_data_callback_result_t on_data(AAudioStream *s, void *user, void *data, int32_t frames)
{
    const int requested = frames * OUT_FRAME_BYTES;
    const int supplied = fill(data, requested);
    if (supplied >= 0 && supplied < requested) {
        NC_APU_EVENT("audio_short", frames, supplied / OUT_FRAME_BYTES, apu_out_queued() / OUT_FRAME_BYTES);
        __atomic_add_fetch(&g_short_device_callbacks, 1, __ATOMIC_RELAXED);
        __atomic_add_fetch(&g_missing_device_frames, (requested - supplied) / OUT_FRAME_BYTES, __ATOMIC_RELAXED);
    }
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void on_error(AAudioStream *s, void *user, aaudio_result_t error);

/* A stream on the default device, not started; NULL (*r: why) if none opens */
static AAudioStream *open_stream(aaudio_result_t *r)
{
    AAudioStreamBuilder *b = NULL;
    AAudioStream *s = NULL;
    *r = AAudio_createStreamBuilder(&b);
    if (*r == AAUDIO_OK) {
        AAudioStreamBuilder_setSampleRate(b, OUT_RATE);
        AAudioStreamBuilder_setChannelCount(b, 2);
        AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_I16);
        AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
        AAudioStreamBuilder_setFramesPerDataCallback(b, g_out.samples);
        AAudioStreamBuilder_setDataCallback(b, on_data, NULL);
        AAudioStreamBuilder_setErrorCallback(b, on_error, NULL);
        *r = AAudioStreamBuilder_openStream(b, &s);
        AAudioStreamBuilder_delete(b);
        if (*r != AAUDIO_OK) {
            s = NULL;
        }
    }
    const int burst = s ? AAudioStream_getFramesPerBurst(s) : 0;
    __atomic_store_n(&g_out.burst_frames, burst, __ATOMIC_RELAXED);
    return s;
}

/* g_out.mu held: the stream started (false: it would not) */
static bool start_locked(void)
{
    const aaudio_result_t r = AAudioStream_requestStart(g_out.stream);
    if (r != AAUDIO_OK) {
        nc_log("hakuX-apu", "output stream: start failed (%s)", AAudio_convertResultToText(r));
    }
    return r == AAUDIO_OK;
}

/* The stream lost or none opened: the one in g_out.stream (if any) closed,
 * then a stream opened again every REOPEN_NS until one starts. Meanwhile
 * this thread drains the ring at the device's rate (one consumer at a time:
 * the old stream is closed before, and the new one started after). */
static void *reopen_thread(void *arg)
{
    pthread_mutex_lock(&g_out.mu);
    AAudioStream *old = g_out.stream;
    g_out.stream = NULL;
    pthread_mutex_unlock(&g_out.mu);
    if (old) {
        AAudioStream_requestStop(old);
        AAudioStream_close(old);        /* no more callbacks from it */
    }

    static uint8_t buf[16384];
    const int len = MIN(g_out.samples * OUT_FRAME_BYTES, (int)sizeof(buf));
    const long period_ns = (long)((int64_t)(len / OUT_FRAME_BYTES) * 1000000000LL / OUT_RATE);
    struct timespec next;
    clock_gettime(CLOCK_MONOTONIC, &next);
    int64_t waited_ns = REOPEN_NS;      /* since the last try: try at once */
    bool said = false;
    for (;;) {
        if (waited_ns >= REOPEN_NS) {
            waited_ns = 0;
            aaudio_result_t r;
            AAudioStream *s = open_stream(&r);
            if (s) {
                pthread_mutex_lock(&g_out.mu);
                g_out.stream = s;
                const bool ok = !g_out.started || g_out.app_paused || start_locked();
                if (ok) {
                    /* a later loss starts a new reopen_thread */
                    __atomic_store_n(&g_out.reopening, false, __ATOMIC_RELEASE);
                } else {
                    g_out.stream = NULL;
                }
                pthread_mutex_unlock(&g_out.mu);
                if (ok) {
                    nc_log("hakuX-apu", "output stream open again");
                    return NULL;
                }
                AAudioStream_close(s);
            } else if (!said) {
                said = true;
                nc_log("hakuX-apu", "no output stream (AAudio: %s); draining without sound, "
                       "trying again each second", AAudio_convertResultToText(r));
            }
        }
        next.tv_nsec += period_ns;
        while (next.tv_nsec >= 1000000000L) {
            next.tv_nsec -= 1000000000L;
            next.tv_sec++;
        }
        clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &next, NULL);
        fill(buf, len);
        waited_ns += period_ns;
    }
}

/* false: reopen_thread already runs */
static bool reopen(void)
{
    if (__atomic_exchange_n(&g_out.reopening, true, __ATOMIC_ACQ_REL)) {
        return false;
    }
    pthread_t t;
    apu_thread_start(&t, "apu.reopen", reopen_thread, NULL, false);
    return true;
}

/* AAudio's own thread, after the stream is lost (disconnected): it is
 * closed and opened again on another thread, never in this callback. One
 * from a stream no longer current (reopen_thread clears it before closing
 * it; none come after the close) is ignored. */
static void on_error(AAudioStream *s, void *user, aaudio_result_t error)
{
    pthread_mutex_lock(&g_out.mu);
    const bool current = s == g_out.stream;
    pthread_mutex_unlock(&g_out.mu);
    if (current && reopen()) {
        nc_log("hakuX-apu", "output stream lost (%s); opening it again",
               AAudio_convertResultToText(error));
    }
}

int apu_out_open(int capacity_bytes, int samples, pthread_cond_t *wake, int *prime_bytes)
{
    g_out.buf = calloc(1, (size_t)capacity_bytes);
    g_out.cap = (uint32_t)capacity_bytes;
    g_out.samples = samples;
    g_out.wake = wake;

    aaudio_result_t r;
    AAudioStream *s = open_stream(&r);
    const int frames = s ? AAudioStream_getBufferSizeInFrames(s) : 0;
    *prime_bytes = apu_prime_bytes(frames, samples, capacity_bytes, REPLAY_BYTES);
    pthread_mutex_lock(&g_out.mu);
    g_out.stream = s;
    pthread_mutex_unlock(&g_out.mu);
    if (!s) {
        reopen();
    }
    return samples * OUT_FRAME_BYTES;
}

void apu_out_start(void)
{
    pthread_mutex_lock(&g_out.mu);
    g_out.started = true;
    if (g_out.stream && !g_out.app_paused && !start_locked()) {
        reopen();
    }
    pthread_mutex_unlock(&g_out.mu);
}

/* The emulation paused with the activity (app_main.c): the stream stops
 * pulling silence meanwhile, and starts again on resuming. */
void nc_audio_set_paused(bool on)
{
    pthread_mutex_lock(&g_out.mu);
    g_out.app_paused = on;
    if (g_out.stream && g_out.started) {
        if (on) {
            AAudioStream_requestPause(g_out.stream);
        } else if (!start_locked()) {
            reopen();
        }
    }
    pthread_mutex_unlock(&g_out.mu);
}
