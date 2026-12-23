#include "hw/xbox/hle/vk/framegen_policy.h"
#include "hw/xbox/hle/vk/frame_metrics.h"

#include <stdio.h>
#include <stdlib.h>

#define MS 1000000ull
#define CHECK(condition) do { \
    if (!(condition)) { fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #condition); exit(1); } \
} while (0)

static uint32_t vk_epoch;

static void start(void)
{
    hle_frames_new_epoch();
    hle_frames_pause(false, 0);
    hle_frames_surface(true);
    hle_frames_swapchain(++vk_epoch);
}

static HleFrameId front(unsigned swap, HleFrameSource source, uint64_t now)
{
    hle_frames_producer(swap, source);
    HleFrameId id = {hle_frames_epoch(), swap};
    hle_frames_front(id, now);
    return id;
}

static void queue(HleFrameId id, unsigned present, uint64_t now)
{
    hle_frames_acquired(id);
    hle_frames_queued(id, false, vk_epoch, present, now);
}

static void sixty_to_fifty(void)
{
    start();
    for (unsigned i = 1; i <= 60; i++) {
        const uint64_t now = 100 * MS + i * 16666667ull;
        HleFrameId id = front(i, HLE_FRAME_GUEST, now);
        if (i % 6) queue(id, 0, now + 100);
    }
    HleFrameSnapshot s = hle_frames_snapshot(1200 * MS);
    CHECK(s.guest == 60 && s.queued == 50 && s.coalesced == 9);
    front(61, HLE_FRAME_SCANOUT, 1201 * MS);
    s = hle_frames_snapshot(1202 * MS);
    CHECK(s.coalesced == 10 && s.fallback == 1 && s.producer == 60);
    CHECK(!s.series[HLE_FRAMES_DISPLAYED].valid);
    puts("PASS 60 guest / 50 queued; unresolved front excluded until it retires");
}

static void panel(unsigned hz)
{
    start();
    unsigned submit = 0;
    for (unsigned i = 1; i <= 30; i++) {
        const uint64_t now = 100 * MS + i * 33333333ull;
        HleFrameId id = front(i, HLE_FRAME_GUEST, now);
        for (unsigned repeat = 0; repeat < hz / 30; repeat++) {
            const uint64_t at = now + repeat * (1000000000ull / hz) + 1;
            if (repeat) hle_frames_queued(id, true, vk_epoch, ++submit, at);
            else queue(id, ++submit, at);
            hle_frames_displayed(vk_epoch, submit, at + MS);
        }
    }
    const HleFrameSnapshot s = hle_frames_snapshot(1150 * MS);
    CHECK(s.guest == 30 && s.queued == 30 && s.displayed == 30);
    CHECK(s.accepted == hz && s.shader == hz - 30 && s.coalesced == 0);
    CHECK(s.series[HLE_FRAMES_GUEST].long_gaps == 0 && s.series[HLE_FRAMES_DISPLAYED].long_gaps == 0);
    CHECK(s.series[HLE_FRAMES_GUEST].fps_milli == 30000);
    printf("PASS 30 guest on %u Hz, shader redraws separate\n", hz);
}

static void limits_and_failures(void)
{
    start();
    for (unsigned i = 1; i <= 60; i++) {
        const uint64_t now = 100 * MS + i * 16666667ull;
        HleFrameId id = front(i, HLE_FRAME_GUEST, now);
        if (i % 2) queue(id, 0, now + 1);
        else hle_frames_limit();
    }
    front(61, HLE_FRAME_FORCED, 1200 * MS);
    HleFrameSnapshot s = hle_frames_snapshot(1201 * MS);
    CHECK(s.planned == 30 && s.coalesced == 0 && s.queued == 30);
    HleFrameId a = front(62, HLE_FRAME_GUEST, 1210 * MS);
    const HleFrameId attempting = hle_frames_acquire_start();
    CHECK(attempting.swap == a.swap);
    HleFrameId b = front(63, HLE_FRAME_GUEST, 1220 * MS);
    hle_frames_acquire_end(attempting, false);
    hle_frames_acquired(b);
    HleFrameId c = front(64, HLE_FRAME_GUEST, 1230 * MS);
    s = hle_frames_snapshot(1231 * MS);
    CHECK(s.failed_frames[HLE_FRAME_ACQUIRE] == 1 && s.coalesced == 0);
    hle_frames_failure(b, HLE_FRAME_SUBMIT);
    hle_frames_acquired(c);
    hle_frames_failure(c, HLE_FRAME_PRESENT);
    HleFrameId d = front(65, HLE_FRAME_GUEST, 1240 * MS);
    queue(d, 1, 1241 * MS);
    s = hle_frames_snapshot(1250 * MS);
    CHECK(s.failed_frames[HLE_FRAME_SUBMIT] == 1 && s.failed_frames[HLE_FRAME_PRESENT] == 1 && s.coalesced == 0);
    CHECK(s.queued == 31 && !s.series[HLE_FRAMES_DISPLAYED].valid);
    puts("PASS deliberate limit and acquire/submit/present failures have separate fates");
}

static void actual_display(void)
{
    start();
    for (unsigned i = 1; i <= 4; i++) {
        HleFrameId id = front(i, HLE_FRAME_GUEST, (100 + 16 * i) * MS);
        queue(id, i, (101 + 16 * i) * MS);
    }
    CHECK(hle_frames_snapshot(165 * MS).queued == 4);
    CHECK(!hle_frames_snapshot(165 * MS).series[HLE_FRAMES_DISPLAYED].valid);
    hle_frames_displayed(vk_epoch - 1, 1, 166 * MS);
    CHECK(hle_frames_snapshot(167 * MS).displayed == 0);
    hle_frames_displayed(vk_epoch, 1, 180 * MS);
    hle_frames_displayed(vk_epoch, 2, 196 * MS);
    hle_frames_compositor_drop(vk_epoch, 3);
    hle_frames_displayed(vk_epoch, 4, 228 * MS);
    HleFrameSnapshot s = hle_frames_snapshot(229 * MS);
    CHECK(s.queued == 4 && s.displayed == 3 && s.compositor_loss == 1);
    CHECK(s.series[HLE_FRAMES_DISPLAYED].valid && s.series[HLE_FRAMES_DISPLAYED].max_us == 32000);
    hle_frames_swapchain(++vk_epoch);
    CHECK(!hle_frames_snapshot(230 * MS).series[HLE_FRAMES_DISPLAYED].valid);
    puts("PASS delayed screen timing, explicit compositor loss, and swapchain epoch");
}

static void resets_and_age(void)
{
    start();
    HleFrameId first = front(7, HLE_FRAME_GUEST, 100 * MS);
    hle_frames_front(first, 102 * MS);
    queue(first, 1, 105 * MS);
    queue(first, 2, 110 * MS);
    HleFrameSnapshot s = hle_frames_snapshot(120 * MS);
    CHECK(s.guest == 1 && s.queued == 1 && s.repeated == 1);
    CHECK(s.series[HLE_FRAMES_GUEST].age_us == 20000);
    CHECK(hle_frames_snapshot(121 * MS).series[HLE_FRAMES_GUEST].age_us == 21000);
    hle_frames_pause(true, 122 * MS);
    CHECK(!hle_frames_snapshot(2000 * MS).series[HLE_FRAMES_GUEST].valid);
    hle_frames_pause(false, 2001 * MS);
    front(8, HLE_FRAME_GUEST, 2100 * MS);
    CHECK(hle_frames_snapshot(2090 * MS).series[HLE_FRAMES_GUEST].age_us == 0);
    CHECK(hle_frames_snapshot(2101 * MS).series[HLE_FRAMES_GUEST].count == 0);
    hle_frames_new_epoch();
    HleFrameId restored = front(7, HLE_FRAME_GUEST, 8000 * MS);
    CHECK(restored.epoch != first.epoch);
    hle_frames_front(first, 8001 * MS);
    s = hle_frames_snapshot(8002 * MS);
    CHECK(s.guest == 1 && s.series[HLE_FRAMES_GUEST].age_us == 2000 && s.series[HLE_FRAMES_GUEST].count == 0);
    hle_frames_surface(false);
    CHECK(!hle_frames_snapshot(8020 * MS).series[HLE_FRAMES_GUEST].valid);
    puts("PASS repeat, pause, restore, surface loss and advancing age without unsigned underflow");
}

static void sparse_hitch(void)
{
    start();
    uint64_t now = 100 * MS;
    for (unsigned i = 1; i <= 600; i++) {
        now += i == 590 ? 133600000ull : 33400000ull;
        HleFrameId id = front(i, HLE_FRAME_GUEST, now);
        queue(id, 0, now + 10);
    }
    HleFrameSnapshot s = hle_frames_snapshot(now + 600 * MS);
    CHECK(s.series[HLE_FRAMES_GUEST].p99_us == 33400 && s.series[HLE_FRAMES_GUEST].p95_us == 33400);
    CHECK(s.series[HLE_FRAMES_GUEST].max_us == 133600 && s.series[HLE_FRAMES_GUEST].long_gaps == 1);
    CHECK(hle_frames_snapshot(now + 601 * MS).series[HLE_FRAMES_GUEST].max_us == 133600);
    for (unsigned i = 601; i <= 1700; i++) {
        now += MS;
        front(i, HLE_FRAME_GUEST, now);
    }
    s = hle_frames_snapshot(now + MS);
    CHECK(s.series[HLE_FRAMES_GUEST].count == 1023 && s.series[HLE_FRAMES_GUEST].p99_us == 1000);
    puts("PASS sparse hitch survives the HUD poll, bounded burst wraps the ring");
}

static void report_preserves_intervals_at_pause(void)
{
    start();
    const unsigned at[] = {100, 133, 166, 299};
    for (unsigned i = 0; i < sizeof(at) / sizeof(*at); i++) {
        const uint64_t now = at[i] * MS;
        HleFrameId id = front(i + 1, HLE_FRAME_GUEST, now);
        queue(id, i + 1, now + MS);
        hle_frames_displayed(vk_epoch, i + 1, now + 2 * MS);
    }

    hle_frames_pause(true, 310 * MS);
    hle_frames_pause(true, 400 * MS);
    hle_frames_surface(false);
    hle_frames_surface(true);
    hle_frames_swapchain(++vk_epoch);
    const uint64_t resumed = 10000 * MS;
    const HleFrameSnapshot live = hle_frames_snapshot(resumed);
    const HleFrameSnapshot report = hle_frames_report_snapshot(resumed);
    CHECK(report.sampled_ns == 310 * MS && report.displayed == 4);
    for (unsigned i = 0; i < HLE_FRAMES_SERIES; i++) {
        CHECK(!live.series[i].valid);
        CHECK(report.series[i].count == 3 && report.series[i].max_us == 133000);
        CHECK(report.series[i].long_gaps == 1);
    }

    hle_frames_pause(false, resumed);
    front(5, HLE_FRAME_GUEST, resumed + MS);
    front(6, HLE_FRAME_GUEST, resumed + 34 * MS);
    HleFrameSnapshot next = hle_frames_report_snapshot(resumed + 35 * MS);
    CHECK(next.series[HLE_FRAMES_GUEST].count == 1 && next.series[HLE_FRAMES_GUEST].max_us == 33000);
    CHECK(!next.series[HLE_FRAMES_DISPLAYED].valid);

    hle_frames_pause(true, resumed + 36 * MS);
    hle_frames_new_epoch();
    next = hle_frames_report_snapshot(resumed + 37 * MS);
    CHECK(next.guest == 0 && !next.series[HLE_FRAMES_GUEST].valid);
    puts("PASS report preserves pre-pause intervals without adding pause time or crossing epochs");
}

static void graph_retains_a_spike_at_pause(void)
{
    start();
    const unsigned at[] = {100, 133, 166, 299, 332};
    for (unsigned i = 0; i < sizeof(at) / sizeof(*at); i++) {
        const uint64_t now = at[i] * MS;
        HleFrameId id = front(i + 1, HLE_FRAME_GUEST, now);
        queue(id, i + 1, now + MS);
    }
    HleFrameGraph graph;
    hle_frames_graph(350 * MS, &graph);
    CHECK(graph.first_ns == 100 * MS);
    const unsigned last = HLE_FRAME_GRAPH_BUCKETS - 1;
    CHECK(graph.peak_us[HLE_FRAMES_GUEST][last] == 133000);
    CHECK(graph.peak_us[HLE_FRAMES_QUEUED][last - 2] == 33000);
    CHECK(graph.peak_us[HLE_FRAMES_DISPLAYED][last] == 0);

    hle_frames_pause(true, 350 * MS);
    hle_frames_surface(false);
    hle_frames_graph(10000 * MS, &graph);
    CHECK(graph.end_ns == 350 * MS && graph.peak_us[HLE_FRAMES_GUEST][last] == 133000);
    hle_frames_pause(false, 10000 * MS);
    hle_frames_surface(true);
    front(6, HLE_FRAME_GUEST, 10010 * MS);
    hle_frames_graph(10020 * MS, &graph);
    CHECK(graph.peak_us[HLE_FRAMES_GUEST][last] == 0);
    puts("PASS graph keeps the worst interval in each bin, freezes at pause and excludes missing timings");
}

static void adaptive_frame_budget(void)
{
    HleFgBudget budget = {.slot_ns = 16666667};
    for (unsigned i = 1; i < HLE_FG_STABLE_INTERVALS; i++) {
        CHECK(!hle_fg_cadence(&budget, 33333333));
    }
    CHECK(hle_fg_cadence(&budget, 33333333));
    CHECK(!hle_fg_cadence(&budget, 40000000));
    CHECK(!hle_fg_cadence(&budget, 16666667));

    uint64_t now = 100 * MS;
    CHECK(hle_fg_has_budget(&budget, now, now - 19 * MS, now + 17 * MS, false));
    CHECK(!hle_fg_has_budget(&budget, now, now - 19 * MS, now + 10 * MS, false));
    CHECK(!hle_fg_has_budget(&budget, now, now - 19 * MS, now + 17 * MS, true));
    CHECK(!hle_fg_has_budget(&budget, now, now - 38 * MS, now + 17 * MS, false));
    hle_fg_cost(&budget, now, 15 * MS);
    CHECK(!hle_fg_has_budget(&budget, now + 500 * MS, now + 480 * MS, 0, false));
    now += HLE_FG_COOLDOWN_MS * MS;
    CHECK(hle_fg_has_budget(&budget, now, now - 19 * MS, 0, false));
    hle_fg_cost(&budget, now, 4 * MS);
    CHECK(hle_fg_has_budget(&budget, now, now - 19 * MS, now + 10 * MS, false));
    puts("PASS adaptive midpoint cadence, deadline, in-flight work and over-budget cooldown");
}

static void generated_frames_are_classified_after_gpu_completion(void)
{
    start();
    hle_frames_fg_state(HLE_FG_ACTIVE);
    hle_frames_fg_timing(true);
    HleFrameId original = front(1, HLE_FRAME_GUEST, 100 * MS);
    queue(original, 1, 101 * MS);
    hle_frames_displayed(vk_epoch, 1, 116 * MS);
    hle_frames_fg_queued(1, vk_epoch, 2, 117 * MS);
    hle_frames_fg_queued(2, vk_epoch, 3, 134 * MS);
    hle_frames_fg_queued(3, vk_epoch, 4, 150 * MS);
    hle_frames_displayed(vk_epoch, 2, 132 * MS);
    hle_frames_displayed(vk_epoch, 3, 149 * MS);
    HleFgWindow fg = hle_frames_fg_window(152 * MS);
    CHECK(fg.guest_queued == 1 && fg.guest_shown == 1);
    CHECK(fg.queued[HLE_FG_UNRESOLVED] == 3 && fg.shown[HLE_FG_UNRESOLVED] == 2);
    hle_frames_fg_result(1, false, 5 * MS);
    hle_frames_fg_result(2, true, 7 * MS);
    hle_frames_fg_result(3, false, 6 * MS);
    hle_frames_pause(true, 165 * MS);
    hle_frames_fg_state(HLE_FG_OFF);
    fg = hle_frames_fg_window(20000 * MS);
    CHECK(fg.state == HLE_FG_ACTIVE && fg.timing_supported);
    CHECK(fg.queued[HLE_FG_GENERATED] == 2 && fg.shown[HLE_FG_GENERATED] == 1);
    CHECK(fg.queued[HLE_FG_FALLBACK] == 1 && fg.shown[HLE_FG_FALLBACK] == 1);
    CHECK(fg.gpu_samples == 3 && fg.gpu_mean_us == 6000 && fg.gpu_max_us == 7000);
    hle_frames_pause(false, 20000 * MS);
    fg = hle_frames_fg_window(20001 * MS);
    CHECK(fg.queued[HLE_FG_GENERATED] == 0 && fg.gpu_samples == 0);
    puts("PASS presentation counts split original, generated, fallback and unresolved frames");
}

int main(void)
{
    sixty_to_fifty();
    panel(60);
    panel(120);
    limits_and_failures();
    actual_display();
    resets_and_age();
    sparse_hitch();
    report_preserves_intervals_at_pause();
    graph_retains_a_spike_at_pause();
    adaptive_frame_budget();
    generated_frames_are_classified_after_gpu_completion();
    return 0;
}
