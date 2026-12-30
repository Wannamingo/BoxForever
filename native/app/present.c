/*
 * hakuX native core, app front end — presenting the HLE GPU's front image.
 *
 * Once per display refresh the window's thread hands its Android window to
 * the HLE GPU's presenter (hw/xbox/hle/vk/swapchain.h), which draws the
 * front frame into it through a Vulkan swapchain: here, the frame's place in
 * the window (letterboxed to the chosen shape) and the anti-aliasing chosen
 * (nc_present_set_fxaa, nc_present_set_upscale).
 */
#include "native/app/window_retry.h"
#include "native/app/app.h"
#include "native/app/present_layout.h"
#include "native/app/present_pace.h"
#include "native/dev/dev.h"
#include "hw/xbox/hle/vk/display.h"
#include "hw/xbox/hle/vk/frame_metrics.h"
#include "hw/xbox/hle/vk/frame_trace.h"
#include "hw/xbox/hle/vk/slang.h"
#include "hw/xbox/hle/vk/swapchain.h"
#include "hw/xbox/hle/vk/back.h"
#include "native/core/movie.h"
#include "native/app/movie_pace.h"
#include "native/core/irq.h"
#include "native/kernel/kernel.h"
#ifdef HAKUX_FRAME_GENERATION_QA
#include "native/core/xdvdfs.h"
#include "native/dev/usb.h"
#endif

#include <string.h>
#include <errno.h>
#include <stdlib.h>
#include <sys/system_properties.h>
#include "hw/xbox/hle/prop.h"
#include <time.h>
#include <pthread.h>

static const struct {
    const char *name;
    float ratio;
} aspect_modes[] = {
    [NC_ASPECT_AUTO] = { "auto", 0 },
    [NC_ASPECT_4_3] = { "4:3", 4.0f / 3.0f },
    [NC_ASPECT_3_2] = { "3:2", 3.0f / 2.0f },
    [NC_ASPECT_16_10] = { "16:10", 16.0f / 10.0f },
    [NC_ASPECT_16_9] = { "16:9", 16.0f / 9.0f },
    [NC_ASPECT_20_9] = { "20:9", 20.0f / 9.0f },
    [NC_ASPECT_21_9] = { "21:9", 21.0f / 9.0f },
    [NC_ASPECT_STRETCH] = { "stretch", 0 },
    [NC_ASPECT_FILL] = { "fill", 0 },
};

NcAspect nc_aspect_parse(const char *name)
{
    for (unsigned i = 0; i < sizeof(aspect_modes) / sizeof(aspect_modes[0]); i++) {
        if (!strcmp(name, aspect_modes[i].name)) {
            return (NcAspect)i;
        }
    }
    return NC_ASPECT_AUTO;
}

float nc_aspect_ratio(NcAspect mode)
{
    return aspect_modes[mode].ratio;
}

static NcAspect g_aspect = NC_ASPECT_AUTO;
static bool g_widescreen, g_horplus;
static bool g_fxaa;
static int g_upscale = NC_UPSCALE_BILINEAR;
static bool g_shown;
static uint64_t g_present_interval, g_next_present, g_panel_slot, g_panel_period;
#ifdef HAKUX_FRAME_GENERATION_QA
static bool g_framegen_requested;

static bool framegen_turning(bool enabled, uint64_t now)
{
    static uint64_t hold_until;
    static bool was_turning;
    if (!enabled) hold_until = 0;
    else if (nc_pad_large_right_stick()) hold_until = now + 80000000ull;
    const bool turning = now < hold_until;
    if (turning != was_turning) {
        nc_log("BoxForever-ZeroFG", "Turn guard: %s", turning ? "guest frames" : "released");
        was_turning = turning;
    }
    return turning;
}

void nc_present_request_framegen(bool enabled)
{
    __atomic_store_n(&g_framegen_requested, enabled, __ATOMIC_RELAXED);
}
#endif
static NcMovieClock movie_clock;
static unsigned movie_milli_fps;
unsigned nc_present_movie_rate(void)
{
    return __atomic_load_n(&movie_milli_fps, __ATOMIC_ACQUIRE);
}
static void movie_rate(unsigned rate)
{
    if (nc_present_movie_rate() != rate) {
        __atomic_store_n(&movie_milli_fps, rate, __ATOMIC_RELEASE);
        nc_log("BF-Movie", "source_millifps=%u", rate);
        g_next_present = g_panel_slot = 0;
    }
}
static unsigned g_panel_divisor;
static unsigned g_fps_limit;
static int g_movie_mode;
static bool g_movie_force;
static uint32_t g_movie_w,g_movie_h;
void nc_present_set_movie(int mode)
{
    mode=mode>=0&&mode<=3?mode:0;
    int old=__atomic_exchange_n(&g_movie_mode,mode,__ATOMIC_ACQ_REL);
    if(old!=mode)__atomic_store_n(&g_movie_force,false,__ATOMIC_RELEASE);
    hle_back_movie_tracking(mode!=0);nc_movie_enable(hle_back_movie_tracking_on());
}
bool nc_present_toggle_movie(void)
{
    bool force=!__atomic_load_n(&g_movie_force,__ATOMIC_ACQUIRE);
    __atomic_store_n(&g_movie_force,force,__ATOMIC_RELEASE);return force;
}
static void movie_layout(void)
{
    uint64_t source=hle_back_movie_status();
    int mode=__atomic_load_n(&g_movie_mode,__ATOMIC_ACQUIRE);
    bool force=__atomic_load_n(&g_movie_force,__ATOMIC_ACQUIRE);
    g_movie_w=g_movie_h=0;
    if(force||(mode&&source)) {
        if(mode==2) {g_movie_w=16;g_movie_h=9;}
        else if(mode==3&&source) {g_movie_w=source&0xffffu;g_movie_h=source>>16&0xffffu;}
        else {g_movie_w=4;g_movie_h=3;}
    }
}
static pthread_mutex_t g_framing_lock = PTHREAD_MUTEX_INITIALIZER;
static int g_pending_framing[7] = {0, 0, 0, 0, 100, 0, 0};
static int g_framing[7] = {0, 0, 0, 0, 100, 0, 0};
static unsigned g_framing_generation, g_applied_framing;

void nc_present_set_framing(int left, int right, int top, int bottom, int zoom, int shift_x, int shift_y)
{
    int v[7] = {left, right, top, bottom, zoom, shift_x, shift_y};
    for (int i = 0; i < 4; i++) v[i] = v[i] < 0 ? 0 : v[i] > 15 ? 15 : v[i];
    v[4] = zoom < 100 ? 100 : zoom > 200 ? 200 : zoom;
    for (int i = 5; i < 7; i++) v[i] = v[i] < -20 ? -20 : v[i] > 20 ? 20 : v[i];
    pthread_mutex_lock(&g_framing_lock);
    if (memcmp(g_pending_framing, v, sizeof(v))) {
        memcpy(g_pending_framing, v, sizeof(v));
        __atomic_add_fetch(&g_framing_generation, 1, __ATOMIC_RELEASE);
    }
    pthread_mutex_unlock(&g_framing_lock);
}

/* One atomic snapshot for the present key and the sampling rectangle. */
static uint64_t g_loupe;
static uint64_t g_picture_request;
static uint64_t g_picture_applied; /* presentation thread */
#define LOUPE_ACTIVE (1ull << 32)

void nc_present_set_loupe(bool enabled, int x, int y)
{
    const uint64_t state = enabled ? LOUPE_ACTIVE | ((uint64_t)(uint16_t)x << 16) | (uint16_t)y : 0;
    __atomic_store_n(&g_loupe, state, __ATOMIC_RELAXED);
}

static void apply_framing(void)
{
    if (__atomic_load_n(&g_framing_generation, __ATOMIC_ACQUIRE) == g_applied_framing) return;
    pthread_mutex_lock(&g_framing_lock);
    memcpy(g_framing, g_pending_framing, sizeof(g_framing));
    g_applied_framing = __atomic_load_n(&g_framing_generation, __ATOMIC_RELAXED);
    pthread_mutex_unlock(&g_framing_lock);
    hle_present_set_framing(g_framing[0], g_framing[1], g_framing[2], g_framing[3], g_framing[4], g_framing[5], g_framing[6]);
    nc_log("hakuX-app", "framing: crop %d,%d,%d,%d%% zoom %d%% shift %d,%d%%", g_framing[0], g_framing[1],
           g_framing[2], g_framing[3], g_framing[4], g_framing[5], g_framing[6]);
}

/* Frame rate from the HLE GPU's presented frames. */
static uint64_t g_win_presented, g_win_start_ns, g_last_present_ns, g_seen_presented;
static float g_fps, g_avg_ms, g_last_ms;

/* debug.hakux.present, for comparisons on the device (read every 64
 * refreshes): "fxaa" / "nofxaa", "sgsr" / "bilinear" (the upscaling),
 * "noaverage" (a larger frame sampled bilinearly); otherwise the settings. */
static struct {
    int fxaa, upscale;      /* -1: the setting's */
    bool average;
} g_dbg = {-1, -1, true};

static bool g_allow_early_retry = true;
bool nc_present_init(void)
{
#ifdef __ANDROID__
    char retry[PROP_VALUE_MAX] = "";
    hle_prop_get("debug.hakux.early_retry", retry);
    g_allow_early_retry = strcmp(retry, "0") != 0;
    nc_log("hakuX-app", "present: early retry %d", (int)g_allow_early_retry);
#endif
    hle_disp_gamma_by_consumer(true); /* before the core starts: frames come without it */
    nc_log("hakuX-app", "present: Vulkan; FXAA %s, upscaling %s", g_fxaa ? "on" : "off",
           g_upscale == NC_UPSCALE_FSR ? "FSR1" : g_upscale == NC_UPSCALE_SGSR ? "SGSR" : "bilinear");
    return true;
}

void nc_present_set_fps_limit(unsigned fps)
{
    g_fps_limit = fps;
    g_present_interval = fps ? 1000000000ull / fps : 0;
    g_next_present = 0;
    g_panel_slot = 0;
}

void nc_present_set_shader(int mode)
{ hle_present_set_shader(mode); }
void nc_present_set_shader_controls(const int values[8])
{ hle_present_set_shader_controls(values); }

void nc_present_set_fxaa(bool on)
{
    g_fxaa = on;
}

void nc_present_set_upscale(int mode)
{
    g_upscale = mode;
}

void nc_present_set_picture(int brightness, int contrast, int saturation, int gamma, int sharpness)
{
    const uint64_t values = (uint64_t)(uint8_t)brightness
                          | (uint64_t)(uint8_t)contrast << 8
                          | (uint64_t)(uint8_t)saturation << 16
                          | (uint64_t)(uint8_t)gamma << 24
                          | (uint64_t)(uint8_t)sharpness << 32;
    __atomic_store_n(&g_picture_request, values, __ATOMIC_RELEASE);
}

void nc_present_set_aspect(NcAspect mode)
{
    g_aspect = mode;
}

void nc_present_set_horplus(bool on)
{
    g_horplus = on;
}

void nc_present_set_widescreen(bool on)
{
    g_widescreen = on;
}

static uint64_t now_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec;
}

#ifdef HAKUX_FRAME_GENERATION_QA
/* Sample both modes from the same clock, including intervals without a
 * midpoint. The audio callback only updates its existing atomic counters. */
static void report_playback(uint64_t now)
{
    static uint64_t last;
    if (now - last < 1000000000ull || nc_paused()) return;
    last = now;
    const HleFrameSnapshot frames = hle_frames_rates(now);
    uint64_t short_calls, missing;
    nc_audio_report_gaps(&short_calls, &missing);
    nc_log("BoxForever-QA", "playback: ns=%llu guest=%llu queued=%llu short=%llu missing=%llu",
           (unsigned long long)now, (unsigned long long)frames.guest,
           (unsigned long long)frames.queued, (unsigned long long)short_calls,
           (unsigned long long)missing);
    const NcDiscStats cpu = nc_disc_stats(true), bg = nc_disc_stats(false);
    nc_log("BoxForever-XISO", "ns=%llu cpu=%llu bytes=%llu cpu_ns=%llu small=%llu small_ns=%llu "
           "slow=%llu bg=%llu bg_bytes=%llu bg_ns=%llu errors=%llu",
           (unsigned long long)now, (unsigned long long)cpu.ops, (unsigned long long)cpu.bytes,
           (unsigned long long)cpu.ns, (unsigned long long)cpu.small, (unsigned long long)cpu.small_ns,
           (unsigned long long)cpu.small_slow, (unsigned long long)bg.ops, (unsigned long long)bg.bytes,
           (unsigned long long)bg.ns, (unsigned long long)(cpu.errors + bg.errors));
}
#endif

static void count_frames(void)
{
    const uint64_t now = now_ns();
#ifdef HAKUX_FRAME_GENERATION_QA
    report_playback(now);
#endif
    uint64_t interval = 0;
    const uint64_t presented = g_present_interval ? hle_presented_frames(&interval) : hle_disp_stats().presented;
    if (!g_win_start_ns) {
        g_win_start_ns = now;
        g_win_presented = g_seen_presented = presented;
        return;
    }
    if (presented > g_seen_presented) {
        if (interval) {
            g_last_ms = (float)interval / 1e6f;
        } else if (g_last_present_ns) {
            g_last_ms = (float)(now - g_last_present_ns) / 1e6f / (float)(presented - g_seen_presented);
        }
        g_last_present_ns = now;
        g_seen_presented = presented;
    }
    if (now - g_win_start_ns >= 500000000ull) {
        const uint64_t n = presented - g_win_presented;
        const float ms = (float)(now - g_win_start_ns) / 1e6f;
        g_fps = (float)n * 1000.0f / ms;
        g_avg_ms = n ? ms / (float)n : 0.0f;
        g_win_start_ns = now;
        g_win_presented = presented;
    }
}

void nc_present_stats(float *fps, float *avg_ms, float *last_ms)
{
    *fps = g_fps;
    *avg_ms = g_avg_ms;
    *last_ms = g_last_ms;
}

bool nc_present_shown(void)
{
    return __atomic_load_n(&g_shown, __ATOMIC_RELAXED);
}

static void debug_poll(void)
{
    static unsigned n;
    if (n++ % 64) {
        return;
    }
    char v[PROP_VALUE_MAX] = "";
    hle_prop_get("debug.hakux.present", v);
    g_dbg.fxaa = strstr(v, "nofxaa") ? 0 : strstr(v, "fxaa") ? 1 : -1;
    g_dbg.upscale = strstr(v, "sgsr") ? NC_UPSCALE_SGSR : strstr(v, "bilinear") ? NC_UPSCALE_BILINEAR : -1;
    g_dbg.average = !strstr(v, "noaverage");
}

/* The frame's half size in the window (clip space), before manual zoom and shift. */
static void place(uint32_t fw, uint32_t fh, uint32_t ww, uint32_t wh, bool expanded, float *sx, float *sy)
{
    const float wa = (float)ww / (float)wh;
    const bool sd = (float)fw / (float)fh < 1.6f;
    const NcAspect aspect = g_horplus && !expanded ? (sd ? NC_ASPECT_4_3 : NC_ASPECT_AUTO) : g_aspect;
    float fa = nc_aspect_ratio(aspect);
    switch (aspect) {
    case NC_ASPECT_STRETCH:
        fa = wa;
        break;
    case NC_ASPECT_AUTO:
    case NC_ASPECT_FILL:
        /* Fill uses the same source proportions as Auto, with the default
         * 16:9 projection when Hor+ has expanded the current frame. */
        fa = nc_present_source_aspect(fw, fh, g_widescreen,
                                     aspect == NC_ASPECT_FILL && g_horplus && expanded);
        break;
    default:
        break;
    }
    if(g_movie_w&&g_movie_h)fa=(float)g_movie_w/g_movie_h;
    fa *= (100.0f - g_framing[0] - g_framing[1]) / (100.0f - g_framing[2] - g_framing[3]);
    /* Some 20:9 panels round the pixel dimensions. Remove their small bars
     * with a uniform scale so the game keeps its projected proportions. */
    const bool horplus_fill = g_horplus && aspect == NC_ASPECT_20_9 && !g_movie_w &&
                              wa >= fa * 0.99f && wa <= fa * 1.01f;
    nc_present_size(wa, fa, g_aspect == NC_ASPECT_FILL || horplus_fill, sx, sy);
    /* One line when the source/window/setting changes: verifies the actual
     * rectangle handed to the Vulkan presenter, without a per-frame trace. */
    static uint64_t last_frame, last_window;
    static int last_mode = -1;
    const uint64_t frame = (uint64_t)fw << 32 | fh, window = (uint64_t)ww << 32 | wh;
    const int mode = g_aspect * 4 + g_widescreen * 2 + expanded +
                     (g_movie_w ? (g_movie_w*4096+g_movie_h)*64 : 0);
    if (frame != last_frame || window != last_window || mode != last_mode) {
        const uint32_t qw = (uint32_t)(ww * *sx + 0.5f), qh = (uint32_t)(wh * *sy + 0.5f);
        const uint32_t vw = qw < ww ? qw : ww, vh = qh < wh ? qh : wh;
        nc_log("hakuX-app", "present layout: aspect=%s frame=%ux%u window=%ux%u viewport=%ux%u offset=%u,%u",
               aspect_modes[g_aspect == NC_ASPECT_FILL ? NC_ASPECT_FILL : aspect].name,
               fw, fh, ww, wh, vw, vh, (ww - vw) / 2, (wh - vh) / 2);
        if (qw != vw || qh != vh) {
            nc_log("hakuX-app", "present layout: uniform fill quad=%ux%u", qw, qh);
        }
        last_frame = frame;
        last_window = window;
        last_mode = mode;
        if(g_movie_w)nc_log("hakuX-app","movie layout: %u:%u",g_movie_w,g_movie_h);
    }
}

/* The panel keeps the current image until another one is submitted. */
static void wait_until(uint64_t until)
{
    const struct timespec ts = {(time_t)(until / 1000000000ull), (long)(until % 1000000000ull)};
    while (clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &ts, NULL) == EINTR) {}
}

static void wait_next_vsync(void)
{
    const uint64_t now = now_ns(), next = nc_dev_nv2a_next_vsync(now, NULL);
    const uint64_t deadline = next ? next + 500000ull : now + 4000000ull;
    /* A new front may arrive just after the unchanged check. Let FIFO pace
     * its submission instead of delaying pickup until the next vsync. */
    const bool front = hle_present_wait_for_front(deadline);
    if (!front) wait_until(deadline);
    hle_frame_trace("wake", "front=%d deadline=%llu", front, (unsigned long long)deadline);
}

/* Change the property token to arm another eight-second capture. */
static void poll_frame_trace(uint64_t now)
{
    static uint64_t next;
    static int token;
    if (now < next) return;
    next = now + 250000000;
    char value[PROP_VALUE_MAX] = "";
    hle_prop_get("debug.hakux.frame_trace", value);
    const int requested = atoi(value);
    if (requested == token) return;
    token = requested;
    hle_frame_trace_arm(token > 0 ? now + 8000000000ull : 0);
}

static void trace_window(const char *event, uint64_t panel, bool pace, unsigned divisor)
{
    if (!hle_frame_trace_active()) return;
    char uncap[PROP_VALUE_MAX] = "";
    const bool effective_uncap = hle_prop_get("debug.hakux.uncap", uncap) > 0
                                 ? atoi(uncap) != 0 : getenv("HAKUX_HLE_UNCAP") != NULL;
    hle_frame_trace(event, "panel_ns=%llu pace=%d divisor=%u fpslimit=%u uncap=%d av=%08x",
                    (unsigned long long)panel, pace, divisor, g_fps_limit,
                    effective_uncap, nc_dev_nv2a_av_mode());
}

bool nc_present_frame(struct ANativeWindow *win)
{
    if (!win) hle_frames_surface(false);
    poll_frame_trace(now_ns());
    hle_present_prepare_shader();
    apply_framing();
    movie_layout();
    count_frames();
    const HlePresentFlush pending = hle_present_flush_pending();
    if (pending != HLE_PRESENT_READY) {
        /* The wait already gave the GPU time. Service window events and
         * retry an in-flight frame without sleeping an extra refresh. */
        return win && pending == HLE_PRESENT_WAITING;
    }
    debug_poll();
    const bool fxaa = g_dbg.fxaa < 0 ? g_fxaa : g_dbg.fxaa != 0;
    const int upscale = g_dbg.upscale < 0 ? g_upscale : g_dbg.upscale;
    const int shader = hle_present_shader_mode();
    const uint64_t loupe = __atomic_load_n(&g_loupe, __ATOMIC_RELAXED);
    const uint64_t picture = __atomic_load_n(&g_picture_request, __ATOMIC_ACQUIRE);
    if (picture != g_picture_applied) {
        hle_present_set_picture((uint8_t)picture, (uint8_t)(picture >> 8), (uint8_t)(picture >> 16),
                                (uint8_t)(picture >> 24), (uint8_t)(picture >> 32));
        g_picture_applied = picture;
    }
    /* what places and filters the frame, beside it and the window */
    const uint64_t key = (picture * 0xa0761d6478bd642full) ^ (loupe * 0xd6e8feb86659fd93ull) ^
                         ((uint64_t)hle_slang_generation() * 0xe7037ed1a0b428dbull) ^
                         ((uint64_t)hle_present_shader_generation()*0x9e3779b97f4a7c15ull) ^ ((uint64_t)fxaa | (uint64_t)upscale << 1 | (uint64_t)g_dbg.average << 4 |
                         (uint64_t)g_widescreen << 5 | (uint64_t)(uint32_t)g_aspect << 8 | (uint64_t)shader << 12 |
                         (uint64_t)g_movie_w<<24 | (uint64_t)g_movie_h<<40);
    const uint64_t now = now_ns();
    const bool tracing = hle_frame_trace_active();
    uint64_t panel = 0;
    uint64_t frame_ns = 0;
    uint64_t stream = win ? nc_movie_timing(&frame_ns) : 0;
    if (stream && (nc_paused() || nc_ke_speed() != 100 || shader == 4)) stream = 0;
    if (movie_clock.stream && (movie_clock.stream != stream ||
        now - movie_clock.last > movie_clock.period * 3 + 50000000)) {
        movie_clock = (NcMovieClock){0};
        movie_rate(0);
    }
    const bool video = stream && movie_clock.active;
    uint64_t output_interval = g_present_interval;
    // Do not add a second limiter to video below the user's cap.
    if (video && frame_ns >= output_interval) output_interval = 0;
    bool framegen = false;
#ifdef HAKUX_FRAME_GENERATION_QA
    const bool want_fg = __atomic_load_n(&g_framegen_requested, __ATOMIC_RELAXED);
    const bool request_fg = want_fg && !stream && win && (!g_fps_limit || g_fps_limit >= 60) && !nc_paused() && nc_ke_speed() == 100 &&
        !fxaa && !shader && !(loupe & LOUPE_ACTIVE) && upscale != HLE_UPSCALE_FSR;
#else
    const bool request_fg = false;
#endif
    const uint64_t tick = ((output_interval || request_fg || stream) && win) || tracing ?
        nc_dev_nv2a_next_vsync(now, &panel) : 0;
#ifdef HAKUX_FRAME_GENERATION_QA
    const uint64_t slot_ns = panel >= 7900000 && panel <= 8800000 ? 2 * panel :
                             panel >= 15900000 && panel <= 17400000 ? panel : 0;
    const bool eligible = request_fg && slot_ns;
    const bool turning = framegen_turning(eligible, now);
    const HleFgState bypass = !want_fg ? HLE_FG_OFF : turning ? HLE_FG_TURNING : HLE_FG_UNAVAILABLE;
    framegen = hle_present_framegen_enable(eligible && !turning, slot_ns, bypass);
    if (framegen && slot_ns) output_interval = slot_ns;
#endif
    const unsigned divisor = win ? nc_present_panel_divisor(output_interval, panel) : 0;
    if (divisor != g_panel_divisor || panel > g_panel_period + 500000 ||
        g_panel_period > panel + 500000) {
        g_panel_slot = 0;
        g_next_present = 0;
    }
    g_panel_divisor = divisor;
    g_panel_period = panel;
    uint64_t deadline = 0;
    bool pace = false;
    if (output_interval && win) {
        /* FIFO already enforces a limit at or above the panel's rate. A
         * second wait near that rate can make the presenter miss refreshes. */
        pace = !panel || panel + 500000ull < output_interval;
    }
    if (shader != 4 && hle_present_unchanged(win, key)) {
        trace_window("unchanged", panel, pace, divisor);
        nc_dev_nv2a_display_pickup(now_ns()); /* it looked: the vblank keeps clear of it */
        wait_next_vsync();
        return true;
    }
    trace_window("window", panel, pace, divisor);
    uint64_t desired = 0;
    if (divisor) {
        const uint64_t slot = nc_present_panel_slot(now, tick, panel, divisor, g_panel_slot);
        g_panel_slot = slot;
        if (now < slot) {
            if (divisor > 1 && !framegen) hle_frames_limit();
            wait_until(slot);
            return true;
        }
        g_panel_slot = slot + panel * divisor;
        /* Queue ahead of the compositor so a frame that finishes early
         * still appears on its assigned refresh. */
        desired = slot + 2 * panel;
        hle_frame_trace("panel_slot", "divisor=%u slot=%llu desired=%llu", divisor,
                        (unsigned long long)slot, (unsigned long long)desired);
    } else if (pace) {
        const uint64_t last = hle_last_window_present_ns();
        deadline = nc_present_deadline(g_next_present, last, output_interval, tick, panel);
        if (now < deadline) {
            hle_frames_limit();
            /* The next pass samples the newest guest frame on the window
             * thread without making the push-buffer decoder wait. */
            wait_until(deadline);
            return true;
        }
    } else {
        g_next_present = 0;
    }
    uint32_t ww = 0, wh = 0, fw = 0, fh = 0;
    static bool early_retry;
    bool transient;
    if (!hle_present_begin(win, &ww, &wh, &transient)) {
        const bool retry = nc_window_retry(&early_retry, g_allow_early_retry && transient && win, output_interval != 0);
        if (retry) hle_frame_trace("acquire_retry", "early=1");
        return retry;
    }
    early_retry = false;
    nc_dev_nv2a_display_pickup(now_ns()); /* the vblank keeps clear of it */
    float sx = 1.0f, sy = 1.0f;
    bool expanded = false;
    if (hle_present_frame(&fw, &fh, &expanded)) {
        place(fw, fh, ww, wh, expanded, &sx, &sy);
        __atomic_store_n(&g_shown, true, __ATOMIC_RELAXED);
    }
    if (stream && !framegen) {
        const bool active = nc_movie_observe(&movie_clock, stream, frame_ns, now);
        movie_rate(active ? (unsigned)((1000000000000ull + frame_ns / 2) / frame_ns) : 0);
        if (active && !output_interval) {
            const uint64_t slot = nc_movie_slot(&movie_clock, now, tick, panel);
            if (slot) {
                desired = slot - panel / 3;
                // FIFO-only drivers cannot consume desiredPresentTime. Submit
                // inside the preceding refresh, with a bounded wait.
                if (!hle_present_timing_available() && slot > now + panel &&
                    slot - panel < now + 16000000) wait_until(slot - panel);
                hle_frame_trace("movie", "stream=%llu period=%llu slot=%llu desired=%llu",
                    (unsigned long long)stream, (unsigned long long)frame_ns,
                    (unsigned long long)slot, (unsigned long long)desired);
            }
        }
    }
    hle_present_end(sx, sy, fxaa, upscale, g_dbg.average, key, (loupe & LOUPE_ACTIVE) != 0,
                    (int16_t)(loupe >> 16) / 32767.0f, (int16_t)loupe / 32767.0f, desired);
    if (pace && !divisor) {
        /* Don't move the whole cadence when one submission is held back. */
        const uint64_t next = g_next_present + output_interval;
        g_next_present = next > now ? next : now + output_interval;
    }
    return true;
}
