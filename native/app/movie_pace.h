#ifndef NC_MOVIE_PACE_H
#define NC_MOVIE_PACE_H
#include <stdbool.h>
#include <stdint.h>

/* A new Bink stream can be preloaded before the last image changes.
 * Confirm the header against changed fronts before taking over pacing.
 * All time values here are monotonic nanoseconds, never Xbox clock ticks. */
typedef struct NcMovieClock {
    uint64_t stream, last, panel, period, target;
    unsigned good, bad;
    bool active;
} NcMovieClock;

static inline bool nc_movie_observe(NcMovieClock *c, uint64_t stream, uint64_t frame,
                                    uint64_t now)
{
    if (!stream || !frame || c->stream != stream || c->period != frame ||
        now <= c->last || now - c->last > 3 * frame + 50000000) {
        *c = (NcMovieClock){.stream = stream, .period = frame, .last = now};
        return false;
    }
    const uint64_t elapsed = now - c->last;
    c->last = now;
    if (elapsed < frame * 6 / 10 || elapsed > frame * 15 / 10) {
        c->good = 0;
        if (++c->bad >= 3) c->active = false;
    } else {
        c->bad = 0;
        if (c->good < 3) c->good++;
        if (c->good >= 3) c->active = true;
    }
    if (!c->active) c->target = 0;
    return c->active;
}

/* Advance by one source frame in wall time, then quantize to the nearest
 * panel tick. Never accumulate rounded refresh counts. Keep at most one
 * source frame of lookahead and re-anchor after a stall or mode change. */
static inline uint64_t nc_movie_slot(NcMovieClock *c, uint64_t now,
                                     uint64_t tick, uint64_t panel)
{
    if (!c->active || panel < 5000000 || panel > 22000000 ||
        tick <= now || tick - now > panel || c->period < panel * 3 / 2) {
        c->target = 0;
        return 0;
    }
    uint64_t next = c->target + c->period;
    if (!c->target || c->panel > panel + 500000 || panel > c->panel + 500000 ||
        next <= now || next > now + c->period || next > now + 3 * panel) {
        // Allow a partial refresh for jitter without queuing a string of old frames.
        next = now + panel * 3 / 2;
    }
    c->panel = panel;
    c->target = next;
    const uint64_t steps = next > tick ? (next - tick + panel / 2) / panel : 0;
    return tick + steps * panel;
}
#endif
