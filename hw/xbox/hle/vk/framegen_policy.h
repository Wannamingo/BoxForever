#ifndef HLE_FRAMEGEN_POLICY_H
#define HLE_FRAMEGEN_POLICY_H

#include <stdbool.h>
#include <stdint.h>
#include <string.h>

enum { HLE_FG_STABLE_INTERVALS = 5, HLE_FG_COOLDOWN_MS = 750, HLE_FG_SLOW_SAMPLES = 3,
       HLE_FG_GOOD_SAMPLES = 4, HLE_FG_RETRY_MS = 100 };

typedef struct HleFgBudget {
    uint64_t cooldown_until_ns;
    uint64_t gpu_ns;            /* most recent completed midpoint */
    uint64_t slot_ns;
    uint64_t previous_interval_ns;
    unsigned stable;
    unsigned slow_samples, good_samples;
} HleFgBudget;

static inline bool hle_fg_cadence(HleFgBudget *budget, uint64_t interval_ns)
{
    /* A 30 Hz guest should deliver about one frame every 33.3 ms. */
    const uint64_t previous = budget->previous_interval_ns;
    budget->previous_interval_ns = interval_ns;
    /* Once locked, allow a late/early pair around 30 Hz. Neither a 60 Hz
     * source nor two sustained 24 Hz intervals may keep the lock. */
    const bool paired = budget->stable == HLE_FG_STABLE_INTERVALS &&
                        interval_ns >= 25000000ull && interval_ns <= 42000000ull &&
                        previous >= 25000000ull && previous <= 42000000ull &&
                        previous + interval_ns >= 60500000ull && previous + interval_ns <= 72000000ull;
    if (!paired && (interval_ns < 29000000ull || interval_ns > 36000000ull)) {
        budget->stable = 0;
    } else if (budget->stable < HLE_FG_STABLE_INTERVALS) {
        budget->stable++;
    }
    return budget->stable == HLE_FG_STABLE_INTERVALS;
}

static inline void hle_fg_cost(HleFgBudget *budget, uint64_t now_ns, uint64_t gpu_ns, bool asynchronous)
{
    budget->gpu_ns = gpu_ns;
    const bool slow = budget->slot_ns && gpu_ns > budget->slot_ns * 3 / 4;
    if (!slow) budget->slow_samples = 0;
    else if (budget->slow_samples < HLE_FG_SLOW_SAMPLES) ++budget->slow_samples;
    if (!gpu_ns || !budget->slot_ns || slow) {
        /* A semaphore-backed midpoint that finished inside one slot after
         * four good samples can be retried sooner. A second spike, missing
         * timestamps or a full missed slot always keep the long cooldown. */
        const bool retry = asynchronous && slow && gpu_ns < budget->slot_ns &&
                           budget->good_samples == HLE_FG_GOOD_SAMPLES;
        const unsigned delay = retry ? HLE_FG_RETRY_MS : HLE_FG_COOLDOWN_MS;
        budget->cooldown_until_ns = now_ns + delay * 1000000ull;
        budget->good_samples = 0;
    } else if (budget->good_samples < HLE_FG_GOOD_SAMPLES) {
        ++budget->good_samples;
    }
}

/* RG Rotate's G52 consistently spends a whole display slot at full size.
 * Avoid building two Vulkan pipelines back to back on the measured GPU. */
static inline bool hle_fg_start_reduced(uint32_t vendor, const char *device, uint32_t width, uint32_t height)
{
    return width == 640 && height == 480 && vendor == 0x13b5 && strcmp(device, "Mali-G52") == 0;
}

/* Only skip the driver's ordinary host wait on the tested 480p path.
 * Drivers that already hand a fence to WSI need no exception. */
static inline bool hle_fg_async_capable(bool timeline, bool host_wait, uint32_t vendor,
                                        const char *device, uint32_t width, uint32_t height)
{
    return timeline && (!host_wait || hle_fg_start_reduced(vendor, device, width, height));
}

/* Restrict the lower-cost flow grid to the tested 480p display mode. Missing
 * timestamps or one compilation spike are not evidence of sustained overload. */
static inline bool hle_fg_reduce(const HleFgBudget *budget, uint32_t width, uint32_t height)
{
    return width == 640 && height == 480 && budget->slow_samples == HLE_FG_SLOW_SAMPLES;
}

/* A producer can queue multiple frames ahead of the emulated display.
 * Preserve the original timestamp for cadence and bound both the total age
 * and time since promotion. Re-presenting a slot must not refresh its age. */
static inline uint64_t hle_fg_budget_origin(uint64_t now, uint64_t source, uint64_t front,
                                            uint64_t slot, bool async_capable)
{
    if (async_capable && slot && source && source <= front && front <= now &&
        now - source <= 6 * slot && now - front <= slot)
        return front;
    return source;
}

/* A late producer interval still breaks the chain. For a fresh front
 * queued well ahead of display, reacquire after three normal intervals
 * only when a previous midpoint completed in half a slot. The next frame
 * still seeds the history, and budget/deadline checks remain mandatory. */
static inline bool hle_fg_queued_cadence(HleFgBudget *b, uint64_t interval, uint64_t now,
                                         uint64_t source, uint64_t origin)
{
    if (hle_fg_cadence(b, interval)) return true;
    if (b->stable != 3 || source >= origin || origin > now ||
        now - source <= 2 * b->slot_ns + 4000000ull ||
        !b->good_samples || !b->gpu_ns || b->gpu_ns > b->slot_ns / 2 ||
        now < b->cooldown_until_ns) return false;
    b->stable = HLE_FG_STABLE_INTERVALS;
    return true;
}

/* Three source intervals smooth alternating fast/slow frames. No title
 * identity or GPU vendor is used to classify cadence. The normal 30 Hz
 * detector takes precedence. Display or title changes clear both histories. */
typedef struct HleFgSlow {
    uint64_t older, newer;
    bool active, economy;
    unsigned rest;
} HleFgSlow;

/* Never switch a native 60 Hz producer to the midpoint presentation path. */
static inline bool hle_fg_async_original(bool capable, bool plain, bool enabled, bool locked)
{
    return capable && plain && enabled && locked;
}

/* Source timestamps can look steady even after a late display pickup.
 * Once the last original has spent 2.5 refreshes in the queue, do not
 * put the cost of flow, history or another present in front of this one. */
static inline bool hle_fg_late_original(bool slow, uint64_t slot, uint64_t now, uint64_t last)
{
    return slow && slot && last && last < now && now - last >= 2 * slot + slot / 2;
}

/* At roughly 20 Hz the history blit and copy compete with the same render
 * queue as the next game frame. After a costly midpoint, leave three
 * passes free and then reseed from the next eligible original. An
 * improved cadence cancels the rest immediately. */
static inline bool hle_fg_rest_history(const HleFgBudget *b, HleFgSlow *slow,
                                        bool previous_mid)
{
    if (!slow->active || slow->older + slow->newer < 90000000ull) {
        slow->rest = 0;
        return false;
    }
    if (previous_mid && b->slot_ns && b->gpu_ns > b->slot_ns * 2 / 5)
        slow->rest = 3;
    if (!slow->rest) return false;
    --slow->rest;
    return true;
}

static inline bool hle_fg_slow_cadence(HleFgSlow *slow, uint64_t interval, bool normal)
{
    if (interval < 26000000ull || interval > 59000000ull) {
        *slow = (HleFgSlow){0};
        return false;
    }
    const uint64_t span = slow->older + slow->newer + interval;
    const uint64_t minimum = slow->active ? 105000000ull : 108000000ull;
    /* 20 Hz plus timestamp jitter. Never extrapolate through a stall. */
    slow->active = !normal && slow->older && span >= minimum && span <= 151000000ull;
    /* Below ~24 Hz, leave every other interval to the source. A small
     * dead band avoids toggling at the boundary on a jittery 24 Hz feed. */
    slow->economy = slow->active && span > (slow->economy ? 123000000ull : 127000000ull);
    slow->older = slow->newer;
    slow->newer = interval;
    return slow->active;
}

/* Still update history on the skipped interval. An expensive midpoint
 * or a hard cut should not trigger another immediately. */
static inline bool hle_fg_allow_midpoint(const HleFgBudget *b, const HleFgSlow *slow,
                                         bool previous_mid, bool previous_cut)
{
    if (!previous_mid) return true;
    if (previous_cut || slow->economy) return false;
    return !slow->active || (b->gpu_ns && b->gpu_ns <= b->slot_ns / 3);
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
