/*
 * Android's compatibility policy for the 3.1.5 SWAP cadence.
 */
#ifndef HW_XBOX_HLE_FRONT_SWAP_PACE_H
#define HW_XBOX_HLE_FRONT_SWAP_PACE_H

#include <stdbool.h>
#include <stdint.h>

typedef enum HleSwapPace {
    HLE_SWAP_PACE_OFF,
    HLE_SWAP_PACE_CONFLICT,
    HLE_SWAP_PACE_FORCE,
} HleSwapPace;

/* The window keeps its configured limit. An armed trace can override the
 * compatibility selection for an A/B run (negative means automatic). */
static inline HleSwapPace hle_swap_pace_select(unsigned limit, bool uncap, int override)
{
    if (limit != 60 || override == 0) {
        return HLE_SWAP_PACE_OFF;
    }
    if (override > 0) {
        return HLE_SWAP_PACE_FORCE;
    }
    return uncap ? HLE_SWAP_PACE_CONFLICT : HLE_SWAP_PACE_OFF;
}

static inline bool hle_swap_pace_matches(HleSwapPace mode, uint32_t title_id)
{
    return mode == HLE_SWAP_PACE_FORCE ||
           (mode == HLE_SWAP_PACE_CONFLICT &&
            (title_id == 0x5343000Au || title_id == 0x5343000Cu));
}

#endif
