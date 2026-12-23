#ifndef HLE_FRAMEGEN_POLICY_H
#define HLE_FRAMEGEN_POLICY_H

#include <stdbool.h>
#include <stdint.h>

enum { HLE_FG_STABLE_INTERVALS = 5, HLE_FG_COOLDOWN_MS = 750 };

typedef struct HleFgBudget {
    uint64_t cooldown_until_ns;
    uint64_t gpu_ns;            /* most recent completed midpoint */
    uint64_t slot_ns;
    unsigned stable;
} HleFgBudget;

static inline bool hle_fg_cadence(HleFgBudget *budget, uint64_t interval_ns)
{
    /* A 30 Hz guest should deliver about one frame every 33.3 ms. */
    if (interval_ns < 29000000ull || interval_ns > 36000000ull) {
        budget->stable = 0;
    } else if (budget->stable < HLE_FG_STABLE_INTERVALS) {
        budget->stable++;
    }
    return budget->stable == HLE_FG_STABLE_INTERVALS;
}

static inline void hle_fg_cost(HleFgBudget *budget, uint64_t now_ns, uint64_t gpu_ns)
{
    budget->gpu_ns = gpu_ns;
    if (!gpu_ns || gpu_ns > budget->slot_ns * 3 / 4) {
        /* Leave time for the original frame and the compositor. */
        budget->cooldown_until_ns = now_ns + HLE_FG_COOLDOWN_MS * 1000000ull;
    }
}

static inline bool hle_fg_has_budget(const HleFgBudget *budget, uint64_t now_ns,
                                     uint64_t guest_ns, uint64_t desired_ns, bool in_flight)
{
    if (!budget->slot_ns || in_flight || now_ns < budget->cooldown_until_ns ||
        guest_ns > now_ns || now_ns - guest_ns > budget->slot_ns * 2 + 4000000ull) {
        return false;
    }
    /* Allow a single probe after cooldown, using a conservative estimate. */
    const uint64_t estimate = budget->gpu_ns && budget->gpu_ns < budget->slot_ns * 3 / 4 ?
                              budget->gpu_ns : budget->slot_ns * 3 / 4;
    return !desired_ns || (desired_ns > now_ns && desired_ns - now_ns > estimate + 2000000ull);
}

#endif
