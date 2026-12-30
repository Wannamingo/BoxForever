/* Output FIFO limits in bytes. One EP block must fit after throttle(). */
#ifndef NATIVE_DEV_APU_OUTPUT_POLICY_H
#define NATIVE_DEV_APU_OUTPUT_POLICY_H

#include <stdint.h>

typedef struct {
    int low, high;
} ApuOutputLimits;

static inline ApuOutputLimits apu_output_limits(uint32_t title, unsigned speed,
                                                int callback, int capacity, int ep,
                                                int rewind_reserve, int burst_frames)
{
    const int room = capacity - ep;
    ApuOutputLimits limits = {
        callback < room ? callback : room,
        3 * callback < room ? 3 * callback : room,
    };
    /* Burnout 3 races on Rotate can exhaust the default 10.7 ms floor.
     * Reserve six 512-frame callbacks (64 ms) at 48 kHz stereo S16.
     * Respect the latency presets, fast forward and rewind's own reserve. */
    int reserve = rewind_reserve;
    if (!reserve && title == 0x4541005bu && speed == 100 && callback == 512 * 4) {
        reserve = 6 * callback;
    } else if (!reserve && speed == 100 && callback == 512 * 4 && burst_frames > 512) {
        /* A shared mixer can pull several callbacks in one burst. Keep
         * one further callback for the producer to wake and refill. Cap
         * this floor at four callbacks even on long-latency routes. */
        reserve = (burst_frames <= 1024 ? 3 : 4) * callback;
    }
    if (reserve > 0) {
        if (reserve > room - callback) reserve = room - callback;
        if (reserve > limits.low) limits.low = reserve;
        const int high = limits.low + 2 * callback;
        if (high > limits.high) limits.high = high < room ? high : room;
    }
    return limits;
}

/* AAudio may fill a whole track in a burst on start. On Rotate this is
 * 3848 frames, rounded up to eight 512-frame callbacks. Bound the initial
 * burst to 4096 frames even on high-latency routes. Never wait for more
 * than the producer can queue, even with a small debug FIFO. */
static inline int apu_prime_bytes(int track_frames, int callback_frames, int capacity, int ep)
{
    if (track_frames <= 0) return 0;
    const int frames = track_frames < 4096 ? track_frames : 4096;
    const int count = (frames + callback_frames - 1) / callback_frames;
    const int bytes = count * callback_frames * 4;
    const int target = bytes < 4096 * 4 ? bytes : 4096 * 4;
    return target < capacity - ep ? target : capacity - ep;
}

#endif
