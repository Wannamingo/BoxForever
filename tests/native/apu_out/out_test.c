/*
 * Device test of the APU's output (native/dev/apu/out.c): a real AAudio
 * stream drains the ring a producer keeps between apu.c's watermarks; the
 * stream is then lost the way AAudio reports a disconnect (its error
 * callback; no route change can be made from adb), and the ring must keep
 * draining (reopen_thread) until a new stream plays it again.
 *
 *   $NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/aarch64-linux-android28-clang -O1 -I. \
 *       tests/native/apu_out/out_test.c -laaudio -llog -o out_test
 *   adb push out_test /data/local/tmp/ && adb shell /data/local/tmp/out_test
 */
#include <stdarg.h>
#include <unistd.h>
#include <stdio.h>

#include "native/dev/apu/out.c"

/* The core's services out.c uses */
void nc_log(const char *tag, const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    printf("  [%s] ", tag);
    vprintf(fmt, ap);
    printf("\n");
    va_end(ap);
}

bool nc_apu_timeline_enabled;
void nc_apu_timeline_write(const char *event, uint32_t a, uint32_t b, uint32_t c) {}

static bool g_guest_paused;
static unsigned g_requested_speed = 100;

bool nc_paused(void)
{
    return g_guest_paused;
}

unsigned nc_ke_speed(void)
{
    return 100;
}

unsigned nc_ke_requested_speed(void)
{
    return g_requested_speed;
}

void apu_thread_start(pthread_t *t, const char *name, void *(*fn)(void *), void *arg, bool joinable)
{
    pthread_create(t, NULL, fn, arg);
    if (!joinable) {
        pthread_detach(*t);
    }
}

#define FRAME 1024              /* an EP frame, as apu.c pushes them */
#define SAMPLES 512             /* apu.c's callback size */

static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_wake = PTHREAD_COND_INITIALIZER;
static int g_high, g_pushed;
static bool g_stop;

/* apu.c's frame thread, reduced: a frame whenever the ring is under its
 * high watermark, else wait for a drain */
static void *producer(void *arg)
{
    static uint8_t frame[FRAME];
    pthread_mutex_lock(&g_mu);
    while (!g_stop) {
        if (apu_out_queued() < g_high) {
            apu_out_push(frame, FRAME);
            __atomic_add_fetch(&g_pushed, 1, __ATOMIC_RELAXED);
        } else {
            struct timespec ts;
            clock_gettime(CLOCK_REALTIME, &ts);
            ts.tv_nsec += 5000000;
            if (ts.tv_nsec >= 1000000000L) {
                ts.tv_nsec -= 1000000000L;
                ts.tv_sec++;
            }
            pthread_cond_timedwait(&g_wake, &g_mu, &ts);
        }
    }
    pthread_mutex_unlock(&g_mu);
    return NULL;
}

static int g_failed;

static void check(bool ok, const char *what)
{
    printf("%s: %s\n", ok ? "ok  " : "FAIL", what);
    g_failed += !ok;
}

static void check_snapshot_audio(void)
{
    uint8_t ring[FRAME], samples[FRAME], output[FRAME];
    memset(samples, 0x31, sizeof(samples));
    g_out.buf = ring;
    g_out.cap = sizeof(ring);
    g_out.wake = &g_wake;
    apu_out_push(samples, sizeof(samples));
    g_guest_paused = true;
    int bytes = fill(output, sizeof(output));
    check(bytes == -1 && apu_out_queued() == FRAME, "ordinary pause leaves queued audio alone");
    nc_audio_rewind_capture(true);
    bytes = fill(output, sizeof(output));
    check(bytes == FRAME && memcmp(output, samples, FRAME) == 0 && apu_out_queued() == 0,
          "rewind snapshot plays the real queued samples");
    nc_audio_rewind_capture(false);
    g_guest_paused = false;
    g_out.cap = 48 * FRAME;
    g_out.tail = 0;
    g_out.head = 16 * FRAME;
    nc_audio_set_rewind_buffer(true);
    check(nc_audio_rewind_ready(), "the ordinary-speed reserve is ready");
    g_requested_speed = 200;
    check(!nc_audio_rewind_ready(), "a pending 2x press defers snapshots until the ring is ready");
    g_out.head = 40 * FRAME;
    check(nc_audio_rewind_ready(), "snapshots resume when the faster reserve is ready");
    g_requested_speed = 100;
    nc_audio_set_rewind_buffer(false);
    g_out.head = g_out.tail = 0;
}

/* frames pushed (the ring drained) and callbacks over one second */
static void second(int *pushed, uint32_t *cb, uint32_t *short_cb)
{
    uint32_t c, s;
    apu_out_stats(&c, &s);
    const int p0 = __atomic_load_n(&g_pushed, __ATOMIC_RELAXED);
    sleep(1);
    *pushed = __atomic_load_n(&g_pushed, __ATOMIC_RELAXED) - p0;
    apu_out_stats(cb, short_cb);
}

int main(void)
{
    check_snapshot_audio();
    int prime;
    const int drain = apu_out_open(48 * FRAME, SAMPLES, &g_wake, &prime);
    check(g_out.stream != NULL, "a stream opened");
    if (!g_out.stream) return 1;
    const int burst = apu_out_burst_frames();
    check(burst == AAudioStream_getFramesPerBurst(g_out.stream), "device burst published");
    const ApuOutputLimits limits = apu_output_limits(0, 100, drain, 48 * FRAME, FRAME, 0, burst);
    g_high = limits.high;
    printf("  callback=%d burst=%d prime=%d low=%d high=%d\n", SAMPLES, burst, prime, limits.low, g_high);
    static uint8_t silence[FRAME];
    while (apu_out_queued() < MAX(prime, limits.low)) apu_out_push(silence, FRAME);
    check(!g_out.started, "no playback before the initial fill");
    apu_out_start();
    pthread_t t;
    pthread_create(&t, NULL, producer, NULL);
    sleep(1);                   /* the stream starting */

    int pushed;
    uint32_t cb, short_cb;
    second(&pushed, &cb, &short_cb);
    printf("  playing: %d frames pushed, %u callbacks, %u short\n", pushed, cb, short_cb);
    check(cb >= 20 && pushed >= 160, "the stream drains the ring (~94 callbacks, ~188 frames a second)");
    check(short_cb == 0, "no short callbacks");

    AAudioStream *lost = g_out.stream;
    on_error(lost, NULL, AAUDIO_ERROR_DISCONNECTED);
    on_error(lost, NULL, AAUDIO_ERROR_DISCONNECTED);    /* a second report: one reopen */
    second(&pushed, &cb, &short_cb);
    printf("  after the loss: %d frames pushed, %u callbacks\n", pushed, cb);
    check(pushed >= 160, "the ring kept draining at the device's rate");

    /* (the new stream can have the closed one's address) */
    pthread_mutex_lock(&g_out.mu);
    AAudioStream *now = g_out.stream;
    pthread_mutex_unlock(&g_out.mu);
    check(now != NULL, "a new stream opened");
    if (!now) return 1;
    check(apu_out_burst_frames() == AAudioStream_getFramesPerBurst(now), "burst refreshed on reopen");
    check(!__atomic_load_n(&g_out.reopening, __ATOMIC_ACQUIRE), "reopen_thread finished");

    second(&pushed, &cb, &short_cb);
    printf("  playing again: %d frames pushed, %u callbacks, %u short\n", pushed, cb, short_cb);
    check(cb >= 20 && pushed >= 160, "the new stream drains the ring");

    on_error((AAudioStream *)&g_failed, NULL, AAUDIO_ERROR_DISCONNECTED);  /* not the current one */
    usleep(100000);
    check(g_out.stream == now && !g_out.reopening, "an error from another stream is ignored");

    nc_audio_set_paused(true);
    second(&pushed, &cb, &short_cb);
    check(cb == 0, "paused: no callbacks");
    nc_audio_set_paused(false);
    sleep(1);
    second(&pushed, &cb, &short_cb);
    check(cb >= 20, "resumed: callbacks again");

    pthread_mutex_lock(&g_mu);
    g_stop = true;
    pthread_mutex_unlock(&g_mu);
    pthread_join(t, NULL);
    printf("%s\n", g_failed ? "FAILED" : "all passed");
    return g_failed != 0;
}
