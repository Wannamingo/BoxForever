/* Exercise the actual presentation policy on the host and on ARM64. */
#include <stdio.h>
#include "hw/xbox/hle/vk/framegen_policy.h"

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "line %d: %s\n", __LINE__, #x); return 1; } } while (0)

int main(void)
{
    CHECK(hle_fg_start_reduced(0x13b5, "Mali-G52", 640, 480));
    CHECK(!hle_fg_start_reduced(0x13b5, "Mali-G52", 720, 480));
    CHECK(!hle_fg_start_reduced(0x13b5, "Mali-G52", 640, 576));
    CHECK(!hle_fg_start_reduced(0x13b5, "Mali-G520", 640, 480));
    CHECK(!hle_fg_start_reduced(0x5143, "Mali-G52", 640, 480));
    CHECK(hle_fg_async_capable(true, true, 0x13b5, "Mali-G52", 640, 480));
    CHECK(!hle_fg_async_capable(false, false, 0x13b5, "Mali-G52", 640, 480));
    CHECK(!hle_fg_async_capable(true, true, 0x13b5, "Mali-G52", 720, 480));
    CHECK(!hle_fg_async_capable(true, true, 0x13b5, "Mali-G76", 640, 480));
    CHECK(!hle_fg_async_capable(true, true, 0x5143, "Adreno", 640, 480));
    CHECK(hle_fg_async_capable(true, false, 0x5143, "Adreno", 1280, 960));
    CHECK(hle_fg_async_capable(true, false, 0x13b5, "Mali-G76", 720, 576));
    HleFgBudget b = {0};
    const uint64_t slot = 16666666;
    const uint64_t limit = slot * 3 / 4;
    const uint64_t start = 1000000000;
    CHECK(!hle_fg_has_budget(&b, start, start, 0, false));
    b.slot_ns = slot;
    const uint64_t fresh = start - slot;
    const uint64_t queued = start - 4 * slot;
    CHECK(hle_fg_budget_origin(start, queued, fresh, slot, true) == fresh);
    CHECK(hle_fg_budget_origin(start, queued, fresh, slot, false) == queued);
    CHECK(hle_fg_budget_origin(start, queued, fresh - 1, slot, true) == queued);
    CHECK(hle_fg_budget_origin(start, queued, start + 1, slot, true) == queued);
    CHECK(hle_fg_budget_origin(start, queued, 0, slot, true) == queued);
    CHECK(hle_fg_budget_origin(start, queued, fresh, 0, true) == queued);
    CHECK(hle_fg_budget_origin(start, 0, fresh, slot, true) == 0);
    CHECK(hle_fg_budget_origin(start, fresh + 1, fresh, slot, true) == fresh + 1);
    CHECK(hle_fg_budget_origin(start, start - 6 * slot, fresh, slot, true) == fresh);
    CHECK(hle_fg_budget_origin(start, start - 6 * slot - 1, fresh, slot, true) == start - 6 * slot - 1);
    CHECK(!hle_fg_has_budget(&b, start, queued, 0, false));
    CHECK(hle_fg_has_budget(&b, start, fresh, 0, false));
    CHECK(!hle_fg_has_budget(&b, start, fresh, 0, true));
    CHECK(!hle_fg_has_budget(&b, start, fresh, start + limit, false));
    for (unsigned i = 0; i < 10; ++i) CHECK(!hle_fg_cadence(&b, slot));
    for (int i = 1; i < HLE_FG_STABLE_INTERVALS; ++i) CHECK(!hle_fg_cadence(&b, 2 * slot));
    CHECK(hle_fg_cadence(&b, 2 * slot));
    CHECK(hle_fg_cadence(&b, 38000000));
    CHECK(hle_fg_cadence(&b, 28500000));
    CHECK(hle_fg_cadence(&b, 38000000));
    CHECK(!hle_fg_cadence(&b, 38000000));
    for (int i = 0; i < HLE_FG_STABLE_INTERVALS; ++i) hle_fg_cadence(&b, 2 * slot);
    CHECK(!hle_fg_cadence(&b, slot)); /* switched to 60 Hz */
    CHECK(!hle_fg_cadence(&b, 36000001));
    CHECK(!hle_fg_cadence(&b, 28999999));
    CHECK(b.stable == 0);

    hle_fg_cost(&b, start, limit, false);
    CHECK(b.cooldown_until_ns == 0 && b.slow_samples == 0);
    hle_fg_cost(&b, start, limit + 1, false);
    CHECK(!hle_fg_reduce(&b, 640, 480));
    CHECK(b.cooldown_until_ns == start + 750000000);
    CHECK(!hle_fg_has_budget(&b, b.cooldown_until_ns - 1, b.cooldown_until_ns - 1, 0, false));
    CHECK(hle_fg_has_budget(&b, b.cooldown_until_ns, b.cooldown_until_ns, 0, false));
    hle_fg_cost(&b, b.cooldown_until_ns, 0, false);
    CHECK(!b.slow_samples && b.cooldown_until_ns == start + 1500000000);
    hle_fg_cost(&b, b.cooldown_until_ns, slot, false);
    hle_fg_cost(&b, b.cooldown_until_ns, slot, false);
    CHECK(!hle_fg_reduce(&b, 640, 480));
    hle_fg_cost(&b, b.cooldown_until_ns, limit - 1, false);
    CHECK(b.slow_samples == 0);
    for (unsigned i = 1; i <= 5; ++i) {
        hle_fg_cost(&b, b.cooldown_until_ns, slot, false);
        CHECK(hle_fg_reduce(&b, 640, 480) == (i >= 3));
        CHECK(!hle_fg_reduce(&b, 720, 480));
        CHECK(!hle_fg_reduce(&b, 640, 576));
    }
    const uint64_t now = b.cooldown_until_ns;
    CHECK(!hle_fg_has_budget(&b, now, now, 0, true));
    CHECK(!hle_fg_has_budget(&b, now, now + 1, 0, false));
    CHECK(!hle_fg_has_budget(&b, now, now - 50000000, 0, false));
    CHECK(!hle_fg_has_budget(&b, now, now, now + limit + 2000000, false));
    CHECK(hle_fg_has_budget(&b, now, now, now + slot, false));
    hle_fg_cost(&b, now, 6500000, false);
    CHECK(!hle_fg_reduce(&b, 640, 480));
    CHECK(hle_fg_has_budget(&b, now, now, now + 9000000, false));
    for (unsigned mode = 0; mode < 4; ++mode) {
        b = (HleFgBudget){0};
        b.slot_ns = slot;
        for (int i = 0; i < HLE_FG_GOOD_SAMPLES; ++i) hle_fg_cost(&b, start, 6000000, true);
        const uint64_t spike = mode == 2 ? slot : mode == 3 ? 0 : limit + 1;
        hle_fg_cost(&b, start, spike, mode != 1);
        CHECK(b.cooldown_until_ns == start + (mode == 0 ? 100000000 : 750000000));
        CHECK(!b.good_samples);
        hle_fg_cost(&b, start + 800000000, limit + 1, true);
        CHECK(b.cooldown_until_ns == start + 1550000000);
    }
    for (unsigned mode = 0; mode < 7; ++mode) {
        b = (HleFgBudget){0};
        b.slot_ns = slot;
        if (mode != 1) hle_fg_cost(&b, start, mode == 2 ? slot / 2 + 1 : slot / 2, true);
        if (mode == 3) b.cooldown_until_ns = start + 1;
        const uint64_t src = mode == 4 ? fresh : queued;
        const uint64_t origin = mode == 5 ? src : mode == 6 ? start + 1 : fresh;
        CHECK(!hle_fg_queued_cadence(&b, 0, start, src, origin));
        for (int i = 1; i <= 5; ++i) {
            CHECK(hle_fg_queued_cadence(&b, 2 * slot, start, src, origin) == (i >= (mode ? 5 : 3)));
        }
        CHECK(!hle_fg_queued_cadence(&b, slot, start, src, origin));
        for (unsigned i = 0; i < 10; ++i) {
            CHECK(!hle_fg_queued_cadence(&b, 41666667, start, src, origin));
        }
    }
    HleFgSlow slow = {0};
    for (unsigned fps = 20; fps <= 27; ++fps) {
        slow = (HleFgSlow){0};
        for (int i = 1; i <= 8; ++i)
            CHECK(hle_fg_slow_cadence(&slow, start / fps, false) == (i >= 3));
        CHECK(!hle_fg_slow_cadence(&slow, slot, false));
        CHECK(!slow.older && !slow.newer);
    }
    /* Exercise the combined detectors as the presenter does. Only original
     * source times count. Native 50/60 Hz and 19 Hz must never trigger. */
    for (unsigned fps = 15; fps <= 60; ++fps) {
        b = (HleFgBudget){ .slot_ns = slot };
        slow = (HleFgSlow){0};
        for (int i = 1; i <= 16; ++i) {
            const bool normal = hle_fg_cadence(&b, start / fps);
            const bool adaptive = hle_fg_slow_cadence(&slow, start / fps, normal);
            CHECK(!(normal && adaptive));
            if (fps < 20 || fps >= 35) CHECK(!normal && !adaptive);
            if (i >= 5 && fps >= 20 && fps <= 30) {
                CHECK(normal == (fps >= 28));
                CHECK(adaptive == (fps < 28));
                CHECK(slow.economy == (fps < 24));
            }
        }
    }
    for (int i = 0; i < 10; ++i)
        CHECK(!hle_fg_slow_cadence(&slow, 2 * slot, false));
    /* 35 ms may retain a lock, but cannot acquire one on its own. */
    for (int i = 0; i < 4; ++i)
        CHECK(!hle_fg_slow_cadence(&slow, 35000000, false));
    CHECK(hle_fg_slow_cadence(&slow, 39500000, false));
    for (int i = 0; i < 4; ++i)
        CHECK(hle_fg_slow_cadence(&slow, 35000000, false));
    CHECK(!hle_fg_slow_cadence(&slow, 34999999, false));
    slow = (HleFgSlow){0};
    CHECK(!hle_fg_slow_cadence(&slow, 50000000, false));
    CHECK(!hle_fg_slow_cadence(&slow, 32000000, false));
    CHECK(hle_fg_slow_cadence(&slow, 46000000, false));
    CHECK(!hle_fg_slow_cadence(&slow, 33000000, true));
    CHECK(!hle_fg_slow_cadence(&slow, 60000000, false));
    for (int i = 0; i < 8; ++i)
        CHECK(!hle_fg_slow_cadence(&slow, 55555555, false));
    b = (HleFgBudget){ .slot_ns = slot };
    slow = (HleFgSlow){ .active = true };
    CHECK(!hle_fg_allow_midpoint(&b, &slow, true, false));
    b.gpu_ns = slot / 3;
    CHECK(hle_fg_allow_midpoint(&b, &slow, true, false));
    ++b.gpu_ns;
    CHECK(!hle_fg_allow_midpoint(&b, &slow, true, false));
    CHECK(hle_fg_allow_midpoint(&b, &slow, false, false));
    b.gpu_ns = slot / 4;
    slow = (HleFgSlow){0};
    for (int i = 0; i < 3; ++i) hle_fg_slow_cadence(&slow, 43000000, false);
    CHECK(slow.economy && !hle_fg_allow_midpoint(&b, &slow, true, false));
    CHECK(hle_fg_allow_midpoint(&b, &slow, false, false));
    CHECK(hle_fg_slow_cadence(&slow, 39000000, false) && slow.economy);
    CHECK(hle_fg_slow_cadence(&slow, 39000000, false) && !slow.economy);
    CHECK(!hle_fg_slow_cadence(&slow, 80000000, false) && !slow.older && !slow.newer);
    CHECK(hle_fg_allow_midpoint(&b, &slow, true, false));
    CHECK(!hle_fg_allow_midpoint(&b, &slow, true, true));
    CHECK(hle_fg_allow_midpoint(&b, &slow, false, true));
    CHECK(hle_fg_async_original(true, true, true, true));
    CHECK(!hle_fg_async_original(false, true, true, true));
    CHECK(!hle_fg_async_original(true, false, true, true));
    CHECK(!hle_fg_async_original(true, true, false, true));
    CHECK(!hle_fg_async_original(true, true, true, false));
    const uint64_t late = start + 2 * slot + slot / 2;
    CHECK(hle_fg_late_original(true, slot, late, start));
    CHECK(!hle_fg_late_original(false, slot, late, start));
    CHECK(!hle_fg_late_original(true, slot, late - 1, start));
    CHECK(!hle_fg_late_original(true, 0, late, start));
    CHECK(!hle_fg_late_original(true, slot, late, 0));
    CHECK(!hle_fg_late_original(true, slot, start, late));
    slow = (HleFgSlow){ .active = true, .older = 45000000, .newer = 45000000 };
    b.gpu_ns = slot * 2 / 5;
    CHECK(!hle_fg_rest_history(&b, &slow, true));
    ++b.gpu_ns;
    CHECK(hle_fg_rest_history(&b, &slow, true));
    CHECK(hle_fg_rest_history(&b, &slow, false));
    CHECK(hle_fg_rest_history(&b, &slow, false));
    CHECK(!hle_fg_rest_history(&b, &slow, false));
    CHECK(hle_fg_rest_history(&b, &slow, true));
    --slow.newer;
    CHECK(!hle_fg_rest_history(&b, &slow, true));
    ++slow.newer;
    CHECK(!hle_fg_rest_history(&b, &slow, false));
    CHECK(hle_fg_rest_history(&b, &slow, true));
    slow.active = false;
    CHECK(!hle_fg_rest_history(&b, &slow, true));
    CHECK(!slow.rest);
    puts("PASS ZeroFG cadence, overload, cooldown, display mode and presentation deadlines");
    return 0;
}
