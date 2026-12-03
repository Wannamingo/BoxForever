#ifndef HAKUX_HLE_PB_SCANOUT_TIMING_H
#define HAKUX_HLE_PB_SCANOUT_TIMING_H

#include <stdbool.h>
#include <stdint.h>

static inline bool pb_scanout_no_flip(int64_t now, int64_t last_swap)
{
    return last_swap > 0 && now - last_swap > 500000000;
}

static inline bool pb_scanout_due(int64_t now, int64_t shown, int64_t last_swap)
{
    const int64_t since = shown ? shown : last_swap;
    const int64_t idle = pb_scanout_no_flip(now, last_swap) ? 8000000 : 100000000;
    return since > 0 && now - since > idle;
}

#endif
