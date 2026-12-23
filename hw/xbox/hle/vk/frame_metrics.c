#include "hw/xbox/hle/vk/frame_metrics.h"

#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define HISTORY 1024
#define FRAME_SLOTS 2048
#define PRESENT_SLOTS 256
#define WINDOW_NS 8000000000ull
#define RATE_NS 1000000000ull

typedef struct Series {
    uint64_t time[HISTORY];
    unsigned next, count;
} Series;

typedef struct Frame {
    HleFrameId id;
    HleFrameSource source;
    int failure;
    bool front, planned, in_flight, accepted, displayed, retired;
} Frame;

typedef struct Presentation {
    HleFrameId id;
    uint32_t vk_epoch, present_id;
    bool first;
} Presentation;

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static struct {
    uint32_t epoch, vk_epoch;
    bool paused, surface;
    HleFrameId front;
    Frame frames[FRAME_SLOTS];
    Presentation presents[PRESENT_SLOTS];
    Series series[HLE_FRAMES_SERIES];
    HleFrameSnapshot totals;
    HleFrameSnapshot paused_totals;
    Series paused_series[HLE_FRAMES_SERIES];
} m = {.epoch = 1};

static bool same(HleFrameId a, HleFrameId b)
{
    return a.epoch == b.epoch && a.swap == b.swap;
}

static bool active(void)
{
    return m.surface && !m.paused;
}

static Frame *find(HleFrameId id)
{
    Frame *f = &m.frames[id.swap % FRAME_SLOTS];
    return id.epoch && id.epoch == m.epoch && same(f->id, id) ? f : NULL;
}

static void retire(Frame *f)
{
    if (!f || !f->front || f->retired || f->in_flight) return;
    if (f->source == HLE_FRAME_GUEST && !f->accepted) {
        if (f->failure >= 0) m.totals.failed_frames[f->failure]++;
        else if (f->planned) m.totals.planned++;
        else m.totals.coalesced++;
    }
    f->retired = true;
}

static Frame *create(HleFrameId id, HleFrameSource source)
{
    Frame *f = &m.frames[id.swap % FRAME_SLOTS];
    if (f->in_flight) {
        m.totals.overflow++;
        return NULL;
    }
    if (f->id.epoch && !f->retired) retire(f);
    *f = (Frame){.id = id, .source = source, .failure = -1};
    return f;
}

static void append(Series *s, uint64_t now)
{
    if (s->count && now <= s->time[(s->next + HISTORY - 1) % HISTORY]) return;
    s->time[s->next] = now;
    s->next = (s->next + 1) % HISTORY;
    if (s->count < HISTORY) s->count++;
}

static void clear_presents(void)
{
    for (unsigned i = 0; i < PRESENT_SLOTS; i++) {
        if (m.presents[i].first) m.totals.untimed++;
    }
    memset(m.presents, 0, sizeof(m.presents));
}

static void reset_intervals(void)
{
    clear_presents();
    memset(m.series, 0, sizeof(m.series));
    m.front = (HleFrameId){0};
    for (unsigned i = 0; i < FRAME_SLOTS; i++) {
        Frame *f = &m.frames[i];
        if (f->front) {
            f->retired = true;
            f->in_flight = false;
        }
    }
}

uint32_t hle_frames_epoch(void)
{
    return __atomic_load_n(&m.epoch, __ATOMIC_RELAXED);
}

void hle_frames_new_epoch(void)
{
    pthread_mutex_lock(&lock);
    uint32_t epoch = m.epoch + 1;
    __atomic_store_n(&m.epoch, epoch ? epoch : 1, __ATOMIC_RELAXED);
    reset_intervals();
    memset(m.frames, 0, sizeof(m.frames));
    memset(&m.totals, 0, sizeof(m.totals));
    m.paused_totals.sampled_ns = 0;
    pthread_mutex_unlock(&lock);
}

void hle_frames_pause(bool paused, uint64_t now)
{
    pthread_mutex_lock(&lock);
    if (m.paused != paused) {
        if (paused) memcpy(m.paused_series, m.series, sizeof(m.paused_series));
        m.paused = paused;
        reset_intervals();
        if (paused) m.paused_totals = m.totals;
        m.paused_totals.sampled_ns = paused ? now : 0;
    }
    pthread_mutex_unlock(&lock);
}

void hle_frames_surface(bool available)
{
    pthread_mutex_lock(&lock);
    if (m.surface != available) {
        m.surface = available;
        reset_intervals();
    }
    pthread_mutex_unlock(&lock);
}

void hle_frames_producer(uint32_t swap, HleFrameSource source)
{
    pthread_mutex_lock(&lock);
    const HleFrameId id = {m.epoch, swap};
    if (!find(id) && create(id, source) && active()) {
        if (source == HLE_FRAME_GUEST) m.totals.producer++;
    }
    pthread_mutex_unlock(&lock);
}

void hle_frames_front(HleFrameId id, uint64_t now)
{
    pthread_mutex_lock(&lock);
    if (active() && id.epoch == m.epoch) {
        Frame *f = find(id);
        if (!f) f = create(id, HLE_FRAME_FORCED);
        if (f && !f->front) {
            retire(find(m.front));
            m.front = id;
            f->front = true;
            if (f->source == HLE_FRAME_GUEST) {
                m.totals.guest++;
                append(&m.series[HLE_FRAMES_GUEST], now);
            } else {
                m.totals.fallback++;
            }
        }
    }
    pthread_mutex_unlock(&lock);
}

HleFrameId hle_frames_acquire_start(void)
{
    pthread_mutex_lock(&lock);
    const HleFrameId id = m.front;
    Frame *f = find(id);
    if (active() && f && !f->retired) f->in_flight = true;
    pthread_mutex_unlock(&lock);
    return id;
}

void hle_frames_acquire_end(HleFrameId id, bool success)
{
    if (!success) {
        hle_frames_failure(id, HLE_FRAME_ACQUIRE);
        return;
    }
    pthread_mutex_lock(&lock);
    Frame *f = find(id);
    if (f) {
        f->in_flight = false;
        if (!same(id, m.front)) retire(f);
    }
    pthread_mutex_unlock(&lock);
}

void hle_frames_limit(void)
{
    pthread_mutex_lock(&lock);
    Frame *f = find(m.front);
    if (active() && f && !f->accepted) f->planned = true;
    pthread_mutex_unlock(&lock);
}

void hle_frames_acquired(HleFrameId id)
{
    pthread_mutex_lock(&lock);
    Frame *f = find(id);
    if (active() && f && !f->retired) f->in_flight = true;
    pthread_mutex_unlock(&lock);
}

void hle_frames_failure(HleFrameId id, HleFrameFailure stage)
{
    pthread_mutex_lock(&lock);
    if (active()) {
        m.totals.failures[stage]++;
        Frame *f = find(id);
        if (f && !f->retired) {
            f->failure = (int)stage;
            f->in_flight = false;
            if (!same(id, m.front)) retire(f);
        }
    }
    pthread_mutex_unlock(&lock);
}

void hle_frames_swapchain(uint32_t epoch)
{
    pthread_mutex_lock(&lock);
    clear_presents();
    m.vk_epoch = epoch;
    memset(&m.series[HLE_FRAMES_DISPLAYED], 0, sizeof(Series));
    pthread_mutex_unlock(&lock);
}

void hle_frames_queued(HleFrameId id, bool shader, uint32_t vk_epoch, uint32_t present_id, uint64_t now)
{
    pthread_mutex_lock(&lock);
    if (active()) {
        m.totals.accepted++;
        Frame *f = find(id);
        bool first = false;
        if (!id.epoch) {
            m.totals.no_front++;
        } else if (f && f->front && !f->retired && !f->accepted) {
            f->accepted = true;
            first = f->source == HLE_FRAME_GUEST;
            if (first) {
                m.totals.queued++;
                append(&m.series[HLE_FRAMES_QUEUED], now);
            }
        } else if (shader) {
            m.totals.shader++;
        } else {
            m.totals.repeated++;
        }
        if (f) {
            f->in_flight = false;
            if (!same(id, m.front)) retire(f);
        }
        if (present_id && vk_epoch == m.vk_epoch && f && f->source == HLE_FRAME_GUEST && f->accepted) {
            Presentation *p = &m.presents[present_id % PRESENT_SLOTS];
            if (p->first) m.totals.untimed++;
            *p = (Presentation){id, vk_epoch, present_id, first};
        }
    }
    pthread_mutex_unlock(&lock);
}

static Presentation *presentation(uint32_t epoch, uint32_t id)
{
    Presentation *p = &m.presents[id % PRESENT_SLOTS];
    return id && p->vk_epoch == epoch && p->present_id == id ? p : NULL;
}

void hle_frames_displayed(uint32_t vk_epoch, uint32_t present_id, uint64_t actual_ns)
{
    pthread_mutex_lock(&lock);
    Presentation *p = presentation(vk_epoch, present_id);
    if (p && actual_ns && active()) {
        Frame *f = find(p->id);
        if (f && !f->displayed) {
            f->displayed = true;
            m.totals.displayed++;
            append(&m.series[HLE_FRAMES_DISPLAYED], actual_ns);
        }
        *p = (Presentation){0};
    }
    pthread_mutex_unlock(&lock);
}

void hle_frames_compositor_drop(uint32_t vk_epoch, uint32_t present_id)
{
    pthread_mutex_lock(&lock);
    Presentation *p = presentation(vk_epoch, present_id);
    if (p) {
        Frame *f = find(p->id);
        if (p->first && f && !f->displayed) m.totals.compositor_loss++;
        *p = (Presentation){0};
    }
    pthread_mutex_unlock(&lock);
}

static int order(const void *a, const void *b)
{
    const uint64_t x = *(const uint64_t *)a, y = *(const uint64_t *)b;
    return (x > y) - (x < y);
}

static HleFrameIntervals intervals(const Series *series, uint64_t now)
{
    HleFrameIntervals out = {0};
    uint64_t gaps[HISTORY];
    unsigned count = 0, rate_count = 0;
    uint64_t last = 0, rate_start = 0;
    const unsigned oldest = (series->next + HISTORY - series->count) % HISTORY;
    for (unsigned i = 0; i < series->count; i++) {
        const uint64_t t = series->time[(oldest + i) % HISTORY];
        if (t > now) break;
        if (last && now - t <= WINDOW_NS) gaps[count++] = t - last;
        if (now - t <= RATE_NS) {
            if (!rate_count++) rate_start = t;
        }
        last = t;
    }
    if (!last) return out;
    out.valid = true;
    out.age_us = (now - last) / 1000;
    if (rate_count > 1 && last > rate_start) out.fps_milli = (rate_count - 1) * 1000000000000ull / (last - rate_start);
    if (!count) return out;
    qsort(gaps, count, sizeof(uint64_t), order);
    out.count = count;
    out.p95_us = gaps[(count * 95 + 99) / 100 - 1] / 1000;
    out.p99_us = gaps[(count * 99 + 99) / 100 - 1] / 1000;
    out.max_us = gaps[count - 1] / 1000;
    const uint64_t median = gaps[(count - 1) / 2];
    for (unsigned i = count; i && gaps[i - 1] / 2 >= median; i--) out.long_gaps++;
    return out;
}

static HleFrameSnapshot snapshot(uint64_t now, bool for_report)
{
    Series copy[HLE_FRAMES_SERIES];
    pthread_mutex_lock(&lock);
    const bool use_paused = for_report && m.paused_totals.sampled_ns;
    HleFrameSnapshot result = use_paused ? m.paused_totals : m.totals;
    memcpy(copy, use_paused ? m.paused_series : m.series, sizeof(copy));
    pthread_mutex_unlock(&lock);

    if (use_paused) now = result.sampled_ns;
    result.sampled_ns = now;
    for (unsigned i = 0; i < HLE_FRAMES_SERIES; i++) result.series[i] = intervals(&copy[i], now);
    return result;
}

HleFrameSnapshot hle_frames_snapshot(uint64_t now)
{
    return snapshot(now, false);
}

HleFrameSnapshot hle_frames_report_snapshot(uint64_t now)
{
    return snapshot(now, true);
}

void hle_frames_graph(uint64_t now, HleFrameGraph *out)
{
    Series copy[HLE_FRAMES_SERIES];
    pthread_mutex_lock(&lock);
    const bool paused = m.paused && m.paused_totals.sampled_ns;
    memcpy(copy, paused ? m.paused_series : m.series, sizeof(copy));
    if (paused) now = m.paused_totals.sampled_ns;
    pthread_mutex_unlock(&lock);

    const uint64_t width_ns = HLE_FRAME_GRAPH_BUCKET_US * 1000ull;
    const uint64_t window_ns = HLE_FRAME_GRAPH_BUCKETS * width_ns;
    *out = (HleFrameGraph){.end_ns = now};
    for (unsigned j = 0; j < HLE_FRAMES_SERIES; j++) {
        const Series *s = &copy[j];
        const unsigned oldest = (s->next + HISTORY - s->count) % HISTORY;
        uint64_t last = 0;
        for (unsigned i = 0; i < s->count; i++) {
            const uint64_t t = s->time[(oldest + i) % HISTORY];
            if (t > now) break;
            const uint64_t age = now - t;
            if (age < window_ns) {
                if (!out->first_ns || t < out->first_ns) out->first_ns = t;
                if (last) {
                    const unsigned bucket = HLE_FRAME_GRAPH_BUCKETS - 1 - age / width_ns;
                    const uint64_t duration = (t - last + 999) / 1000;
                    const uint32_t us = duration > INT32_MAX ? INT32_MAX : (uint32_t)duration;
                    if (us > out->peak_us[j][bucket]) out->peak_us[j][bucket] = us;
                }
            }
            last = t;
        }
    }
}
