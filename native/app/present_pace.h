#ifndef NC_PRESENT_PACE_H
#define NC_PRESENT_PACE_H

#include <stdint.h>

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
