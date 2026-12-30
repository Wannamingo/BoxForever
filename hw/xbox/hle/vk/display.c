/*
 * hakuX HLE GPU — the display images (display.h): device-local RGBA8 images
 * the render thread writes at its swaps (top row first) and the window's
 * presenter (vk/swapchain.c) samples.
 */
#include "hw/xbox/hle/base.h"
#include "hw/xbox/hle/hle.h"
#include "hw/xbox/hle/hitch.h"
#include "hw/xbox/hle/vk/display.h"
#include "hw/xbox/hle/vk/frame_metrics.h"
#include "hw/xbox/hle/vk/frame_trace.h"
#include "hw/xbox/hle/vk/back_int.h"

#define T (g_hvk.t)

enum { SLOT_FREE = 0, SLOT_PENDING, SLOT_READY, SLOT_FRONT };

typedef struct HleDispSlot {
    VkImage img;
    VkImageView view;
    VkDeviceMemory mem;
    int state;
    bool held, horplus;
    uint32_t swap_id, title_epoch;
    uint64_t value;
#ifdef HAKUX_FRAME_GENERATION_QA
    uint64_t source_ns, front_ns;
#endif
} HleDispSlot;

static struct {
    HleMutex lock;
    HleCond cond;
    HleCond front_changed;
    HleMutex use;               /* hle_disp_use_begin/end */
    bool inited;
    uint32_t w, h, gen, signal_w, signal_h;
    HleDispSlot s[HLE_DISP_SLOTS];
    HleDispStats st;
    bool present_late;          /* hle_disp_present_late */
    uint32_t want;              /* ... the latest swap presented before it was written */
} g_disp;

static void slot_free_vk(HleDispSlot *s)
{
    if (s->view) {
        T.vkDestroyImageView(g_hvk.dev, s->view, NULL);
    }
    if (s->img) {
        T.vkDestroyImage(g_hvk.dev, s->img, NULL);
    }
    if (s->mem) {
        T.vkFreeMemory(g_hvk.dev, s->mem, NULL);
    }
    memset(s, 0, sizeof(*s));
}

static bool slot_create(HleDispSlot *s, uint32_t w, uint32_t h)
{
    VkImageCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .imageType = VK_IMAGE_TYPE_2D, .format = VK_FORMAT_R8G8B8A8_UNORM,
        .extent = { w, h, 1 }, .mipLevels = 1, .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT, .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT |
                 VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED };
    if (T.vkCreateImage(g_hvk.dev, &ici, NULL, &s->img) != VK_SUCCESS) {
        return false;
    }
    VkMemoryRequirements mr;
    T.vkGetImageMemoryRequirements(g_hvk.dev, s->img, &mr);
    int mt = hle_vk_memtype(mr.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, 0);
    if (mt < 0) {
        mt = hle_vk_memtype(mr.memoryTypeBits, 0, 0);
    }
    VkMemoryAllocateInfo mai = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .allocationSize = mr.size, .memoryTypeIndex = (uint32_t)mt };
    if (mt < 0 || T.vkAllocateMemory(g_hvk.dev, &mai, NULL, &s->mem) != VK_SUCCESS ||
        T.vkBindImageMemory(g_hvk.dev, s->img, s->mem, 0) != VK_SUCCESS) {
        return false;
    }
    VkImageViewCreateInfo vci = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = s->img,
        .viewType = VK_IMAGE_VIEW_TYPE_2D, .format = VK_FORMAT_R8G8B8A8_UNORM,
        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
    return T.vkCreateImageView(g_hvk.dev, &vci, NULL, &s->view) == VK_SUCCESS;
}

void hle_disp_setup(void)
{
    if (!g_disp.inited) {
        hle_mutex_init(&g_disp.lock);
        hle_cond_init(&g_disp.cond);
        hle_cond_init(&g_disp.front_changed);
        hle_mutex_init(&g_disp.use);
        hle_smp_wmb();
        hle_atomic_set(&g_disp.inited, true);
    }
}

int hle_disp_init(uint32_t w, uint32_t h, uint32_t signal_w, uint32_t signal_h)
{
    hle_disp_setup();
    if (g_disp.w == w && g_disp.h == h && g_disp.signal_w == signal_w && g_disp.signal_h == signal_h && g_disp.s[0].img) {
        return 0;
    }
    /* Allocate first: a failed live resize must leave the previous front
     * and all its slots usable. No other thread sees these candidates. */
    HleDispSlot next[HLE_DISP_SLOTS] = {0};
    for (int i = 0; i < HLE_DISP_SLOTS; i++) {
        if (!slot_create(&next[i], w, h)) {
            for (int j = 0; j < HLE_DISP_SLOTS; j++) slot_free_vk(&next[j]);
            hle_log("hakuX-hle-back", "display resize %ux%u failed; previous display retained", w, h);
            return -1;
        }
    }
    /* the presenter's reads of the old images submitted (use), then done */
    hle_mutex_lock(&g_disp.use);
    hle_vk_queue_lock();
    const VkResult r = T.vkDeviceWaitIdle(g_hvk.dev);
    hle_vk_queue_unlock();
    if (!hle_vk_check(r, "vkDeviceWaitIdle (display)")) {
        for (int i = 0; i < HLE_DISP_SLOTS; i++) slot_free_vk(&next[i]);
        hle_mutex_unlock(&g_disp.use);
        return -1;
    }
    hle_mutex_lock(&g_disp.lock);
    for (int i = 0; i < HLE_DISP_SLOTS; i++) {
        slot_free_vk(&g_disp.s[i]);
        g_disp.s[i] = next[i];
    }
    g_disp.w = w;
    g_disp.h = h;
    g_disp.signal_w = signal_w;
    g_disp.signal_h = signal_h;
    g_disp.gen++;
    hle_cond_signal(&g_disp.front_changed);
    hle_mutex_unlock(&g_disp.lock);
    hle_mutex_unlock(&g_disp.use);
    hle_log("hakuX-hle-back", "display %ux%u gen %u (%d slots)", w, h, g_disp.gen, HLE_DISP_SLOTS);
    return 0;
}

void hle_disp_use_begin(void)
{
    hle_mutex_lock(&g_disp.use);
}

uint32_t hle_disp_gen(void)
{
    return g_disp.gen;
}

void hle_disp_use_end(void)
{
    hle_mutex_unlock(&g_disp.use);
}

void hle_disp_size(uint32_t *w, uint32_t *h)
{
    *w = g_disp.w;
    *h = g_disp.h;
}

VkImage hle_disp_image(int slot)
{
    return g_disp.s[slot].img;
}

/* Slot i (holding swap_id) becomes the front image; the front one before
 * and older frames not shown are let go. Under the lock. */
#define MEASURE_SAMPLES 8192
static struct {
    bool active;
    int64_t start, last;
    uint64_t frames;
    unsigned samples;
    double ms[MEASURE_SAMPLES];
} g_measure;

void hle_disp_measure_start(void)
{
    hle_mutex_lock(&g_disp.lock);
    memset(&g_measure, 0, sizeof(g_measure));
    g_measure.active = true;
    g_measure.start = hle_now_ns();
    hle_mutex_unlock(&g_disp.lock);
}

static int compare_double(const void *a, const void *b)
{
    const double x = *(const double *)a, y = *(const double *)b;
    return (x > y) - (x < y);
}

#define REPORT_INTERVALS 600
static struct {
    bool paused;
    int64_t last;
    int64_t fps_start;
    unsigned fps_frames;
    unsigned count, next;
    double ms[REPORT_INTERVALS];
} g_report;

void hle_disp_report_pause(bool paused)
{
    if (!g_disp.inited) return;
    hle_mutex_lock(&g_disp.lock);
    if (g_report.paused != paused) {
        g_report.paused = paused;
        g_report.last = 0;
        g_report.fps_start = 0;
        g_report.fps_frames = 0;
    }
    hle_mutex_unlock(&g_disp.lock);
}

unsigned hle_disp_report_intervals(double *p95, double *p99)
{
    *p95 = *p99 = 0;
    if (!g_disp.inited) return 0;
    double samples[REPORT_INTERVALS];
    hle_mutex_lock(&g_disp.lock);
    const unsigned n = g_report.count;
    memcpy(samples, g_report.ms, n * sizeof(double));
    hle_mutex_unlock(&g_disp.lock);
    if (n) {
        qsort(samples, n, sizeof(double), compare_double);
        *p95 = samples[(n * 95 + 99) / 100 - 1];
        *p99 = samples[(n * 99 + 99) / 100 - 1];
    }
    return n;
}

void hle_disp_measure_end(double out[6])
{
    double *samples = g_new(double, MEASURE_SAMPLES);
    hle_mutex_lock(&g_disp.lock);
    g_measure.active = false;
    const unsigned n = MIN(g_measure.samples, MEASURE_SAMPLES);
    memcpy(samples, g_measure.ms, n * sizeof(double));
    out[0] = g_measure.start ? (hle_now_ns() - g_measure.start) / 1e9 : 0;
    out[1] = (double)g_measure.frames;
    out[2] = n;
    hle_mutex_unlock(&g_disp.lock);
    qsort(samples, n, sizeof(double), compare_double);
    out[3] = n ? samples[(n - 1) / 2] : 0;
    out[4] = n ? samples[(n - 1) * 95 / 100] : 0;
    out[5] = n ? samples[n - 1] : 0;
    g_free(samples);
}

static void to_front(int i, uint32_t swap_id)
{
    const bool new_front = g_disp.s[i].state != SLOT_FRONT;
    for (int j = 0; j < HLE_DISP_SLOTS; j++) {
        HleDispSlot *o = &g_disp.s[j];
        if (j != i && (o->state == SLOT_FRONT ||
                       (o->state != SLOT_FREE && o->swap_id < swap_id))) {
            if (o->state != SLOT_FRONT) {
                g_disp.st.dropped++;
            }
            o->state = SLOT_FREE;
        }
    }
    g_disp.s[i].state = SLOT_FRONT;
    g_disp.st.presented++;
    const int64_t now = hle_now_ns();
#ifdef HAKUX_FRAME_GENERATION_QA
    if (new_front) g_disp.s[i].front_ns = now;
#endif
    hle_frames_front((HleFrameId){g_disp.s[i].title_epoch, swap_id}, now);
    if (new_front) hle_frame_trace("front_ready", "%u %u %u", g_disp.s[i].title_epoch, swap_id, g_disp.gen);
    if (!g_report.paused && new_front) {
        if (g_report.last) {
            g_report.ms[g_report.next] = (now - g_report.last) / 1e6;
            g_report.next = (g_report.next + 1) % REPORT_INTERVALS;
            if (g_report.count < REPORT_INTERVALS) g_report.count++;
        }
        g_report.last = now;
    }
    if (g_measure.active) {
        if (g_measure.last && g_measure.samples < MEASURE_SAMPLES)
            g_measure.ms[g_measure.samples++] = (now - g_measure.last) / 1e6;
        g_measure.last = now;
        g_measure.frames++;
    }
    hle_hitch_frame(swap_id, HLE_FR_FRONT);
    if (new_front) {
        hle_cond_signal(&g_disp.front_changed);
    }
}

int hle_disp_begin_write(uint32_t swap_id, uint64_t value, bool horplus)
{
    static unsigned s_none;
    hle_mutex_lock(&g_disp.lock);
    int pick = -1;
    bool any = false;
    for (int i = 0; i < HLE_DISP_SLOTS; i++) {
        any |= g_disp.s[i].img != VK_NULL_HANDLE;
    }
    if (!any) {                       /* display disabled (init failed) */
        hle_mutex_unlock(&g_disp.lock);
        return -1;
    }
    /* bounded: ~300 ms, then give up on this frame rather than hang the
     * render thread (all slots held or in flight). The bounds are time: the
     * condition is signalled at every UI release (60 Hz) and present, and
     * counting wakeups dropped the next frame due on screen after two UI
     * frames, which the vblank then could not present (frames skipped,
     * runs of them under load). */
    int64_t t0 = g_get_monotonic_time();
    for (;;) {
        /* a free slot: one the presenter let go of is written after its
         * reads (the one queue orders them: the blit's barrier) */
        for (int i = 0; i < HLE_DISP_SLOTS && pick < 0; i++) {
            const HleDispSlot *s = &g_disp.s[i];
            if (s->img && s->state == SLOT_FREE && !s->held) {
                pick = i;
            }
        }
        int64_t waited = g_get_monotonic_time() - t0;
        if (pick >= 0 || waited >= 300000) {
            break;
        }
        if (waited >= 100000) {
            /* nothing presented for 100 ms (guest paused?): drop the oldest
             * unpresented frame instead of stalling the render thread */
            uint32_t oldest = UINT32_MAX;
            for (int i = 0; i < HLE_DISP_SLOTS; i++) {
                HleDispSlot *s = &g_disp.s[i];
                if ((s->state == SLOT_PENDING || s->state == SLOT_READY) && !s->held &&
                    s->swap_id < oldest) {
                    oldest = s->swap_id;
                    pick = i;
                }
            }
            if (pick >= 0) {
                g_disp.st.dropped++;
                break;
            }
        }
        g_disp.st.write_waits++;
        uint32_t pa = hle_hitch_enter(HLE_ACT_DISPLAY);
        hle_cond_timedwait(&g_disp.cond, &g_disp.lock, 50);
        hle_hitch_leave(pa);
    }
    if (pick >= 0) {
        HleDispSlot *s = &g_disp.s[pick];
        s->state = SLOT_PENDING;          /* reserved: nobody else picks it */
        s->swap_id = swap_id;
#ifdef HAKUX_FRAME_GENERATION_QA
        s->source_ns = hle_now_ns();
#endif
        s->title_epoch = hle_frames_epoch();
        s->horplus = horplus;
        hle_hitch_frame(swap_id, HLE_FR_WRITE);
        s->value = value;
        g_disp.st.written++;
        if (g_disp.present_late && swap_id <= g_disp.want) {
            to_front(pick, swap_id);      /* presented already */
        }
    } else if (s_none++ < 8) {
        hle_log("hakuX-hle-back", "display: no free slot for swap %u (frame skipped)",
                swap_id);
    }
    hle_mutex_unlock(&g_disp.lock);
    return pick;
}

void hle_disp_on_complete(uint64_t completed)
{
    if (!g_disp.inited) {
        return;
    }
    hle_mutex_lock(&g_disp.lock);
    for (int i = 0; i < HLE_DISP_SLOTS; i++) {
        if (g_disp.s[i].state == SLOT_PENDING && g_disp.s[i].value <= completed) {
            g_disp.s[i].state = SLOT_READY;
            hle_hitch_frame(g_disp.s[i].swap_id, HLE_FR_READY);
        }
    }
    hle_mutex_unlock(&g_disp.lock);
}

void hle_disp_present_late(bool on)
{
    hle_mutex_lock(&g_disp.lock);
    g_disp.present_late = on;
    g_disp.want = 0;
    hle_mutex_unlock(&g_disp.lock);
}

bool hle_disp_present(uint32_t swap_id)
{
    bool found = false;
    unsigned frames = 0;
    int64_t elapsed = 0;
    if (!g_disp.inited) {
        return false;
    }
    hle_mutex_lock(&g_disp.lock);
    if (!g_report.paused) {
        const int64_t now = g_get_monotonic_time();
        if (!g_report.fps_start) {
            g_report.fps_start = now;
        } else {
            g_report.fps_frames++;
            if (now - g_report.fps_start >= 5000000) {
                elapsed = now - g_report.fps_start;
                frames = g_report.fps_frames;
                g_report.fps_start = now;
                g_report.fps_frames = 0;
            }
        }
    }
    for (int i = 0; i < HLE_DISP_SLOTS; i++) {
        HleDispSlot *s = &g_disp.s[i];
        if (s->state != SLOT_FREE && s->swap_id == swap_id) {
            to_front(i, swap_id);
            found = true;
            break;
        }
    }
    if (!found && g_disp.present_late && swap_id > g_disp.want) {
        g_disp.want = swap_id;            /* applies when the frame is written */
    }
    hle_cond_broadcast(&g_disp.cond);
    hle_mutex_unlock(&g_disp.lock);
    if (frames) {
        hle_log("hakuX-hle-fps", "%.1f fps (%u frames in %.2f s)",
                frames * 1e6 / (double)elapsed, frames, elapsed / 1e6);
    }
    return found;
}

bool hle_disp_acquire(HleDispFrame *f, bool for_present)
{
    bool found = false;
    uint32_t shown = 0;
    if (!hle_atomic_load_acquire(&g_disp.inited)) {
        return false;
    }
    hle_mutex_lock(&g_disp.lock);
    for (int i = 0; i < HLE_DISP_SLOTS; i++) {
        HleDispSlot *s = &g_disp.s[i];
        if (s->state == SLOT_FRONT && s->img) {
            static uint32_t s_last_shown;
            if (s->swap_id != s_last_shown) {
                s_last_shown = s->swap_id;
                shown = s_last_shown;
            }
            s->held = true;
            *f = (HleDispFrame){ i, g_disp.gen, s->swap_id, g_disp.w, g_disp.h, s->value,
                                 s->img, s->view, g_disp.signal_w, g_disp.signal_h, s->horplus, s->title_epoch };
#ifdef HAKUX_FRAME_GENERATION_QA
            f->source_ns = s->source_ns;
            f->front_ns = s->front_ns;
#endif
            if (for_present) hle_frames_acquired((HleFrameId){s->title_epoch, s->swap_id});
            found = true;
            break;
        }
    }
    hle_mutex_unlock(&g_disp.lock);
    if (shown) {
        hle_hitch_frame(shown, HLE_FR_SHOWN);   /* the presenter picked up a new front */
    }
    return found;
}

uint8_t *hle_disp_read_front(uint32_t *w, uint32_t *h)
{
    HleDispFrame f;
    if (!hle_vk_ready() || !hle_disp_acquire(&f, false)) {
        return NULL;
    }
    const VkDeviceSize size = (VkDeviceSize)f.w * f.h * 4;
    uint8_t *out = NULL;
    VkBuffer buf = VK_NULL_HANDLE;
    VkDeviceMemory mem = VK_NULL_HANDLE;
    VkCommandPool pool = VK_NULL_HANDLE;
    VkFence fence = VK_NULL_HANDLE;
    hle_disp_use_begin();
    VkBufferCreateInfo bci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = size,
                               .usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT };
    VkMemoryRequirements mr = { 0 };
    int mt = -1;
    if (T.vkCreateBuffer(g_hvk.dev, &bci, NULL, &buf) == VK_SUCCESS) {
        T.vkGetBufferMemoryRequirements(g_hvk.dev, buf, &mr);
        mt = hle_vk_memtype(mr.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                            VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, 0);
    }
    VkMemoryAllocateInfo mai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
                                 .allocationSize = mr.size, .memoryTypeIndex = (uint32_t)mt };
    VkCommandPoolCreateInfo pci = { .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
                                    .flags = VK_COMMAND_POOL_CREATE_TRANSIENT_BIT,
                                    .queueFamilyIndex = g_hvk.qfam };
    VkFenceCreateInfo fci = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
    VkCommandBuffer cb = VK_NULL_HANDLE;
    if (mt >= 0 && T.vkAllocateMemory(g_hvk.dev, &mai, NULL, &mem) == VK_SUCCESS &&
        T.vkBindBufferMemory(g_hvk.dev, buf, mem, 0) == VK_SUCCESS &&
        T.vkCreateCommandPool(g_hvk.dev, &pci, NULL, &pool) == VK_SUCCESS &&
        T.vkCreateFence(g_hvk.dev, &fci, NULL, &fence) == VK_SUCCESS) {
        VkCommandBufferAllocateInfo ai = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
                                           .commandPool = pool,
                                           .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
                                           .commandBufferCount = 1 };
        T.vkAllocateCommandBuffers(g_hvk.dev, &ai, &cb);
    }
    if (cb) {
        VkCommandBufferBeginInfo bi = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
                                        .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT };
        T.vkBeginCommandBuffer(cb, &bi);
        hle_img_barrier(cb, f.img, VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        VkBufferImageCopy r = { .imageSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 },
                                .imageExtent = { f.w, f.h, 1 } };
        T.vkCmdCopyImageToBuffer(cb, f.img, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buf, 1, &r);
        hle_img_barrier(cb, f.img, VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        T.vkEndCommandBuffer(cb);
        VkSubmitInfo si = { .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1,
                            .pCommandBuffers = &cb };
        hle_vk_queue_lock();
        VkResult r2 = T.vkQueueSubmit(g_hvk.queue, 1, &si, fence);
        hle_vk_queue_unlock();
        void *p = NULL;
        if (hle_vk_check(r2, "vkQueueSubmit (capture)") && T.vkWaitForFences(g_hvk.dev, 1, &fence, VK_TRUE, 2000000000ull) == VK_SUCCESS &&
            T.vkMapMemory(g_hvk.dev, mem, 0, size, 0, &p) == VK_SUCCESS) {
            out = g_malloc(size);
            memcpy(out, p, size);
            T.vkUnmapMemory(g_hvk.dev, mem);
            *w = f.w;
            *h = f.h;
        }
    }
    hle_disp_use_end();
    if (fence) {
        T.vkDestroyFence(g_hvk.dev, fence, NULL);
    }
    if (pool) {
        T.vkDestroyCommandPool(g_hvk.dev, pool, NULL);
    }
    if (buf) {
        T.vkDestroyBuffer(g_hvk.dev, buf, NULL);
    }
    if (mem) {
        T.vkFreeMemory(g_hvk.dev, mem, NULL);
    }
    hle_disp_release(f.slot);
    return out;
}

void hle_disp_release(int slot)
{
    hle_mutex_lock(&g_disp.lock);
    g_disp.s[slot].held = false;
    hle_cond_broadcast(&g_disp.cond);
    hle_mutex_unlock(&g_disp.lock);
}

HleDispStats hle_disp_stats(void)
{
    return g_disp.st;
}

/* The ramp, written by the render thread alone and read by the consumer: a
 * sequence count, odd while a ramp is being written. */
static struct {
    uint8_t rgb[3][256];
    bool identity;
    uint32_t seq;
    bool by_consumer;
} g_gamma = { .identity = true };

void hle_disp_gamma_by_consumer(bool on)
{
    hle_atomic_set(&g_gamma.by_consumer, on);
}

bool hle_disp_gamma_consumer(void)
{
    return hle_atomic_read(&g_gamma.by_consumer);
}

void hle_disp_set_gamma(const uint8_t rgb[3][256], bool identity)
{
    if (identity && g_gamma.identity) {
        return;
    }
    hle_atomic_set(&g_gamma.seq, g_gamma.seq + 1);
    hle_smp_wmb();
    memcpy(g_gamma.rgb, rgb, sizeof(g_gamma.rgb));
    g_gamma.identity = identity;
    hle_smp_wmb();
    hle_atomic_set(&g_gamma.seq, g_gamma.seq + 1);
}

uint32_t hle_disp_gamma_seq(void)
{
    return hle_atomic_load_acquire(&g_gamma.seq);
}

static bool front_locked(uint32_t *gen, uint32_t *swap_id)
{
    *gen = g_disp.gen;
    *swap_id = 0;
    for (int i = 0; i < HLE_DISP_SLOTS; i++) {
        const HleDispSlot *s = &g_disp.s[i];
        if (s->state == SLOT_FRONT && s->img) {
            *swap_id = s->swap_id;
            return true;
        }
    }
    return false;
}

bool hle_disp_front(uint32_t *gen, uint32_t *swap_id)
{
    *gen = *swap_id = 0;
    if (!hle_atomic_load_acquire(&g_disp.inited)) {
        return false;
    }
    hle_mutex_lock(&g_disp.lock);
    const bool found = front_locked(gen, swap_id);
    hle_mutex_unlock(&g_disp.lock);
    return found;
}

bool hle_disp_wait_for_front(bool have, uint32_t gen, uint32_t swap_id, uint64_t deadline_ns)
{
    if (!hle_atomic_load_acquire(&g_disp.inited)) {
        return false;
    }
    const struct timespec deadline = {(time_t)(deadline_ns / 1000000000ull),
                                      (long)(deadline_ns % 1000000000ull)};
    hle_mutex_lock(&g_disp.lock);
    bool changed;
    do {
        uint32_t current_gen, current_swap;
        const bool front = front_locked(&current_gen, &current_swap);
        changed = current_gen != gen || front != have || (front && current_swap != swap_id);
    } while (!changed && hle_cond_wait_until(&g_disp.front_changed, &g_disp.lock, &deadline));
    hle_mutex_unlock(&g_disp.lock);
    return changed;
}

bool hle_disp_gamma(uint8_t rgb[3][256], bool *identity, uint32_t *gen)
{
    const uint32_t s0 = hle_atomic_load_acquire(&g_gamma.seq);
    if ((s0 & 1) || s0 == *gen) {
        return false;                   /* being written, or unchanged */
    }
    memcpy(rgb, g_gamma.rgb, sizeof(g_gamma.rgb));
    *identity = g_gamma.identity;
    hle_smp_rmb();
    if (hle_atomic_read(&g_gamma.seq) != s0) {
        return false;                   /* rewritten meanwhile: next time */
    }
    *gen = s0;
    return true;
}
