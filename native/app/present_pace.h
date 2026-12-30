#ifndef NC_PRESENT_PACE_H
#define NC_PRESENT_PACE_H

#include <stdint.h>

/* Non-integral panel rates: land on the refresh nearest to the accumulated
 * deadline. Never round the accumulator itself (e.g. 45 on 60 would become 30).
 * A late frame or a new surface cannot generate a burst of catch-up presents. */
static inline uint64_t nc_present_deadline(uint64_t scheduled, uint64_t last,
                                          uint64_t interval, uint64_t tick, uint64_t panel)
{
    if (!last) return scheduled;
    uint64_t earliest = last + interval * 7 / 8;
    if (tick && panel >= 5000000 && panel <= 20000000 && interval > panel &&
        scheduled && interval % panel > 500000 && panel - interval % panel > 500000) {
        const int64_t phase = (int64_t)tick + 300000;
        int64_t diff = (phase - (int64_t)scheduled) % (int64_t)panel;
        if (diff > (int64_t)panel / 2) diff -= (int64_t)panel;
        if (diff < -(int64_t)panel / 2) diff += (int64_t)panel;
        scheduled = (uint64_t)((int64_t)scheduled + diff);
        earliest = last + panel * 7 / 8;
    }
    return scheduled > earliest ? scheduled : earliest;
}

/* Use panel slots for integer divisors on high-refresh displays. Other
 * combinations keep the wall-clock limiter or native FIFO behaviour. */
static inline unsigned nc_present_panel_divisor(uint64_t interval, uint64_t panel)
{
    if (!interval || panel < 5000000 || panel > 12000000) {
        return 0;
    }
    const unsigned divisor = (interval + panel / 2) / panel;
    const uint64_t rounded = divisor * panel;
    const uint64_t delta = rounded > interval ? rounded - interval : interval - rounded;
    return delta <= 500000 ? divisor : 0;
}

/* Keep the selected refresh parity while following small phase corrections
 * from Choreographer. Skip missed slots instead of submitting a burst. */
static inline uint64_t nc_present_panel_slot(uint64_t now, uint64_t tick,
                                            uint64_t panel, unsigned divisor,
                                            uint64_t scheduled)
{
    const uint64_t phase = tick + 300000;
    if (!scheduled) {
        return phase;
    }
    const int64_t difference = (int64_t)phase - (int64_t)scheduled;
    const int64_t period = (int64_t)panel;
    int64_t correction = difference % period;
    if (correction > period / 2) {
        correction -= period;
    } else if (correction < -period / 2) {
        correction += period;
    }
    uint64_t slot = (uint64_t)((int64_t)scheduled + correction);
    if (now > slot + panel / 2) {
        const uint64_t interval = panel * divisor;
        const uint64_t late = now - slot - panel / 2;
        slot += (1 + (late - 1) / interval) * interval;
    }
    return slot;
}

#endif
