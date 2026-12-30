/*
 * hakuX HLE GPU — the window's presenter (swapchain.h): the front frame
 * (display.h) drawn into the app's window through a Vulkan swapchain, once
 * per display refresh, on the window's thread (native/app/present.c).
 *
 * Each refresh: a swapchain image (waiting for one paces the thread to the
 * panel: FIFO), the front frame, and one pass that letterboxes the frame
 * into the image, the rest black, through the display's gamma ramp. The
 * anti-aliasing on the way:
 *  - FXAA over each new frame at its own size, into an image of ours, once a
 *    frame however many refreshes show it;
 *  - a frame larger than its place in the window (a render scale above the
 *    screen's) is averaged down, each window pixel the mean of the frame
 *    pixels it covers, where a bilinear sample would skip most of them and
 *    keep the edges' stairs;
 *  - a smaller one is scaled up bilinearly, or by Snapdragon Game Super
 *    Resolution 1, which rebuilds its edges.
 * FXAA is FXAA 3.11 Quality (Timothy Lottes) as PCSX2's fxaa.fx tunes it
 * (GPL-3.0-or-later); SGSR is Qualcomm's sgsr1_shader_mobile.frag
 * (BSD-3-Clause, licenses/snapdragon-gsr.license.txt).
 *
 * The queue is the render thread's too (hle_vk_queue_lock): queue order
 * puts our reads of a frame after its writes, and the render thread's next
 * write of the slot after our reads (its barriers). The device table is the
 * presenter's own: the render thread's wraps its commands for
 * strip batching (batch.c). The surface follows the window: a new
 * ANativeWindow (the activity's surface made again) gets a new surface and
 * swapchain, none drops them.
 */
#include "hw/xbox/hle/base.h"
#include "hw/xbox/hle/hle.h"
#include "hw/xbox/hle/shader/glsl_compile.h"
#include "hw/xbox/hle/vk/back_int.h"
#include "hw/xbox/hle/vk/compat.h"
#include "hw/xbox/hle/vk/display.h"
#include "hw/xbox/hle/vk/present_wait.h"
#include "hw/xbox/hle/vk/quirks.h"
#include "hw/xbox/hle/vk/slang.h"
#include "hw/xbox/hle/vk/swapchain.h"
#include "hw/xbox/hle/vk/frame_metrics.h"
#include "hw/xbox/hle/vk/frame_trace.h"

#ifdef HAKUX_FRAME_GENERATION_QA
#include "hw/xbox/hle/vk/framegen.h"
#include "hw/xbox/hle/vk/framegen_policy.h"
#endif

#include <android/native_window.h>
#include <pthread.h>

#define T (g_ps.t)
#define PS_FRAMES 3             /* the presenter's submits in flight */
#define PS_RAMP 1024            /* a frame's share of the ramp buffer (768 used) */
#define PS_PUSH_BYTES (24 * sizeof(float))

/* Window pipelines precede the fixed-format FXAA and EASU intermediate passes. */
enum { P_BILINEAR, P_AREA, P_SGSR, P_CRT, P_NTSC, P_TEMPORAL, P_VHS, P_RCAS, P_FXAA, P_EASU, P_COUNT };
enum { POST_NTSC = 3, POST_TEMPORAL, POST_VHS };

typedef struct PsFrame {
    VkCommandPool pool;
    VkCommandBuffer cb;
    VkSemaphore acquired;       /* its swapchain image is ready */
    VkDescriptorSet set[3];     /* the window pass's, FXAA's */
    uint64_t value;             /* its last submitted sequence */
    VkFence done;               /* completion when timelines are unavailable */
#ifdef HAKUX_FRAME_GENERATION_QA
    uint64_t fg_token;
    bool fg_async;
#endif
    bool ramp_stale;            /* its share of the ramp buffer is behind */
} PsFrame;

static struct {
    struct VolkDeviceTable t;
    bool inited, failed;
    VkSemaphore tl;             /* timeline: each submit's value */
    uint64_t submitted, completed;
    VkSampler smp;
    VkDescriptorSetLayout dsl;
    VkPipelineLayout pl;
    VkDescriptorPool dp;
    VkBuffer ubo;
    VkDeviceMemory ubo_mem;
    uint8_t *ubo_map;
    VkShaderModule vs, fs[P_COUNT];
    VkPipeline pipe[P_COUNT];
    VkFormat pipe_fmt;          /* the window pipelines' */
    PsFrame fr[PS_FRAMES];
    unsigned cur;
    /* the window */
    struct ANativeWindow *win;
    int64_t lost_ns;            /* its surface was lost then: tried again a while after */
    VkSurfaceKHR surf;
    VkSwapchainKHR sc;
    VkFormat fmt;
    VkExtent2D ext, wsize;      /* the images' (the panel's orientation), the window's */
    float rot[4];               /* the window's clip space into the images' (k_vs) */
    uint32_t nimg, idx;
    VkImage *img;
    VkImageView *view;
    VkSemaphore *drawn;         /* per-image semaphore consumed by present */
    bool stale;                 /* out of date: made again at the next begin */
    bool follows;               /* its transform is the panel's: SUBOPTIMAL means it turned */
    /* the frame shown */
    HleDispFrame f;
    bool have, using;           /* f held; inside hle_disp_use_begin */
    uint64_t serial;            /* frames taken */
    /* FXAA's */
    VkImage fx_img;
    VkDeviceMemory fx_mem;
    VkImageView fx_view;
    uint32_t fx_w, fx_h;
    uint64_t fx_serial;         /* the frame it holds */
    VkImage up_img;
    VkDeviceMemory up_mem;
    VkImageView up_view;
    uint32_t up_w, up_h;
    uint64_t up_serial;
    bool up_fxaa;
    /* the display's gamma ramp */
    uint8_t ramp[3][256];
    uint32_t ramp_gen;
    /* the last present went through, of f (have), the ramp and the caller's
     * key (hle_present_unchanged) */
    bool shown;
    uint64_t shown_key;
    HlePendingPresent pending;
    uint32_t unchanged_gen, timing_epoch, present_id;
    uint64_t timing_poll_ns;
} g_ps;

#ifdef HAKUX_FRAME_GENERATION_QA
static struct {
    HleFrameGen *engine;
    uint32_t width, height, display_gen, title_epoch;
    uint64_t source_ns, key, serial, report_ns;
    uint64_t next_token;
    HleFgBudget budget;
    HleFgSlow slow;
    unsigned slow_midpoints, relit;
    bool previous_mid, previous_cut;
    HleFgState state;
    unsigned real, generated, scene_fallbacks;
    uint64_t gpu_total_ns;
    unsigned gpu_samples, async_presents;
    bool enabled, have_history, show_real, synthetic, tried_reduced;
} g_fg;

static void reset_framegen_history(void)
{
    g_fg.have_history = false;
    g_fg.budget.stable = g_fg.budget.good_samples = 0;
    g_fg.budget.previous_interval_ns = 0;
    g_fg.slow = (HleFgSlow){0};
    g_fg.previous_mid = g_fg.previous_cut = false;
    g_fg.source_ns = 0;
    g_fg.show_real = false;
}

static void framegen_state(HleFgState state)
{
    if (state == g_fg.state) return;
    g_fg.state = state;
    hle_frames_fg_state(state);
    hle_log("BoxForever-ZeroFG", "Adaptive state=%u, last GPU midpoint=%.2f ms",
            (unsigned)state, g_fg.budget.gpu_ns / 1e6);
}

bool hle_present_framegen_enable(bool enable, uint64_t slot_ns, HleFgState bypass)
{
    if (enable && !g_hvk.caps.framegen_api) {
        enable = false;
        bypass = HLE_FG_UNAVAILABLE;
    }
    if (enable != g_fg.enabled) {
        const bool owed_original = g_fg.show_real;
        if (owed_original) g_ps.shown = false;
        reset_framegen_history();
        g_fg.show_real = owed_original;
        g_fg.enabled = enable;
        g_fg.report_ns = 0;
        g_fg.real = g_fg.generated = g_fg.scene_fallbacks = 0;
        g_fg.gpu_total_ns = g_fg.gpu_samples = g_fg.async_presents = g_fg.slow_midpoints = g_fg.relit = 0;
        if (enable) framegen_state(HLE_FG_WARMING_UP);
    }
    if (slot_ns) g_fg.budget.slot_ns = slot_ns;
    if (!enable) {
        if (bypass == HLE_FG_OFF) g_fg.budget = (HleFgBudget){0};
        framegen_state(bypass);
    }
    return g_fg.show_real || (enable && g_fg.engine &&
                             (g_fg.budget.stable == HLE_FG_STABLE_INTERVALS || g_fg.slow.active) &&
                             (uint64_t)hle_now_ns() >= g_fg.budget.cooldown_until_ns);
}

static bool framegen_in_flight(void)
{
    for (unsigned i = 0; i < PS_FRAMES; i++) if (g_ps.fr[i].fg_token) return true;
    return false;
}

static void collect_framegen(void)
{
    if (!g_fg.engine || !framegen_in_flight()) return;
    if (g_hvk.caps.timeline && g_ps.completed < g_ps.submitted) {
        uint64_t value = 0;
        if (T.vkGetSemaphoreCounterValue(g_hvk.dev, g_ps.tl, &value) == VK_SUCCESS) {
            g_ps.completed = MAX(g_ps.completed, value);
        }
    }
    for (unsigned slot = 0; slot < PS_FRAMES; slot++) {
        PsFrame *frame = &g_ps.fr[slot];
        if (!frame->fg_token) continue;
        const bool complete = frame->value <= g_ps.completed ||
            (!g_hvk.caps.timeline && T.vkGetFenceStatus(g_hvk.dev, frame->done) == VK_SUCCESS);
        if (!complete) continue;
        bool fallback = false, relit = false;
        uint64_t gpu_ns = 0;
        if (hle_fg_result(g_fg.engine, slot, &fallback, &relit, &gpu_ns)) {
            hle_frames_fg_result(frame->fg_token, fallback, gpu_ns);
            hle_fg_cost(&g_fg.budget, hle_now_ns(), gpu_ns, frame->fg_async);
            if (gpu_ns) {
                g_fg.gpu_total_ns += gpu_ns;
                ++g_fg.gpu_samples;
            }
            g_fg.scene_fallbacks += fallback;
            g_fg.relit += relit;
            g_fg.previous_cut = fallback;
        }
        frame->fg_token = 0;
    }
}
#endif

/* Unique guest frames queued to the window, excluding shader-only redraws. */
static uint64_t g_presented_frames;
static uint64_t g_guest_present_ns, g_guest_present_interval, g_window_present_ns;
static uint32_t g_presented_gen, g_presented_swap;

uint64_t hle_presented_frames(uint64_t *interval_ns)
{
    *interval_ns = g_guest_present_interval;
    return g_presented_frames;
}

uint64_t hle_last_window_present_ns(void)
{
    return __atomic_load_n(&g_window_present_ns, __ATOMIC_RELAXED);
}

/* Kept outside the surface's lifetime. Neutral values retain the old gamma/SGSR path exactly. */
/* UI changes pending controls; only the present thread reads applied controls. */
static pthread_mutex_t g_shader_lock = PTHREAD_MUTEX_INITIALIZER;
static int g_shader_pending[8] = {0,1,1,14,24,0,0,0};
static int g_shader_applied[8] = {0,1,1,14,24,0,0,0};
static uint32_t g_shader_pending_gen = 1, g_shader_applied_gen;
static uint32_t g_shader_presented_gen;
static int g_shader_status = HLE_SHADER_PENDING;
static int g_shader_last_presentation = HLE_SHADER_PENDING; /* presenter thread only */
void hle_present_set_shader_controls(const int values[8])
{
    static const int low[8] = {0, 0, 1, 0, 0, 0, 0, 0};
    int v[8];
    v[0] = MAX(0, MIN(values[0], POST_VHS));
    const int high[8] = {POST_VHS, 5, 8, 100, v[0] == POST_VHS ? 100 : 80, 30, 100, 30};
    for (unsigned i = 1; i < 8; i++) v[i] = MAX(low[i], MIN(values[i], high[i]));
    pthread_mutex_lock(&g_shader_lock);
    if(memcmp(v,g_shader_pending,sizeof(v))) {
        memcpy(g_shader_pending,v,sizeof(v));g_shader_pending_gen++;
        g_shader_status = HLE_SHADER_PENDING;
    }
    pthread_mutex_unlock(&g_shader_lock);
}
void hle_present_set_shader(int mode)
{
    int v[8]={mode,1,1,14,24,0,0,0};
    if(mode==2){v[3]=18;v[4]=30;v[5]=12;v[7]=6;}
    if (mode == POST_TEMPORAL) v[7] = 3;
    if (mode == POST_VHS) {
        v[1] = 0;
        v[3] = 55; /* color bleed */
        v[4] = 35; /* line jitter */
        v[6] = 25; /* tape noise */
    }
    hle_present_set_shader_controls(v);
}
void hle_present_prepare_shader(void)
{
    pthread_mutex_lock(&g_shader_lock);
    if(g_shader_applied_gen!=g_shader_pending_gen) {
        memcpy(g_shader_applied,g_shader_pending,sizeof(g_shader_applied));
        g_shader_applied_gen=g_shader_pending_gen;
    }
    pthread_mutex_unlock(&g_shader_lock);
}
int hle_present_shader_mode(void) { return g_shader_applied[0]; }
uint32_t hle_present_shader_generation(void) { return g_shader_applied_gen; }
int hle_present_shader_status(void)
{
    pthread_mutex_lock(&g_shader_lock);
    const int status = g_shader_status;
    pthread_mutex_unlock(&g_shader_lock);
    return status;
}

static void shader_presented(uint32_t generation, bool fallback)
{
    const int status = fallback ? HLE_SHADER_FALLBACK : HLE_SHADER_ACTIVE;
    if (g_shader_presented_gen == generation && g_shader_last_presentation == status) {
        return;
    }
    g_shader_presented_gen = generation;
    g_shader_last_presentation = status;
    pthread_mutex_lock(&g_shader_lock);
    if (g_shader_presented_gen == g_shader_pending_gen) {
        g_shader_status = status;
    }
    pthread_mutex_unlock(&g_shader_lock);
}
static float g_picture[5] = { 1.0f, 1.0f, 1.0f, 1.0f, 1.0f };
static float g_uv[4] = {0.0f, 0.0f, 1.0f, 1.0f};
static float g_zoom = 1.0f, g_shift_x, g_shift_y;

void hle_present_set_framing(int left, int right, int top, int bottom, int zoom, int shift_x, int shift_y)
{
    g_uv[0] = left / 100.0f; g_uv[1] = top / 100.0f;
    g_uv[2] = 1.0f - right / 100.0f; g_uv[3] = 1.0f - bottom / 100.0f;
    g_zoom = zoom / 100.0f;
    g_shift_x = shift_x / 50.0f; g_shift_y = shift_y / 50.0f;
    g_ps.shown = false;
}

void hle_present_set_picture(int brightness, int contrast, int saturation, int gamma, int sharpness)
{
    g_picture[0] = MAX(50, MIN(brightness, 150)) / 100.0f;
    g_picture[1] = MAX(50, MIN(contrast, 150)) / 100.0f;
    g_picture[2] = MAX(0, MIN(saturation, 200)) / 100.0f;
    g_picture[3] = MAX(50, MIN(gamma, 200)) / 100.0f;
    g_picture[4] = MAX(0, MIN(sharpness, 100)) / 100.0f;
    g_ps.shown = false;
}

/* Unrotated destination and original UVs from the exact presentation quad.
 * The window compositor applies the inverse of the GPU's surface pre-rotation. */
static pthread_mutex_t g_quad_lock = PTHREAD_MUTEX_INITIALIZER;
static float g_quad_rect[4], g_quad_uv[4];

static void publish_game_quad(const float *rect, const float *uv)
{
    pthread_mutex_lock(&g_quad_lock);
    memcpy(g_quad_rect, rect, sizeof(g_quad_rect));
    memcpy(g_quad_uv, uv, sizeof(g_quad_uv));
    pthread_mutex_unlock(&g_quad_lock);
}

bool hle_present_game_point(float x, float y, float *u, float *v)
{
    x = 2.0f * x - 1.0f;
    y = 2.0f * y - 1.0f;
    pthread_mutex_lock(&g_quad_lock);
    const float *r = g_quad_rect;
    const bool inside = r[0] < r[2] && r[1] < r[3] &&
        x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3];
    if (inside) {
        *u = g_quad_uv[0] + (x - r[0]) / (r[2] - r[0]) * (g_quad_uv[2] - g_quad_uv[0]);
        *v = g_quad_uv[1] + (y - r[1]) / (r[3] - r[1]) * (g_quad_uv[3] - g_quad_uv[1]);
    }
    pthread_mutex_unlock(&g_quad_lock);
    return inside;
}

/* ---- shaders ---- */

/* rect: x0, y0, x1, y1 in the window's clip space; rot: that space turned
 * into the image's (the panel's orientation: pre-rotated), x' = rot.x x +
 * rot.y y, y' = rot.z x + rot.w y */
static const char k_vs[] =
    "#version 450\n"
    "layout(push_constant) uniform P { vec4 rect; vec4 extra; vec4 rot; vec4 picture; vec4 tune; vec4 uv; } pc;\n"
    "layout(location = 0) out vec2 v_uv;\n"
    "void main() {\n"
    "  vec2 c = vec2(gl_VertexIndex & 1, gl_VertexIndex >> 1);\n"
    "  v_uv = mix(pc.uv.xy, pc.uv.zw, c);\n"
    "  vec2 p = mix(pc.rect.xy, pc.rect.zw, c);\n"
    "  gl_Position = vec4(pc.rot.x * p.x + pc.rot.y * p.y, pc.rot.z * p.x + pc.rot.w * p.y, 0.0, 1.0);\n"
    "}\n";
/* every fragment shader's start: its inputs and the gamma ramp (768 bytes,
 * a channel's 256 after another's, as gamma.c's) */
static const char k_fs_head[] =
    "#version 450\n"
    "layout(push_constant) uniform P { vec4 rect; vec4 extra; vec4 rot; vec4 picture; vec4 tune; vec4 uv; } pc;\n"
    "layout(set = 0, binding = 0) uniform sampler2D u_tex;\n"
    "layout(set = 0, binding = 1, std140) uniform G { uvec4 w[48]; vec4 shader_sizes; vec4 shader_output; vec4 shader_effect; vec4 shader_tune; vec4 shader_temporal; vec4 shader_mask; } g;\n"
    "layout(location = 0) in vec2 v_uv;\n"
    "layout(location = 0) out vec4 o;\n"
    "uint lut(uint i) {\n"
    "  uint word = g.w[i >> 4][(i >> 2) & 3u];\n"
    "  return (word >> ((i & 3u) * 8u)) & 0xFFu;\n"
    "}\n"
    "vec4 ramp(vec3 c) {\n"
    "  uvec3 v = uvec3(clamp(c, 0.0, 1.0) * 255.0 + 0.5);\n"
    "  vec3 rgb = vec3(float(lut(v.r)), float(lut(256u + v.g)), float(lut(512u + v.b))) / 255.0;\n"
    "  if (any(notEqual(pc.picture, vec4(1.0)))) {\n"
    "    rgb = ((rgb - 0.5) * pc.picture.y + 0.5) * pc.picture.x;\n"
    "    float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));\n"
    "    rgb = mix(vec3(luma), rgb, pc.picture.z);\n"
    "    rgb = pow(clamp(rgb, 0.0, 1.0), vec3(1.0 / pc.picture.w));\n"
    "  }\n"
    "  return vec4(rgb, 1.0);\n"
    "}\n";
#include "hw/xbox/hle/vk/post_shaders.h"

static const char k_fs_bilinear[] =
    "void main() {\n"
    "  o = ramp(texture(u_tex, v_uv).rgb);\n"
    "}\n";
/* Down: each window pixel covers extra.xy frame pixels (at most 6 a side
 * counted), each weighted by how much of it it covers: a box filter (on an
 * axis scaled up, 1 pixel wide: the same as bilinear). */
static const char k_fs_area[] =
    "void main() {\n"
    "  vec2 size = vec2(textureSize(u_tex, 0));\n"
    "  vec2 r = clamp(pc.extra.xy, vec2(1.0), vec2(6.0));\n"
    "  vec2 lo = v_uv * size - 0.5 * r, hi = lo + r;\n"
    "  ivec2 i0 = ivec2(floor(lo)), i1 = ivec2(ceil(hi)) - 1, top = ivec2(size) - 1;\n"
    "  vec3 sum = vec3(0.0);\n"
    "  float wsum = 0.0;\n"
    "  for (int y = i0.y; y <= i1.y; y++) {\n"
    "    float wy = min(hi.y, float(y + 1)) - max(lo.y, float(y));\n"
    "    for (int x = i0.x; x <= i1.x; x++) {\n"
    "      float w = (min(hi.x, float(x + 1)) - max(lo.x, float(x))) * wy;\n"
    "      sum += w * texelFetch(u_tex, clamp(ivec2(x, y), ivec2(0), top), 0).rgb;\n"
    "      wsum += w;\n"
    "    }\n"
    "  }\n"
    "  o = ramp(sum / wsum);\n"
    "}\n";
/* FXAA 3.11 Quality as PCSX2 tunes it (edges only: no subpixel blur), into
 * a frame-sized image: no ramp yet. */
static const char k_fs_fxaa[] =
    "const float EDGE_THRESHOLD = 0.063, EDGE_THRESHOLD_MIN = 0.0, SUBPIX = 0.0;\n"
    "const float STEP[12] = float[12](1.5, 2.0, 2.0, 2.0, 2.0, 2.0, 2.0, 2.0, 2.0, 4.0, 8.0, 8.0);\n"
    "float luma(vec3 c) { return dot(c, vec3(0.2126729, 0.7151522, 0.0721750)); }\n"
    "float luma_at(vec2 p) { return luma(textureLod(u_tex, p, 0.0).rgb); }\n"
    "#define LUMA_OFF(x, y) luma(textureLodOffset(u_tex, posM, 0.0, ivec2(x, y)).rgb)\n"
    "void main() {\n"
    "  vec2 rcp = 1.0 / vec2(textureSize(u_tex, 0));\n"
    "  vec2 posM = v_uv;\n"
    "  vec3 rgbM = textureLod(u_tex, posM, 0.0).rgb;\n"
    "  float lumaM = luma(rgbM);\n"
    "  float lumaS = LUMA_OFF(0, 1), lumaE = LUMA_OFF(1, 0), lumaN = LUMA_OFF(0, -1), lumaW = LUMA_OFF(-1, 0);\n"
    "  float rangeMax = max(max(lumaN, lumaW), max(lumaE, max(lumaS, lumaM)));\n"
    "  float rangeMin = min(min(lumaN, lumaW), min(lumaE, min(lumaS, lumaM)));\n"
    "  float range = rangeMax - rangeMin;\n"
    "  if (range < max(EDGE_THRESHOLD_MIN, rangeMax * EDGE_THRESHOLD)) {\n"
    "    o = vec4(rgbM, 1.0);\n"
    "    return;\n"
    "  }\n"
    "  float lumaNW = LUMA_OFF(-1, -1), lumaSE = LUMA_OFF(1, 1), lumaNE = LUMA_OFF(1, -1), lumaSW = LUMA_OFF(-1, 1);\n"
    "  float lumaNS = lumaN + lumaS, lumaWE = lumaW + lumaE;\n"
    "  float edgeHorz = abs(-2.0 * lumaW + lumaNW + lumaSW) + 2.0 * abs(-2.0 * lumaM + lumaNS) +\n"
    "                   abs(-2.0 * lumaE + lumaNE + lumaSE);\n"
    "  float edgeVert = abs(-2.0 * lumaS + lumaSW + lumaSE) + 2.0 * abs(-2.0 * lumaM + lumaWE) +\n"
    "                   abs(-2.0 * lumaN + lumaNW + lumaNE);\n"
    "  bool horzSpan = edgeHorz >= edgeVert;\n"
    "  float subpixA = 2.0 * (lumaNS + lumaWE) + (lumaNW + lumaSW + lumaNE + lumaSE);\n"
    "  float lengthSign = horzSpan ? rcp.y : rcp.x;\n"
    "  if (!horzSpan) {\n"
    "    lumaN = lumaW;\n"
    "    lumaS = lumaE;\n"
    "  }\n"
    "  float subpixB = subpixA * (1.0 / 12.0) - lumaM;\n"
    "  float gradientN = lumaN - lumaM, gradientS = lumaS - lumaM;\n"
    "  float lumaNN = lumaN + lumaM, lumaSS = lumaS + lumaM;\n"
    "  bool pairN = abs(gradientN) >= abs(gradientS);\n"
    "  float gradient = max(abs(gradientN), abs(gradientS));\n"
    "  if (pairN) lengthSign = -lengthSign;\n"
    "  float subpixC = clamp(abs(subpixB) / range, 0.0, 1.0);\n"
    "  vec2 offNP = horzSpan ? vec2(rcp.x, 0.0) : vec2(0.0, rcp.y);\n"
    "  vec2 posB = posM;\n"
    "  if (horzSpan) posB.y += lengthSign * 0.5; else posB.x += lengthSign * 0.5;\n"
    "  vec2 posN = posB - offNP, posP = posB + offNP;\n"
    "  float subpixF = (-2.0 * subpixC + 3.0) * subpixC * subpixC;\n"
    "  if (!pairN) lumaNN = lumaSS;\n"
    "  float gradientScaled = gradient * 0.25;\n"
    "  bool lumaMLTZero = lumaM - lumaNN * 0.5 < 0.0;\n"
    "  float lumaEndN = luma_at(posN) - lumaNN * 0.5, lumaEndP = luma_at(posP) - lumaNN * 0.5;\n"
    "  bool doneN = abs(lumaEndN) >= gradientScaled, doneP = abs(lumaEndP) >= gradientScaled;\n"
    "  if (!doneN) posN -= offNP * STEP[0];\n"
    "  if (!doneP) posP += offNP * STEP[0];\n"
    "  for (int i = 1; i < 12 && !(doneN && doneP); i++) {\n"
    "    if (!doneN) lumaEndN = luma_at(posN) - lumaNN * 0.5;\n"
    "    if (!doneP) lumaEndP = luma_at(posP) - lumaNN * 0.5;\n"
    "    doneN = abs(lumaEndN) >= gradientScaled;\n"
    "    doneP = abs(lumaEndP) >= gradientScaled;\n"
    "    if (!doneN) posN -= offNP * STEP[i];\n"
    "    if (!doneP) posP += offNP * STEP[i];\n"
    "  }\n"
    "  float dstN = horzSpan ? posM.x - posN.x : posM.y - posN.y;\n"
    "  float dstP = horzSpan ? posP.x - posM.x : posP.y - posM.y;\n"
    "  bool goodSpan = dstN < dstP ? (lumaEndN < 0.0) != lumaMLTZero : (lumaEndP < 0.0) != lumaMLTZero;\n"
    "  float pixelOffset = goodSpan ? 0.5 - min(dstN, dstP) / (dstN + dstP) : 0.0;\n"
    "  float offset = max(pixelOffset, subpixF * subpixF * SUBPIX);\n"
    "  if (horzSpan) posM.y += offset * lengthSign; else posM.x += offset * lengthSign;\n"
    "  o = vec4(textureLod(u_tex, posM, 0.0).rgb, 1.0);\n"
    "}\n";
/* Snapdragon Game Super Resolution 1: Qualcomm's sgsr1_shader_mobile.frag
 * (RGBA mode: green as luma), with our input, output and ramp; ViewportInfo
 * is extra (1/w, 1/h, w, h of the frame). */
static const char k_fs_sgsr[] =
    "//====================================================================================\n"
    "//         Copyright (c) 2025, Qualcomm Innovation Center, Inc. All rights reserved.\n"
    "//                         SPDX-License-Identifier: BSD-3-Clause\n"
    "//====================================================================================\n"
    "#define OperationMode 1\n"
    "#define EdgeThreshold 8.0/255.0\n"
    "#define EdgeSharpness 2.0\n"
    "float fastLanczos2(float x) {\n"
    "  float wA = x - 4.0;\n"
    "  float wB = x * wA - wA;\n"
    "  wA *= wA;\n"
    "  return wB * wA;\n"
    "}\n"
    "vec2 weightY(float dx, float dy, float c, float std) {\n"
    "  float x = ((dx * dx) + (dy * dy)) * 0.55 + clamp(abs(c) * std, 0.0, 1.0);\n"
    "  float w = fastLanczos2(x);\n"
    "  return vec2(w, w * c);\n"
    "}\n"
    "void main() {\n"
    "  const int mode = OperationMode;\n"
    "  float edgeThreshold = EdgeThreshold;\n"
    "  float edgeSharpness = EdgeSharpness;\n"
    "  vec4 ViewportInfo = pc.extra;\n"
    "  vec4 color;\n"
    "  color.xyz = textureLod(u_tex, v_uv, 0.0).xyz;\n"
    "  vec3 original = color.xyz;\n"
    "  vec2 imgCoord = ((v_uv * ViewportInfo.zw) + vec2(-0.5, 0.5));\n"
    "  vec2 imgCoordPixel = floor(imgCoord);\n"
    "  vec2 coord = (imgCoordPixel * ViewportInfo.xy);\n"
    "  vec2 pl = (imgCoord + (-imgCoordPixel));\n"
    "  vec4 left = textureGather(u_tex, coord, mode);\n"
    "  float edgeVote = abs(left.z - left.y) + abs(color[mode] - left.y) + abs(color[mode] - left.z);\n"
    "  if (edgeVote > edgeThreshold) {\n"
    "    coord.x += ViewportInfo.x;\n"
    "    vec4 right = textureGather(u_tex, coord + vec2(ViewportInfo.x, 0.0), mode);\n"
    "    vec4 upDown;\n"
    "    upDown.xy = textureGather(u_tex, coord + vec2(0.0, -ViewportInfo.y), mode).wz;\n"
    "    upDown.zw = textureGather(u_tex, coord + vec2(0.0, ViewportInfo.y), mode).yx;\n"
    "    float mean = (left.y + left.z + right.x + right.w) * 0.25;\n"
    "    left = left - vec4(mean);\n"
    "    right = right - vec4(mean);\n"
    "    upDown = upDown - vec4(mean);\n"
    "    color.w = color[mode] - mean;\n"
    "    float sum = (((((abs(left.x) + abs(left.y)) + abs(left.z)) + abs(left.w)) +\n"
    "                  (((abs(right.x) + abs(right.y)) + abs(right.z)) + abs(right.w))) +\n"
    "                 (((abs(upDown.x) + abs(upDown.y)) + abs(upDown.z)) + abs(upDown.w)));\n"
    "    float std = 2.181818 / sum;\n"
    "    vec2 aWY = weightY(pl.x, pl.y + 1.0, upDown.x, std);\n"
    "    aWY += weightY(pl.x - 1.0, pl.y + 1.0, upDown.y, std);\n"
    "    aWY += weightY(pl.x - 1.0, pl.y - 2.0, upDown.z, std);\n"
    "    aWY += weightY(pl.x, pl.y - 2.0, upDown.w, std);\n"
    "    aWY += weightY(pl.x + 1.0, pl.y - 1.0, left.x, std);\n"
    "    aWY += weightY(pl.x, pl.y - 1.0, left.y, std);\n"
    "    aWY += weightY(pl.x, pl.y, left.z, std);\n"
    "    aWY += weightY(pl.x + 1.0, pl.y, left.w, std);\n"
    "    aWY += weightY(pl.x - 1.0, pl.y - 1.0, right.x, std);\n"
    "    aWY += weightY(pl.x - 2.0, pl.y - 1.0, right.y, std);\n"
    "    aWY += weightY(pl.x - 2.0, pl.y, right.z, std);\n"
    "    aWY += weightY(pl.x - 1.0, pl.y, right.w, std);\n"
    "    float finalY = aWY.y / aWY.x;\n"
    "    float maxY = max(max(left.y, left.z), max(right.x, right.w));\n"
    "    float minY = min(min(left.y, left.z), min(right.x, right.w));\n"
    "    finalY = clamp(edgeSharpness * finalY, minY, maxY);\n"
    "    float deltaY = finalY - color.w;\n"
    "    deltaY = clamp(deltaY, -23.0 / 255.0, 23.0 / 255.0);\n" /* smooth high contrast input */
    "    color.x = clamp((color.x + deltaY), 0.0, 1.0);\n"
    "    color.y = clamp((color.y + deltaY), 0.0, 1.0);\n"
    "    color.z = clamp((color.z + deltaY), 0.0, 1.0);\n"
    "  }\n"
    "  if (pc.tune.x < 1.0) color.xyz = mix(original, color.xyz, pc.tune.x);\n"
    "  o = ramp(color.xyz);\n"
    "}\n";

/* AMD FidelityFX Super Resolution 1 (ffx_fsr1.h, its 32-bit FsrEasuF and
 * FsrRcasF), MIT: licenses/amd-fsr1.license.txt. EASU draws into an image
 * of the frame's size in the window: extra = the frame's width and height,
 * the image's. Its reciprocal approximations are exact ones here, kept from
 * dividing by zero. */
static const char k_fs_easu[] =
    "// Copyright (c) 2021 Advanced Micro Devices, Inc. All rights reserved. (MIT)\n"
    "void easuSet(inout vec2 dir, inout float len, float w, float lA, float lB, float lC, float lD,\n"
    "             float lE) {\n"
    "  float lenX = 1.0 / max(max(abs(lD - lC), abs(lC - lB)), 1e-8);\n"
    "  float dirX = lD - lB;\n"
    "  dir.x += dirX * w;\n"
    "  lenX = clamp(abs(dirX) * lenX, 0.0, 1.0);\n"
    "  len += lenX * lenX * w;\n"
    "  float lenY = 1.0 / max(max(abs(lE - lC), abs(lC - lA)), 1e-8);\n"
    "  float dirY = lE - lA;\n"
    "  dir.y += dirY * w;\n"
    "  lenY = clamp(abs(dirY) * lenY, 0.0, 1.0);\n"
    "  len += lenY * lenY * w;\n"
    "}\n"
    "void easuTap(inout vec3 aC, inout float aW, vec2 off, vec2 dir, vec2 len, float lob, float clp,\n"
    "             vec3 c) {\n"
    "  vec2 v = vec2(off.x * dir.x + off.y * dir.y, off.x * -dir.y + off.y * dir.x) * len;\n"
    "  float d2 = min(dot(v, v), clp);\n"
    "  float wB = 2.0 / 5.0 * d2 - 1.0;\n"
    "  float wA = lob * d2 - 1.0;\n"
    "  wB *= wB;\n"
    "  wA *= wA;\n"
    "  wB = 25.0 / 16.0 * wB - (25.0 / 16.0 - 1.0);\n"
    "  float w = wB * wA;\n"
    "  aC += c * w;\n"
    "  aW += w;\n"
    "}\n"
    "void main() {\n"
    "  vec2 inSz = pc.extra.xy, outSz = pc.extra.zw, rin = 1.0 / inSz;\n"
    "  vec2 pp = floor(gl_FragCoord.xy) * (inSz / outSz) + (0.5 * inSz / outSz - 0.5);\n"
    "  vec2 fp = floor(pp);\n"
    "  pp -= fp;\n"
    "  vec2 p0 = fp * rin + vec2(1.0, -1.0) * rin;\n"
    "  vec2 p1 = p0 + vec2(-1.0, 2.0) * rin;\n"
    "  vec2 p2 = p0 + vec2(1.0, 2.0) * rin;\n"
    "  vec2 p3 = p0 + vec2(0.0, 4.0) * rin;\n"
    "  vec4 bczzR = textureGather(u_tex, p0, 0), bczzG = textureGather(u_tex, p0, 1),\n"
    "       bczzB = textureGather(u_tex, p0, 2);\n"
    "  vec4 ijfeR = textureGather(u_tex, p1, 0), ijfeG = textureGather(u_tex, p1, 1),\n"
    "       ijfeB = textureGather(u_tex, p1, 2);\n"
    "  vec4 klhgR = textureGather(u_tex, p2, 0), klhgG = textureGather(u_tex, p2, 1),\n"
    "       klhgB = textureGather(u_tex, p2, 2);\n"
    "  vec4 zzonR = textureGather(u_tex, p3, 0), zzonG = textureGather(u_tex, p3, 1),\n"
    "       zzonB = textureGather(u_tex, p3, 2);\n"
    "  vec4 bczzL = bczzB * 0.5 + (bczzR * 0.5 + bczzG);\n"
    "  vec4 ijfeL = ijfeB * 0.5 + (ijfeR * 0.5 + ijfeG);\n"
    "  vec4 klhgL = klhgB * 0.5 + (klhgR * 0.5 + klhgG);\n"
    "  vec4 zzonL = zzonB * 0.5 + (zzonR * 0.5 + zzonG);\n"
    "  float bL = bczzL.x, cL = bczzL.y, iL = ijfeL.x, jL = ijfeL.y, fL = ijfeL.z, eL = ijfeL.w;\n"
    "  float kL = klhgL.x, lL = klhgL.y, hL = klhgL.z, gL = klhgL.w, oL = zzonL.z, nL = zzonL.w;\n"
    "  vec2 dir = vec2(0.0);\n"
    "  float len = 0.0;\n"
    "  easuSet(dir, len, (1.0 - pp.x) * (1.0 - pp.y), bL, eL, fL, gL, jL);\n"
    "  easuSet(dir, len, pp.x * (1.0 - pp.y), cL, fL, gL, hL, kL);\n"
    "  easuSet(dir, len, (1.0 - pp.x) * pp.y, fL, iL, jL, kL, nL);\n"
    "  easuSet(dir, len, pp.x * pp.y, gL, jL, kL, lL, oL);\n"
    "  vec2 dir2 = dir * dir;\n"
    "  float dirR = dir2.x + dir2.y;\n"
    "  bool zro = dirR < 1.0 / 32768.0;\n"
    "  dirR = zro ? 1.0 : inversesqrt(dirR);\n"
    "  dir.x = zro ? 1.0 : dir.x;\n"
    "  dir *= dirR;\n"
    "  len = len * 0.5;\n"
    "  len *= len;\n"
    "  float stretch = dot(dir, dir) / max(abs(dir.x), abs(dir.y));\n"
    "  vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);\n"
    "  float lob = 0.5 + ((1.0 / 4.0 - 0.04) - 0.5) * len;\n"
    "  float clp = 1.0 / lob;\n"
    "  vec3 f = vec3(ijfeR.z, ijfeG.z, ijfeB.z), g = vec3(klhgR.w, klhgG.w, klhgB.w);\n"
    "  vec3 j = vec3(ijfeR.y, ijfeG.y, ijfeB.y), k = vec3(klhgR.x, klhgG.x, klhgB.x);\n"
    "  vec3 min4 = min(min(f, g), min(j, k)), max4 = max(max(f, g), max(j, k));\n"
    "  vec3 aC = vec3(0.0);\n"
    "  float aW = 0.0;\n"
    "  easuTap(aC, aW, vec2(0.0, -1.0) - pp, dir, len2, lob, clp, vec3(bczzR.x, bczzG.x, bczzB.x));\n"
    "  easuTap(aC, aW, vec2(1.0, -1.0) - pp, dir, len2, lob, clp, vec3(bczzR.y, bczzG.y, bczzB.y));\n"
    "  easuTap(aC, aW, vec2(-1.0, 1.0) - pp, dir, len2, lob, clp, vec3(ijfeR.x, ijfeG.x, ijfeB.x));\n"
    "  easuTap(aC, aW, vec2(0.0, 1.0) - pp, dir, len2, lob, clp, j);\n"
    "  easuTap(aC, aW, vec2(0.0, 0.0) - pp, dir, len2, lob, clp, f);\n"
    "  easuTap(aC, aW, vec2(-1.0, 0.0) - pp, dir, len2, lob, clp, vec3(ijfeR.w, ijfeG.w, ijfeB.w));\n"
    "  easuTap(aC, aW, vec2(1.0, 1.0) - pp, dir, len2, lob, clp, k);\n"
    "  easuTap(aC, aW, vec2(2.0, 1.0) - pp, dir, len2, lob, clp, vec3(klhgR.y, klhgG.y, klhgB.y));\n"
    "  easuTap(aC, aW, vec2(2.0, 0.0) - pp, dir, len2, lob, clp, vec3(klhgR.z, klhgG.z, klhgB.z));\n"
    "  easuTap(aC, aW, vec2(1.0, 0.0) - pp, dir, len2, lob, clp, g);\n"
    "  easuTap(aC, aW, vec2(1.0, 2.0) - pp, dir, len2, lob, clp, vec3(zzonR.z, zzonG.z, zzonB.z));\n"
    "  easuTap(aC, aW, vec2(0.0, 2.0) - pp, dir, len2, lob, clp, vec3(zzonR.w, zzonG.w, zzonB.w));\n"
    "  o = vec4(min(max4, max(min4, aC / aW)), 1.0);\n"
    "}\n";
/* RCAS, over EASU's image on its way into the window (its pixels the
 * window's, one for one): extra.x the sharpness, 2^-stops (FsrRcasCon). */
static const char k_fs_rcas[] =
    "// Copyright (c) 2021 Advanced Micro Devices, Inc. All rights reserved. (MIT)\n"
    "vec3 at(ivec2 p, ivec2 top) { return texelFetch(u_tex, clamp(p, ivec2(0), top), 0).rgb; }\n"
    "void main() {\n"
    "  ivec2 top = textureSize(u_tex, 0) - 1;\n"
    "  ivec2 sp = clamp(ivec2(v_uv * vec2(top + 1)), ivec2(0), top);\n"
    "  vec3 b = at(sp + ivec2(0, -1), top), d = at(sp + ivec2(-1, 0), top), e = at(sp, top);\n"
    "  vec3 f = at(sp + ivec2(1, 0), top), h = at(sp + ivec2(0, 1), top);\n"
    "  vec3 mn4 = min(min(b, d), min(f, h)), mx4 = max(max(b, d), max(f, h));\n"
    "  vec3 hitMin = min(mn4, e) / max(4.0 * mx4, vec3(1e-6));\n"
    "  vec3 hitMax = (1.0 - max(mx4, e)) / min(4.0 * mn4 - 4.0, vec3(-1e-6));\n"
    "  vec3 lobeC = max(-hitMin, hitMax);\n"
    "  float lobe = max(-(0.25 - 1.0 / 16.0), min(max(lobeC.r, max(lobeC.g, lobeC.b)), 0.0)) * pc.extra.x;\n"
    "  o = ramp((lobe * (b + d + h + f) + e) / (4.0 * lobe + 1.0));\n"
    "}\n";

static VkShaderModule module(HleShaderStage stage, const char *head, const char *body)
{
    g_autofree char *src = g_strdup_printf("%s%s", head, body);
    size_t n = 0;
    g_autofree uint32_t *spv = hle_glsl_compile(stage, src, &n);
    VkShaderModule m = VK_NULL_HANDLE;
    VkShaderModuleCreateInfo ci = { .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
                                    .codeSize = n * 4, .pCode = spv };
    if (spv && T.vkCreateShaderModule(g_hvk.dev, &ci, NULL, &m) != VK_SUCCESS) {
        m = VK_NULL_HANDLE;
    }
    return m;
}

static VkPipeline pipeline(VkShaderModule fs, VkFormat fmt)
{
    if (!g_ps.vs || !fs) {
        return VK_NULL_HANDLE;
    }
    VkPipelineShaderStageCreateInfo st[2] = {
        { .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
          .stage = VK_SHADER_STAGE_VERTEX_BIT, .module = g_ps.vs, .pName = "main" },
        { .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
          .stage = VK_SHADER_STAGE_FRAGMENT_BIT, .module = fs, .pName = "main" } };
    VkPipelineVertexInputStateCreateInfo vi = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO };
    VkPipelineInputAssemblyStateCreateInfo ia = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO,
        .topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP };
    VkPipelineViewportStateCreateInfo vp = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO,
        .viewportCount = 1, .scissorCount = 1 };
    VkPipelineRasterizationStateCreateInfo rs = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO,
        .polygonMode = VK_POLYGON_MODE_FILL, .cullMode = VK_CULL_MODE_NONE, .lineWidth = 1.0f };
    VkPipelineMultisampleStateCreateInfo ms = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO,
        .rasterizationSamples = VK_SAMPLE_COUNT_1_BIT };
    VkPipelineColorBlendAttachmentState ba = { .colorWriteMask = 0xF };
    VkPipelineColorBlendStateCreateInfo cb = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO,
        .attachmentCount = 1, .pAttachments = &ba };
    VkDynamicState dyn[2] = { VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR };
    VkPipelineDynamicStateCreateInfo ds = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO,
        .dynamicStateCount = 2, .pDynamicStates = dyn };
    VkPipelineRenderingCreateInfo rci = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO,
        .colorAttachmentCount = 1, .pColorAttachmentFormats = &fmt };
    VkGraphicsPipelineCreateInfo gci = {
        .sType = VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO, .pNext = &rci,
        .stageCount = 2, .pStages = st, .pVertexInputState = &vi, .pInputAssemblyState = &ia,
        .pViewportState = &vp, .pRasterizationState = &rs, .pMultisampleState = &ms,
        .pColorBlendState = &cb, .pDynamicState = &ds, .layout = g_ps.pl };
    VkPipeline p = VK_NULL_HANDLE;
    if (T.vkCreateGraphicsPipelines(g_hvk.dev, VK_NULL_HANDLE, 1, &gci, NULL, &p) != VK_SUCCESS) {
        p = VK_NULL_HANDLE;
    }
    return p;
}

/* ---- setup ---- */

static bool init(void)
{
    volkLoadDeviceTable(&g_ps.t, g_hvk.dev);
    hle_compat_install(&g_ps.t);        /* below 1.3: as the back end's table */
    VkSemaphoreTypeCreateInfo tci = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_TYPE_CREATE_INFO,
                                      .semaphoreType = VK_SEMAPHORE_TYPE_TIMELINE };
    VkSemaphoreCreateInfo tsi = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO, .pNext = &tci };
    VkSamplerCreateInfo sci = {
        .sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
        .magFilter = VK_FILTER_LINEAR, .minFilter = VK_FILTER_LINEAR,
        .addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE, .maxLod = 0.0f };
    VkDescriptorSetLayoutBinding b[2] = {
        { 0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, NULL },
        { 1, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, NULL } };
    VkDescriptorSetLayoutCreateInfo dci = {
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO, .bindingCount = 2, .pBindings = b };
    if ((g_hvk.caps.timeline &&
         T.vkCreateSemaphore(g_hvk.dev, &tsi, NULL, &g_ps.tl) != VK_SUCCESS) ||
        T.vkCreateSampler(g_hvk.dev, &sci, NULL, &g_ps.smp) != VK_SUCCESS ||
        T.vkCreateDescriptorSetLayout(g_hvk.dev, &dci, NULL, &g_ps.dsl) != VK_SUCCESS) {
        return false;
    }
    VkPushConstantRange pcr = { VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, PS_PUSH_BYTES };
    VkPipelineLayoutCreateInfo lci = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO, .setLayoutCount = 1,
        .pSetLayouts = &g_ps.dsl, .pushConstantRangeCount = 1, .pPushConstantRanges = &pcr };
    VkDescriptorPoolSize ps[2] = { { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, PS_FRAMES * 3 },
                                   { VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, PS_FRAMES * 3 } };
    VkDescriptorPoolCreateInfo pci = {
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO, .maxSets = PS_FRAMES * 3,
        .poolSizeCount = 2, .pPoolSizes = ps };
    VkBufferCreateInfo bci = { .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = PS_FRAMES * PS_RAMP,
                               .usage = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT };
    if (T.vkCreatePipelineLayout(g_hvk.dev, &lci, NULL, &g_ps.pl) != VK_SUCCESS ||
        T.vkCreateDescriptorPool(g_hvk.dev, &pci, NULL, &g_ps.dp) != VK_SUCCESS ||
        T.vkCreateBuffer(g_hvk.dev, &bci, NULL, &g_ps.ubo) != VK_SUCCESS) {
        return false;
    }
    VkMemoryRequirements mr;
    T.vkGetBufferMemoryRequirements(g_hvk.dev, g_ps.ubo, &mr);
    int mt = hle_vk_memtype(mr.memoryTypeBits,
                            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, 0);
    VkMemoryAllocateInfo mai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
                                 .allocationSize = mr.size, .memoryTypeIndex = (uint32_t)mt };
    if (mt < 0 || T.vkAllocateMemory(g_hvk.dev, &mai, NULL, &g_ps.ubo_mem) != VK_SUCCESS ||
        T.vkBindBufferMemory(g_hvk.dev, g_ps.ubo, g_ps.ubo_mem, 0) != VK_SUCCESS ||
        T.vkMapMemory(g_hvk.dev, g_ps.ubo_mem, 0, VK_WHOLE_SIZE, 0, (void **)&g_ps.ubo_map) != VK_SUCCESS) {
        return false;
    }
    for (unsigned i = 0; i < 256; i++) {
        g_ps.ramp[0][i] = g_ps.ramp[1][i] = g_ps.ramp[2][i] = (uint8_t)i;
    }
    for (unsigned i = 0; i < PS_FRAMES; i++) {
        PsFrame *f = &g_ps.fr[i];
        VkCommandPoolCreateInfo cpi = { .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
                                        .flags = VK_COMMAND_POOL_CREATE_TRANSIENT_BIT,
                                        .queueFamilyIndex = g_hvk.qfam };
        VkSemaphoreCreateInfo si = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO };
        VkFenceCreateInfo fi = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
        VkDescriptorSetLayout l[3] = { g_ps.dsl, g_ps.dsl, g_ps.dsl };
        VkDescriptorSetAllocateInfo dai = { .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
                                            .descriptorPool = g_ps.dp, .descriptorSetCount = 3,
                                            .pSetLayouts = l };
        if (T.vkCreateCommandPool(g_hvk.dev, &cpi, NULL, &f->pool) != VK_SUCCESS ||
            T.vkCreateSemaphore(g_hvk.dev, &si, NULL, &f->acquired) != VK_SUCCESS ||
            (!g_hvk.caps.timeline &&
             T.vkCreateFence(g_hvk.dev, &fi, NULL, &f->done) != VK_SUCCESS) ||
            T.vkAllocateDescriptorSets(g_hvk.dev, &dai, f->set) != VK_SUCCESS) {
            return false;
        }
        VkCommandBufferAllocateInfo ai = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
                                           .commandPool = f->pool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
                                           .commandBufferCount = 1 };
        if (T.vkAllocateCommandBuffers(g_hvk.dev, &ai, &f->cb) != VK_SUCCESS) {
            return false;
        }
        f->ramp_stale = true;
    }
    hle_log("hakuX-hle-back", "present: completion via %s",
            g_hvk.caps.timeline ? "timeline semaphore" : "Vulkan fences");
    g_ps.vs = module(HLE_SHADER_VERTEX, k_vs, "");
    static const char *const body[P_COUNT] = {
        [P_BILINEAR] = k_fs_bilinear, [P_AREA] = k_fs_area, [P_SGSR] = k_fs_sgsr,
        [P_CRT] = k_fs_crt, [P_NTSC] = k_fs_ntsc, [P_TEMPORAL] = k_fs_temporal, [P_VHS] = k_fs_vhs,
        [P_RCAS] = k_fs_rcas, [P_FXAA] = k_fs_fxaa, [P_EASU] = k_fs_easu,
    };
    for (unsigned i = 0; i < P_COUNT; i++) {
        g_ps.fs[i] = module(HLE_SHADER_FRAGMENT, k_fs_head, body[i]);
    }
    g_ps.pipe[P_FXAA] = pipeline(g_ps.fs[P_FXAA], VK_FORMAT_R8G8B8A8_UNORM);
    g_ps.pipe[P_EASU] = pipeline(g_ps.fs[P_EASU], VK_FORMAT_R8G8B8A8_UNORM);
    hle_log("hakuX-hle-back", "present: ready (shaders: bilinear %d, averaging %d, SGSR %d, FXAA %d)",
            g_ps.fs[P_BILINEAR] != VK_NULL_HANDLE, g_ps.fs[P_AREA] != VK_NULL_HANDLE,
            g_ps.fs[P_SGSR] != VK_NULL_HANDLE, g_ps.pipe[P_FXAA] != VK_NULL_HANDLE);
    return g_ps.fs[P_BILINEAR] != VK_NULL_HANDLE;
}

/* Every submit of the presenter's done (the timeline), and with the queue
 * idle its presents' waits too: what a swapchain or image being replaced
 * may still be used by. */
static void idle(void)
{
    if (hle_vk_lost()) {
        return;                         /* nothing runs on it any more */
    }
    if (g_hvk.caps.timeline) {
        VkResult r = hle_tl_sem_wait(g_ps.tl, g_ps.submitted, 2000000000ull);
        if (r != VK_TIMEOUT) {
            hle_vk_check(r, "vkWaitSemaphores (present)");
        }
    }
    hle_vk_queue_lock();
    VkResult r = T.vkQueueWaitIdle(g_hvk.queue);
    hle_vk_queue_unlock();
    hle_vk_check(r, "vkQueueWaitIdle (present)");
    if (r == VK_SUCCESS) {
        g_ps.completed = g_ps.submitted;
    }
}

static void drop_images(void)
{
    for (uint32_t i = 0; i < g_ps.nimg; i++) {
        if (g_ps.view && g_ps.view[i]) {
            T.vkDestroyImageView(g_hvk.dev, g_ps.view[i], NULL);
        }
        if (g_ps.drawn && g_ps.drawn[i]) {
            T.vkDestroySemaphore(g_hvk.dev, g_ps.drawn[i], NULL);
        }
    }
    free(g_ps.img);
    free(g_ps.view);
    free(g_ps.drawn);
    g_ps.img = NULL;
    g_ps.view = NULL;
    g_ps.drawn = NULL;
    g_ps.nimg = 0;
}

/* Allocate from the count returned by Vulkan, including partial setup cleanup. */
static VkResult make_images(VkSwapchainKHR sc, VkFormat format)
{
    uint32_t count = 0;
    VkResult r = T.vkGetSwapchainImagesKHR(g_hvk.dev, sc, &count, NULL);
    if (r != VK_SUCCESS || !count) {
        return r != VK_SUCCESS ? r : VK_ERROR_INITIALIZATION_FAILED;
    }
    g_ps.img = calloc(count, sizeof(*g_ps.img));
    if (!g_ps.img) {
        return VK_ERROR_OUT_OF_HOST_MEMORY;
    }
    r = T.vkGetSwapchainImagesKHR(g_hvk.dev, sc, &count, g_ps.img);
    if (r != VK_SUCCESS || !count) {
        return r != VK_SUCCESS ? r : VK_ERROR_INITIALIZATION_FAILED;
    }
    g_ps.view = calloc(count, sizeof(*g_ps.view));
    g_ps.drawn = calloc(count, sizeof(*g_ps.drawn));
    if (!g_ps.view || !g_ps.drawn) {
        return VK_ERROR_OUT_OF_HOST_MEMORY;
    }
    g_ps.nimg = count;
    const VkSemaphoreCreateInfo sci = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO };
    for (uint32_t i = 0; i < count; i++) {
        VkImageViewCreateInfo vci = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = g_ps.img[i],
            .viewType = VK_IMAGE_VIEW_TYPE_2D, .format = format,
            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
        VkImageView view = VK_NULL_HANDLE;
        r = T.vkCreateImageView(g_hvk.dev, &vci, NULL, &view);
        if (r != VK_SUCCESS) {
            return r;
        }
        g_ps.view[i] = view;
        VkSemaphore drawn = VK_NULL_HANDLE;
        r = T.vkCreateSemaphore(g_hvk.dev, &sci, NULL, &drawn);
        if (r != VK_SUCCESS) {
            return r;
        }
        g_ps.drawn[i] = drawn;
    }
    return VK_SUCCESS;
}

/* The window gone, or another: its swapchain and surface go. */
static void drop_window(void)
{
    hle_frames_surface(false);
    g_ps.shown = false;
    if (g_ps.sc || g_ps.surf) {
        idle();
    }
#ifdef HAKUX_FRAME_GENERATION_QA
    if (!hle_vk_lost()) collect_framegen();
    for (unsigned slot = 0; slot < PS_FRAMES; slot++) g_ps.fr[slot].fg_token = 0;
    hle_fg_destroy(g_fg.engine);
    g_fg.engine = NULL;
    g_fg.width = g_fg.height = 0;
    reset_framegen_history();
#endif
    drop_images();
    if (g_ps.sc) {
        T.vkDestroySwapchainKHR(g_hvk.dev, g_ps.sc, NULL);
        g_ps.sc = VK_NULL_HANDLE;
    }
    if (g_ps.surf) {
        vkDestroySurfaceKHR(g_hvk.inst, g_ps.surf, NULL);
        g_ps.surf = VK_NULL_HANDLE;
    }
    g_ps.win = NULL;
}

static bool make_swapchain(uint32_t w, uint32_t h)
{
    VkSurfaceCapabilitiesKHR caps;
    VkBool32 ok = VK_FALSE;
    vkGetPhysicalDeviceSurfaceSupportKHR(g_hvk.phys, g_hvk.qfam, g_ps.surf, &ok);
    if (!ok || vkGetPhysicalDeviceSurfaceCapabilitiesKHR(g_hvk.phys, g_ps.surf, &caps) != VK_SUCCESS) {
        hle_log("hakuX-hle-back", "present: the window's surface can't be presented to");
        return false;
    }
    VkSurfaceFormatKHR fmts[32];
    uint32_t nf = 32;
    vkGetPhysicalDeviceSurfaceFormatsKHR(g_hvk.phys, g_ps.surf, &nf, fmts);
    /* plain 8-bit UNORM: the frame's values go out as they are (an sRGB
     * format would encode them again) */
    VkSurfaceFormatKHR fmt = nf ? fmts[0] : (VkSurfaceFormatKHR){ VK_FORMAT_R8G8B8A8_UNORM, 0 };
    for (int pass = 0; pass < 2; pass++) {
        const VkFormat want = pass ? VK_FORMAT_B8G8R8A8_UNORM : VK_FORMAT_R8G8B8A8_UNORM;
        for (uint32_t i = 0; i < nf; i++) {
            if (fmts[i].format == want && fmts[i].colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                fmt = fmts[i];
                pass = 2;
                break;
            }
        }
    }
    uint32_t n = MAX(caps.minImageCount, 3u);
    if (caps.maxImageCount) {
        n = MIN(n, caps.maxImageCount);
    }
    /* Pre-rotated: the images in the panel's own orientation (its transform
     * now), the picture turned into them as it's drawn. An image in the
     * window's orientation the compositor turns itself, with the GPU at every
     * refresh (Odin 3 and RP5 panels are portrait): that composition took GPU
     * time from the game, and the Odin 3 fell to its 60 Hz mode with it.
     * Qualcomm's EGL had pre-rotated GL's buffers. */
    static const VkSurfaceTransformFlagBitsKHR k_turns[4] = {
        VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR, VK_SURFACE_TRANSFORM_ROTATE_90_BIT_KHR,
        VK_SURFACE_TRANSFORM_ROTATE_180_BIT_KHR, VK_SURFACE_TRANSFORM_ROTATE_270_BIT_KHR };
    static const float k_rot[4][4] = { { 1, 0, 0, 1 }, { 0, -1, 1, 0 }, { -1, 0, 0, -1 }, { 0, 1, -1, 0 } };
    unsigned turn = 0;
    for (unsigned i = 0; i < 4; i++) {
        if (caps.currentTransform == k_turns[i] && (caps.supportedTransforms & k_turns[i])) {
            turn = i;
        }
    }
    const VkSurfaceTransformFlagBitsKHR tf = k_turns[turn];
    g_ps.follows = tf == caps.currentTransform;
    memcpy(g_ps.rot, k_rot[turn], sizeof(g_ps.rot));
    g_ps.wsize = (VkExtent2D){ w, h };
    if (turn & 1) {
        const uint32_t t = w;   /* a quarter turn: the panel's width is the window's height */
        w = h;
        h = t;
    }
    w = MIN(MAX(w, caps.minImageExtent.width), caps.maxImageExtent.width);
    h = MIN(MAX(h, caps.minImageExtent.height), caps.maxImageExtent.height);
    if (hle_quirk(HLE_QUIRK_SWAP_W32) && (w & ~31u) >= MAX(caps.minImageExtent.width, 32u)) {
        w &= ~31u;                      /* older PowerVR drivers (quirks.h) */
    }
    VkCompositeAlphaFlagBitsKHR ca = (caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                                         ? VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR
                                         : VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;
    VkSwapchainKHR old = g_ps.sc;
    if (old) {
        idle();
    }
    VkSwapchainCreateInfoKHR ci = {
        .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR, .surface = g_ps.surf,
        .minImageCount = n, .imageFormat = fmt.format, .imageColorSpace = fmt.colorSpace,
        .imageExtent = { w, h }, .imageArrayLayers = 1,
        .imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
        .imageSharingMode = VK_SHARING_MODE_EXCLUSIVE, .preTransform = tf, .compositeAlpha = ca,
        .presentMode = VK_PRESENT_MODE_FIFO_KHR, .clipped = VK_TRUE, .oldSwapchain = old };
    VkSwapchainKHR sc = VK_NULL_HANDLE;
    VkResult r = T.vkCreateSwapchainKHR(g_hvk.dev, &ci, NULL, &sc);
    drop_images();
    if (old) {
        T.vkDestroySwapchainKHR(g_hvk.dev, old, NULL);
    }
    g_ps.sc = sc;
    if (r != VK_SUCCESS) {
        g_ps.sc = VK_NULL_HANDLE;
        hle_log("hakuX-hle-back", "present: vkCreateSwapchainKHR %ux%u: %d", w, h, r);
        return false;
    }
    r = make_images(sc, fmt.format);
    if (r != VK_SUCCESS) {
        hle_vk_check(r, "present swapchain image setup");
        drop_images();
        T.vkDestroySwapchainKHR(g_hvk.dev, sc, NULL);
        g_ps.sc = VK_NULL_HANDLE;
        return false;
    }
    g_ps.ext = (VkExtent2D){ w, h };
    g_ps.stale = false;
    if (fmt.format != g_ps.pipe_fmt || !g_ps.pipe[P_BILINEAR]) {
        for (unsigned i = 0; i < P_FXAA; i++) {
            if (g_ps.pipe[i]) {
                T.vkDestroyPipeline(g_hvk.dev, g_ps.pipe[i], NULL);
            }
            g_ps.pipe[i] = pipeline(g_ps.fs[i], fmt.format);
        }
        g_ps.pipe_fmt = fmt.format;
    }
    if (!g_ps.pipe[P_BILINEAR]) {
        g_ps.stale = true;
        return false;
    }
    g_ps.fmt = fmt.format;
    g_ps.present_id = 0;
    g_ps.timing_poll_ns = 0;
    hle_frames_swapchain(++g_ps.timing_epoch);
    hle_frames_surface(true);
#ifdef HAKUX_FRAME_GENERATION_QA
    hle_frames_fg_timing(g_hvk.caps.display_timing && T.vkGetPastPresentationTimingGOOGLE);
#endif
    hle_frame_trace("swapchain", "epoch=%u size=%ux%u display_timing=%d",
                    g_ps.timing_epoch, w, h, g_hvk.caps.display_timing);
    hle_log("hakuX-hle-back", "present: swapchain %ux%u (the window %ux%u, turned %u degrees), %u images, "
            "format %d", w, h, g_ps.wsize.width, g_ps.wsize.height, turn * 90, g_ps.nimg, fmt.format);
    return true;
}

/* ---- each refresh ---- */

/* The presenter's calls and waits (statistics) */
static int64_t g_submit_ns, g_present_ns, g_wait_ns, g_acquire_ns;

static VkResult wait_value(uint64_t v, uint64_t timeout)
{
    if (v <= g_ps.completed) {
        return VK_SUCCESS;              /* zero, or already observed before a fence was reused */
    }
    if (hle_vk_lost()) {
        return VK_ERROR_DEVICE_LOST;
    }
    const int64_t start = hle_now_ns();
    VkResult r;
    if (g_hvk.caps.timeline) {
        r = hle_tl_sem_wait(g_ps.tl, v, timeout);
    } else {
        VkFence fence = VK_NULL_HANDLE;
        for (unsigned i = 0; i < PS_FRAMES; i++) {
            if (g_ps.fr[i].value == v) {
                fence = g_ps.fr[i].done;
                break;
            }
        }
        if (!fence) {
            hle_log("hakuX-hle-back", "present: no fence for an outstanding sequence");
            return VK_ERROR_UNKNOWN;
        }
        r = T.vkWaitForFences(g_hvk.dev, 1, &fence, VK_TRUE, timeout);
    }
    const int64_t elapsed = hle_now_ns() - start;
    g_wait_ns += elapsed;
    if (elapsed >= 100000000ll || (r != VK_SUCCESS && r != VK_TIMEOUT)) {
        hle_log("hakuX-hle-back",
                "present wait: start=%lld ns duration=%.1f ms result=%d expected=%llu submitted=%llu completed=%llu",
                (long long)start, elapsed / 1e6, r, (unsigned long long)v,
                (unsigned long long)g_ps.submitted, (unsigned long long)g_ps.completed);
    }
    if (r == VK_SUCCESS) {
        g_ps.completed = v;              /* this queue completes the earlier sequences too */
    } else if (r != VK_TIMEOUT) {
        hle_vk_check(r, "present completion");
    }
    return r;
}

static void lose_window(void)
{
    g_ps.lost_ns = hle_now_ns();
    drop_window();
}

static HleFrameId presented_id(void)
{
    return g_ps.have ? (HleFrameId){g_ps.f.title_epoch, g_ps.f.swap_id} : (HleFrameId){0};
}

static int timing_order(const void *a, const void *b)
{
    const uint64_t x = ((const VkPastPresentationTimingGOOGLE *)a)->actualPresentTime;
    const uint64_t y = ((const VkPastPresentationTimingGOOGLE *)b)->actualPresentTime;
    return (x > y) - (x < y);
}

/* WSI returns completed timing records asynchronously; this path never waits for a present. */
static void poll_display_timing(void)
{
    if (!g_ps.sc || !g_hvk.caps.display_timing || !T.vkGetPastPresentationTimingGOOGLE) return;
    const uint64_t now = hle_now_ns();
    if (now < g_ps.timing_poll_ns) return;
    g_ps.timing_poll_ns = now + 25000000;
    VkPastPresentationTimingGOOGLE timings[32];
    uint32_t n = ARRAY_SIZE(timings);
    const VkResult r = T.vkGetPastPresentationTimingGOOGLE(g_hvk.dev, g_ps.sc, &n, timings);
    if (r != VK_SUCCESS && r != VK_INCOMPLETE) return;
    qsort(timings, n, sizeof(*timings), timing_order);
    for (uint32_t i = 0; i < n; i++) {
        const VkPastPresentationTimingGOOGLE *sample = &timings[i];
        if (!sample->actualPresentTime) continue;
        hle_frames_displayed(g_ps.timing_epoch, sample->presentID, sample->actualPresentTime);
        hle_frame_trace("displayed", "vk_epoch=%u id=%u actual=%llu",
                        g_ps.timing_epoch, sample->presentID, (unsigned long long)sample->actualPresentTime);
    }
}

static void present_submitted(bool cpu_wait, uint64_t key, uint32_t shader_gen, bool shader_fallback,
                              uint64_t desired_ns)
{
    const bool timed = g_hvk.caps.display_timing && T.vkGetPastPresentationTimingGOOGLE;
    if (timed && !++g_ps.present_id) {
        ++g_ps.present_id;
        hle_frames_swapchain(++g_ps.timing_epoch);
    }
    const VkPresentTimeGOOGLE time = {.presentID = g_ps.present_id, .desiredPresentTime = desired_ns};
    const VkPresentTimesInfoGOOGLE times = {.sType = VK_STRUCTURE_TYPE_PRESENT_TIMES_INFO_GOOGLE,
                                         .swapchainCount = 1, .pTimes = &time};
    bool synthetic = false;
#ifdef HAKUX_FRAME_GENERATION_QA
    synthetic = g_fg.synthetic;
#endif
    const HleFrameId id = synthetic ? (HleFrameId){0} : presented_id();
    const VkPresentInfoKHR pi = {
        .sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, .pNext = timed ? &times : NULL, .waitSemaphoreCount = cpu_wait ? 0 : 1,
        .pWaitSemaphores = &g_ps.drawn[g_ps.idx], .swapchainCount = 1,
        .pSwapchains = &g_ps.sc, .pImageIndices = &g_ps.idx };
    hle_vk_queue_lock();
    const int64_t start = hle_now_ns();
    VkResult pr = hle_vk_lost() ? VK_ERROR_DEVICE_LOST : T.vkQueuePresentKHR(g_hvk.queue, &pi);
    const int64_t elapsed = hle_now_ns() - start;
    hle_vk_queue_unlock();
    g_present_ns += elapsed;
    hle_frame_trace("vkQueuePresentKHR", "%u %u vk_epoch=%u id=%u start=%lld duration=%lld result=%d",
                    id.epoch, id.swap, g_ps.timing_epoch, timed ? time.presentID : 0,
                    (long long)start, (long long)elapsed, pr);
    if (pr != VK_SUCCESS && pr != VK_SUBOPTIMAL_KHR) hle_frames_failure(id, HLE_FRAME_PRESENT);
    if (elapsed >= 100000000ll) {
        hle_log("hakuX-hle-back", "vkQueuePresentKHR: start=%lld ns duration=%.1f ms result=%d "
                "submitted=%llu completed=%llu", (long long)start, elapsed / 1e6, pr,
                (unsigned long long)g_ps.submitted, (unsigned long long)g_ps.completed);
    }
    if (pr == VK_SUCCESS || pr == VK_SUBOPTIMAL_KHR) {
        const bool shader_redraw = hle_present_shader_mode() == POST_TEMPORAL ||
                                   shader_gen != g_shader_presented_gen;
        if (!synthetic) {
            hle_frames_queued(id, shader_redraw, g_ps.timing_epoch, timed ? time.presentID : 0,
                              (uint64_t)(start + elapsed));
        }
#ifdef HAKUX_FRAME_GENERATION_QA
        if (synthetic) {
            hle_frames_fg_queued(g_ps.fr[g_ps.cur].fg_token, g_ps.timing_epoch,
                                 timed ? time.presentID : 0, (uint64_t)(start + elapsed));
        }
        if (g_fg.enabled) {
            if (!g_fg.report_ns) g_fg.report_ns = (uint64_t)start;
            if (synthetic && !cpu_wait) ++g_fg.async_presents;
            if (synthetic && g_fg.slow.active) ++g_fg.slow_midpoints;
            if (synthetic) ++g_fg.generated;
            else if (g_ps.have && (g_ps.f.gen != g_presented_gen || g_ps.f.swap_id != g_presented_swap)) ++g_fg.real;
            const uint64_t sample = (uint64_t)start - g_fg.report_ns;
            if (sample >= 1000000000ull) {
                hle_log("BoxForever-ZeroFG", "queued: real=%.1f midpoints=%.1f total=%.1f fps, scene-fallbacks=%u gpu-us=%.0f samples=%u async=%u slow=%u relit=%u",
                        g_fg.real * 1e9 / sample, g_fg.generated * 1e9 / sample,
                        (g_fg.real + g_fg.generated) * 1e9 / sample, g_fg.scene_fallbacks,
                        g_fg.gpu_samples ? g_fg.gpu_total_ns / (1000.0 * g_fg.gpu_samples) : 0.0, g_fg.gpu_samples,
                        g_fg.async_presents, g_fg.slow_midpoints, g_fg.relit);
                g_fg.report_ns = (uint64_t)start;
                g_fg.real = g_fg.generated = g_fg.scene_fallbacks = 0;
                g_fg.gpu_total_ns = g_fg.gpu_samples = g_fg.async_presents = g_fg.slow_midpoints = g_fg.relit = 0;
            }
        }
#endif
        __atomic_store_n(&g_window_present_ns, (uint64_t)start, __ATOMIC_RELAXED);
        g_ps.shown = true;
        g_ps.shown_key = key;
        if (g_ps.have && !synthetic) {
            if (!g_presented_frames || g_ps.f.gen != g_presented_gen ||
                g_ps.f.swap_id != g_presented_swap) {
                g_presented_gen = g_ps.f.gen;
                g_presented_swap = g_ps.f.swap_id;
                if (g_guest_present_ns) {
                    g_guest_present_interval = (uint64_t)start - g_guest_present_ns;
                }
                g_guest_present_ns = (uint64_t)start;
                g_presented_frames++;
            }
            shader_presented(shader_gen, shader_fallback);
        }
    }
    if (pr == VK_ERROR_OUT_OF_DATE_KHR || (pr == VK_SUBOPTIMAL_KHR && g_ps.follows)) {
        g_ps.stale = true;
    } else if (pr == VK_ERROR_SURFACE_LOST_KHR) {
        lose_window();
    } else if (pr != VK_SUCCESS && pr != VK_SUBOPTIMAL_KHR) {
        hle_vk_check(pr, "vkQueuePresentKHR");
        g_ps.failed = true;
    }
    g_ps.cur = (g_ps.cur + 1) % PS_FRAMES;
}

HlePresentFlush hle_present_flush_pending(void)
{
    if (g_ps.failed || hle_vk_lost()) {
        return HLE_PRESENT_FAILED;
    }
    poll_display_timing();
    if (!g_ps.pending.value) {
#ifdef HAKUX_FRAME_GENERATION_QA
        collect_framegen();
#endif
        return HLE_PRESENT_READY;
    }
    const VkResult r = hle_present_wait_pending(&g_ps.pending, HLE_PRESENT_REFRESH_WAIT_NS,
                                               wait_value, present_submitted);
    if (r == VK_TIMEOUT) {
        return HLE_PRESENT_WAITING;
    }
    if (r != VK_SUCCESS) {
        hle_frames_failure(presented_id(), HLE_FRAME_PRESENT);
        g_ps.failed = true;
    }
#ifdef HAKUX_FRAME_GENERATION_QA
    if (r == VK_SUCCESS) collect_framegen();
#endif
    return g_ps.failed ? HLE_PRESENT_FAILED : HLE_PRESENT_READY;
}

bool hle_present_timing_available(void)
{
    return g_hvk.caps.display_timing && T.vkGetPastPresentationTimingGOOGLE;
}

bool hle_present_unchanged(struct ANativeWindow *win, uint64_t key)
{
#ifdef HAKUX_FRAME_GENERATION_QA
    if (g_fg.show_real) return false;
#endif
    if (g_ps.pending.value || !g_ps.shown || !win || win != g_ps.win || g_ps.stale || !g_ps.sc || key != g_ps.shown_key ||
        (uint32_t)ANativeWindow_getWidth(win) != g_ps.wsize.width ||
        (uint32_t)ANativeWindow_getHeight(win) != g_ps.wsize.height || hle_disp_gamma_seq() != g_ps.ramp_gen) {
        return false;
    }
    uint32_t gen, swap_id;
    const bool front = hle_disp_front(&gen, &swap_id);
    if (front != g_ps.have) {
        return false;
    }
    g_ps.unchanged_gen = gen;
    return !front || (gen == g_ps.f.gen && swap_id == g_ps.f.swap_id);
}

bool hle_present_wait_for_front(uint64_t deadline_ns)
{
    return hle_disp_wait_for_front(g_ps.have, g_ps.unchanged_gen, g_ps.f.swap_id, deadline_ns);
}

bool hle_present_begin(struct ANativeWindow *win, uint32_t *w, uint32_t *h, bool *retry)
{
    *retry = false;
    if (g_ps.failed || !hle_vk_ready() || hle_vk_lost()) {
        return false;
    }
    if (g_ps.pending.value) {
        return false;
    }
    if (!g_ps.inited) {
        g_ps.inited = true;
        if (!g_hvk.caps.swapchain || !init()) {
            g_ps.failed = true;
            hle_log("hakuX-hle-back", "present: %s: nothing shown",
                    g_hvk.caps.swapchain ? "setup failed" : "no Vulkan swapchain on this device");
            return false;
        }
    }
    /* a lost surface's window may come back at the same address: a while
     * later, whatever window there is gets a new one */
    if (win != g_ps.win && (!win || hle_now_ns() - g_ps.lost_ns > 250000000ll)) {
        drop_window();
        if (win) {
            VkAndroidSurfaceCreateInfoKHR sci = { .sType = VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR,
                                                  .window = win };
            if (vkCreateAndroidSurfaceKHR(g_hvk.inst, &sci, NULL, &g_ps.surf) != VK_SUCCESS) {
                g_ps.surf = VK_NULL_HANDLE;
                g_ps.lost_ns = hle_now_ns();
                hle_log("hakuX-hle-back", "present: no surface for the window");
            } else {
                g_ps.win = win;
            }
        }
    }
    if (!g_ps.surf) {
        return false;
    }
    const uint32_t ww = (uint32_t)ANativeWindow_getWidth(win), wh = (uint32_t)ANativeWindow_getHeight(win);
    if ((!g_ps.sc || g_ps.stale || ww != g_ps.wsize.width || wh != g_ps.wsize.height) && !make_swapchain(ww, wh)) {
        return false;
    }
    PsFrame *f = &g_ps.fr[g_ps.cur];
    VkResult r = wait_value(f->value, HLE_PRESENT_REFRESH_WAIT_NS);
    if (r != VK_SUCCESS) {
        g_ps.failed = r != VK_TIMEOUT;
        return false;
    }
#ifdef HAKUX_FRAME_GENERATION_QA
    collect_framegen();       /* a slot's results precede command-pool reuse */
#endif
    const HleFrameId attempted = hle_frames_acquire_start();
    const int64_t ta0 = hle_now_ns();
    r = hle_present_acquire_image(T.vkAcquireNextImageKHR, g_hvk.dev, g_ps.sc, f->acquired, &g_ps.idx);
    const int64_t acquire_elapsed = hle_now_ns() - ta0;
    *retry = r == VK_TIMEOUT || r == VK_NOT_READY;
    g_acquire_ns += acquire_elapsed;
    hle_frame_trace("acquire", "%u %u vk_epoch=%u start=%lld duration=%lld result=%d",
                    attempted.epoch, attempted.swap, g_ps.timing_epoch, (long long)ta0,
                    (long long)acquire_elapsed, r);
    hle_frames_acquire_end(attempted, r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR);
    if (acquire_elapsed >= 50000000ll) {
        hle_log("hakuX-hle-back",
                "vkAcquireNextImageKHR: start=%lld ns duration=%.1f ms result=%d submitted=%llu completed=%llu",
                (long long)ta0, acquire_elapsed / 1e6, r,
                (unsigned long long)g_ps.submitted, (unsigned long long)g_ps.completed);
    }
    if (r == VK_ERROR_OUT_OF_DATE_KHR) {
        g_ps.stale = true;
        return false;
    }
    if (r == VK_ERROR_SURFACE_LOST_KHR) {
        lose_window();
        return false;
    }
    if (r != VK_SUCCESS && r != VK_SUBOPTIMAL_KHR) {
        if (r != VK_TIMEOUT && r != VK_NOT_READY) {
            hle_vk_check(r, "vkAcquireNextImageKHR");
        }
        return false;                   /* timed out: the next refresh tries again */
    }
    if (r == VK_SUBOPTIMAL_KHR && g_ps.follows) {
        g_ps.stale = true;              /* the panel turned: this image, then another swapchain */
    }
    if (g_ps.idx >= g_ps.nimg) {
        hle_log("hakuX-hle-back", "present: invalid swapchain image index %u of %u", g_ps.idx, g_ps.nimg);
        g_ps.failed = true;            /* the acquire may already have signaled its semaphore */
        return false;
    }
    *w = g_ps.wsize.width;
    *h = g_ps.wsize.height;
    return true;
}

bool hle_present_frame(uint32_t *w, uint32_t *h, bool *horplus)
{
    hle_disp_use_begin();               /* the slots' images stay until the submit */
    g_ps.using = true;
    if (g_ps.have && g_ps.f.gen != hle_disp_gen()) {
        g_ps.have = false;              /* the display was made again: its image is gone */
    }
    bool acquire = true;
#ifdef HAKUX_FRAME_GENERATION_QA
    acquire = !g_fg.show_real || !g_ps.have;
#endif
    HleDispFrame f;
    if (acquire && hle_disp_acquire(&f, true) && (!g_ps.have || f.slot != g_ps.f.slot)) {
        /* a new frame: the one shown goes back (its reads are submitted, and
         * the render thread's next write of it comes after them) */
        if (g_ps.have) {
            hle_disp_release(g_ps.f.slot);
        }
        g_ps.f = f;
        g_ps.have = true;
        g_ps.serial++;
    }
    if (g_ps.have) {
        *w = g_ps.f.w;
        *h = g_ps.f.h;
        *horplus = g_ps.f.horplus;
    }
    return g_ps.have;
}

/* The FXAA image at the frame's size. */
static bool fxaa_target(uint32_t w, uint32_t h)
{
    if (g_ps.fx_img && g_ps.fx_w == w && g_ps.fx_h == h) {
        return true;
    }
    if (g_ps.fx_img) {
        if (wait_value(g_ps.submitted, 1000000000ull) != VK_SUCCESS) {
            return false;
        }
        T.vkDestroyImageView(g_hvk.dev, g_ps.fx_view, NULL);
        T.vkDestroyImage(g_hvk.dev, g_ps.fx_img, NULL);
        T.vkFreeMemory(g_hvk.dev, g_ps.fx_mem, NULL);
        g_ps.fx_img = VK_NULL_HANDLE;
    }
    VkImageCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .imageType = VK_IMAGE_TYPE_2D,
        .format = VK_FORMAT_R8G8B8A8_UNORM, .extent = { w, h, 1 }, .mipLevels = 1, .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT, .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED };
    if (T.vkCreateImage(g_hvk.dev, &ici, NULL, &g_ps.fx_img) != VK_SUCCESS) {
        g_ps.fx_img = VK_NULL_HANDLE;
        return false;
    }
    VkMemoryRequirements mr;
    T.vkGetImageMemoryRequirements(g_hvk.dev, g_ps.fx_img, &mr);
    int mt = hle_vk_memtype(mr.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, 0);
    VkMemoryAllocateInfo mai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
                                 .allocationSize = mr.size, .memoryTypeIndex = (uint32_t)mt };
    VkImageViewCreateInfo vci = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = g_ps.fx_img,
        .viewType = VK_IMAGE_VIEW_TYPE_2D, .format = VK_FORMAT_R8G8B8A8_UNORM,
        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
    if (mt < 0 || T.vkAllocateMemory(g_hvk.dev, &mai, NULL, &g_ps.fx_mem) != VK_SUCCESS ||
        T.vkBindImageMemory(g_hvk.dev, g_ps.fx_img, g_ps.fx_mem, 0) != VK_SUCCESS ||
        T.vkCreateImageView(g_hvk.dev, &vci, NULL, &g_ps.fx_view) != VK_SUCCESS) {
        hle_log("hakuX-hle-back", "present: no %ux%u FXAA image: FXAA off", w, h);
        T.vkDestroyImage(g_hvk.dev, g_ps.fx_img, NULL);
        g_ps.fx_img = VK_NULL_HANDLE;
        g_ps.pipe[P_FXAA] = VK_NULL_HANDLE;
        return false;
    }
    g_ps.fx_w = w;
    g_ps.fx_h = h;
    g_ps.fx_serial = 0;
    return true;
}

/* The FSR image at the frame's size. */
static bool fsr_target(uint32_t w, uint32_t h)
{
    if (g_ps.up_img && g_ps.up_w == w && g_ps.up_h == h) {
        return true;
    }
    if (g_ps.up_img) {
        if (wait_value(g_ps.submitted, 1000000000ull) != VK_SUCCESS) {
            return false;
        }
        T.vkDestroyImageView(g_hvk.dev, g_ps.up_view, NULL);
        T.vkDestroyImage(g_hvk.dev, g_ps.up_img, NULL);
        T.vkFreeMemory(g_hvk.dev, g_ps.up_mem, NULL);
        g_ps.up_img = VK_NULL_HANDLE;
        g_ps.up_mem = VK_NULL_HANDLE;
        g_ps.up_view = VK_NULL_HANDLE;
    }
    VkImageCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .imageType = VK_IMAGE_TYPE_2D,
        .format = VK_FORMAT_R8G8B8A8_UNORM, .extent = { w, h, 1 }, .mipLevels = 1, .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT, .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED };
    if (T.vkCreateImage(g_hvk.dev, &ici, NULL, &g_ps.up_img) != VK_SUCCESS) {
        g_ps.up_img = VK_NULL_HANDLE;
        return false;
    }
    VkMemoryRequirements mr;
    T.vkGetImageMemoryRequirements(g_hvk.dev, g_ps.up_img, &mr);
    int mt = hle_vk_memtype(mr.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, 0);
    VkMemoryAllocateInfo mai = { .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
                                 .allocationSize = mr.size, .memoryTypeIndex = (uint32_t)mt };
    VkImageViewCreateInfo vci = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = g_ps.up_img,
        .viewType = VK_IMAGE_VIEW_TYPE_2D, .format = VK_FORMAT_R8G8B8A8_UNORM,
        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
    if (mt < 0 || T.vkAllocateMemory(g_hvk.dev, &mai, NULL, &g_ps.up_mem) != VK_SUCCESS ||
        T.vkBindImageMemory(g_hvk.dev, g_ps.up_img, g_ps.up_mem, 0) != VK_SUCCESS ||
        T.vkCreateImageView(g_hvk.dev, &vci, NULL, &g_ps.up_view) != VK_SUCCESS) {
        hle_log("hakuX-hle-back", "present: no %ux%u FSR image: FSR off", w, h);
        if (g_ps.up_view) T.vkDestroyImageView(g_hvk.dev, g_ps.up_view, NULL);
        T.vkDestroyImage(g_hvk.dev, g_ps.up_img, NULL);
        if (g_ps.up_mem) T.vkFreeMemory(g_hvk.dev, g_ps.up_mem, NULL);
        g_ps.up_view = VK_NULL_HANDLE; g_ps.up_mem = VK_NULL_HANDLE;
        g_ps.up_img = VK_NULL_HANDLE;
        g_ps.pipe[P_EASU] = VK_NULL_HANDLE;
        return false;
    }
    g_ps.up_w = w;
    g_ps.up_h = h;
    g_ps.up_serial = 0;
    return true;
}

static void barrier(VkCommandBuffer cb, VkImage img, VkImageLayout from, VkImageLayout to,
                    VkPipelineStageFlags2 src, VkAccessFlags2 src_access, VkPipelineStageFlags2 dst,
                    VkAccessFlags2 dst_access)
{
    VkImageMemoryBarrier2 b = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER_2, .srcStageMask = src,
        .srcAccessMask = src_access, .dstStageMask = dst, .dstAccessMask = dst_access,
        .oldLayout = from, .newLayout = to,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .image = img, .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
    VkDependencyInfo di = { .sType = VK_STRUCTURE_TYPE_DEPENDENCY_INFO, .imageMemoryBarrierCount = 1,
                            .pImageMemoryBarriers = &b };
    T.vkCmdPipelineBarrier2(cb, &di);
}

/* A quad of pipeline p over rect (clip space) into the rendering open. */
static void quad(VkCommandBuffer cb, PsFrame *f, unsigned set, VkPipeline p, VkImageView src,
                 const float pc[24], uint32_t w, uint32_t h)
{
    VkDescriptorImageInfo ii = { g_ps.smp, src, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL };
    VkDescriptorBufferInfo bi = { g_ps.ubo, (VkDeviceSize)(f - g_ps.fr) * PS_RAMP, PS_RAMP };
    VkWriteDescriptorSet wr[2] = {
        { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = f->set[set], .dstBinding = 0,
          .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .pImageInfo = &ii },
        { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = f->set[set], .dstBinding = 1,
          .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, .pBufferInfo = &bi } };
    T.vkUpdateDescriptorSets(g_hvk.dev, 2, wr, 0, NULL);
    VkViewport vp = { 0, 0, (float)w, (float)h, 0.0f, 1.0f };
    VkRect2D sc = { { 0, 0 }, { w, h } };
    T.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_GRAPHICS, p);
    T.vkCmdSetViewport(cb, 0, 1, &vp);
    T.vkCmdSetScissor(cb, 0, 1, &sc);
    T.vkCmdBindDescriptorSets(cb, VK_PIPELINE_BIND_POINT_GRAPHICS, g_ps.pl, 0, 1, &f->set[set], 0, NULL);
    T.vkCmdPushConstants(cb, g_ps.pl, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, PS_PUSH_BYTES, pc);
    T.vkCmdDraw(cb, 4, 1, 0, 0);
}

static void rendering(VkCommandBuffer cb, VkImageView v, uint32_t w, uint32_t h, bool clear)
{
    VkRenderingAttachmentInfo ca = {
        .sType = VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO, .imageView = v,
        .imageLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
        .loadOp = clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_DONT_CARE,
        .storeOp = VK_ATTACHMENT_STORE_OP_STORE, .clearValue = { .color = { { 0, 0, 0, 1 } } } };
    VkRenderingInfo ri = { .sType = VK_STRUCTURE_TYPE_RENDERING_INFO, .renderArea = { { 0, 0 }, { w, h } },
                           .layerCount = 1, .colorAttachmentCount = 1, .pColorAttachments = &ca };
    T.vkCmdBeginRendering(cb, &ri);
}

/* How the frame meets the window, logged when that changes. */
static void log_path(unsigned p, bool fxaa, uint32_t vw, uint32_t vh)
{
    static unsigned s_p = ~0u;
    static bool s_fxaa;
    static uint32_t s_w, s_h, s_vw, s_vh;
    if (p == s_p && fxaa == s_fxaa && g_ps.f.w == s_w && g_ps.f.h == s_h && vw == s_vw && vh == s_vh) {
        return;
    }
    s_p = p;
    s_fxaa = fxaa;
    s_w = g_ps.f.w;
    s_h = g_ps.f.h;
    s_vw = vw;
    s_vh = vh;
    hle_log("hakuX-hle-back", "present: %ux%u%s into %ux%u: %s", s_w, s_h, fxaa ? " after FXAA" : "", vw, vh,
            p == P_AREA ? "averaged down" : p == P_RCAS ? "scaled up by FSR1" : p == P_SGSR ? "scaled up by SGSR" : "bilinear");
}

static const float shader_presets[POST_VHS + 1][12] = {
    {0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f},
    {1.00000000f, 0.24000000f, 0.14000000f, 0.00000000f, 0.00000000f, 1.04000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f},
    {1.00000000f, 0.30000000f, 0.18000000f, 0.06000000f, 0.12000000f, 1.05000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f},
    {0.65000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 1.00000000f, 0.40000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f, 0.00000000f},
    {1.00000000f, 0.24000000f, 0.14000000f, 0.03000000f, 0.00000000f, 1.04000000f, 0.00000000f, 0.00000000f, 0.03500000f, 8.00000000f, 0.12000000f, 12.00000000f},
    [POST_VHS] = {1},
};
_Static_assert(768 + 24 * sizeof(float) <= PS_RAMP, "shader controls must fit per-frame UBO");
static void shader_controls(const PsFrame *frame, int mode, float width, float height,
                            uint32_t source_w, uint32_t source_h, bool after_slang)
{
    static int64_t origin;
    const int64_t now = hle_now_ns();
    if (!origin) origin = now;
    float data[24] = {source_w, source_h, g_ps.f.signal_w, g_ps.f.signal_h,
                      width, height, (float)((now-origin)/1e9), (float)(g_ps.submitted % 65536)};
    memcpy(data + 8, shader_presets[mode], 12 * sizeof(float));
    data[9]=g_shader_applied[4]/100.0f;   /* scanlines or VHS line jitter */
    data[10]=g_shader_applied[3]/100.0f;  /* mask strength or VHS color bleed */
    data[11]=g_shader_applied[7]/100.0f;  /* curvature */
    data[12]=g_shader_applied[5]/100.0f;  /* glow */
    data[20]=g_shader_applied[1];data[21]=g_shader_applied[2];
    data[22]=g_shader_applied[6]/100.0f;  /* source blur or VHS tape noise */
    if (mode == POST_VHS) data[7] = (float)(g_ps.serial % 65536); /* advances with game frames */
    memcpy(g_ps.ubo_map + (size_t)(frame-g_ps.fr)*PS_RAMP + 768, data, sizeof(data));
    static int last = -1;
    static uint64_t dimensions;
    static bool last_after_slang;
    const uint64_t current = (uint64_t)g_ps.f.signal_w<<32 | g_ps.f.signal_h;
    if (mode != last || current != dimensions || after_slang != last_after_slang) {
        hle_log("hakuX-hle-back", "post shader: %d source %ux%u signal %ux%u%s; display gamma once", mode,
            source_w, source_h, g_ps.f.signal_w, g_ps.f.signal_h, after_slang ? " after Slang" : "");
        last=mode;dimensions=current;
        last_after_slang = after_slang;
    }
}

/* Magnify half of the visible source along one axis, keeping the existing
 * letterbox and respecting any game framing that clips against the window. */
static void loupe_axis(float *dst0, float *dst1, float *uv0, float *uv1, float pan)
{
    const float dest0 = *dst0, dest1 = *dst1;
    const float clipped0 = MAX(-1.0f, dest0), clipped1 = MIN(1.0f, dest1);
    if (clipped0 >= clipped1) return;

    const float uv_per_unit = (*uv1 - *uv0) / (dest1 - dest0);
    const float visible_uv = (clipped1 - clipped0) * uv_per_unit;
    *uv0 += (clipped0 - dest0) * uv_per_unit + visible_uv * (pan + 1.0f) * 0.25f;
    *uv1 = *uv0 + visible_uv * 0.5f;
    *dst0 = clipped0;
    *dst1 = clipped1;
}

#ifdef HAKUX_FRAME_GENERATION_QA
static HleFrameGen *create_framegen(const HleDispFrame *f, bool reduced)
{
    return hle_fg_create(&T, g_hvk.inst, g_hvk.phys, g_hvk.dev,
                         g_hvk.caps.framegen_api, g_hvk.qfam, g_hvk.caps.sync2,
                         g_hvk.caps.framegen_float16, f->w, f->h, PS_FRAMES, reduced);
}

static VkImageView framegen_source(VkCommandBuffer cmd, uint64_t key, bool eligible, uint64_t desired_ns)
{
    g_fg.synthetic = false;
    const bool present_real = g_fg.show_real;
    g_fg.show_real = false;
    if (present_real) return VK_NULL_HANDLE;  /* the original always follows its midpoint */
    if (!g_fg.enabled || !eligible || !g_ps.have || g_ps.f.w > 1280 || g_ps.f.h > 960) {
        reset_framegen_history();
        if (g_fg.enabled) framegen_state(HLE_FG_UNAVAILABLE);
        return VK_NULL_HANDLE;
    }
    if (g_fg.serial == g_ps.serial) return VK_NULL_HANDLE;
    g_fg.serial = g_ps.serial;

    const HleDispFrame *f = &g_ps.f;
    if (g_fg.display_gen != f->gen || g_fg.title_epoch != f->title_epoch || g_fg.key != key) {
        reset_framegen_history();
        g_fg.display_gen = f->gen;
        g_fg.title_epoch = f->title_epoch;
        g_fg.key = key;
    }
    const uint64_t interval = g_fg.source_ns && f->source_ns > g_fg.source_ns ?
                              f->source_ns - g_fg.source_ns : 0;
    g_fg.source_ns = f->source_ns;
    const uint64_t now = hle_now_ns();
    const bool async_capable = hle_fg_async_capable(g_hvk.caps.timeline, hle_quirk(HLE_QUIRK_PRESENT_CPU_WAIT),
                                                    g_hvk.props.vendorID, g_hvk.props.deviceName, f->w, f->h);
    const uint64_t origin = hle_fg_budget_origin(now, f->source_ns, f->front_ns,
                                                 g_fg.budget.slot_ns, async_capable);
    const bool normal = hle_fg_queued_cadence(&g_fg.budget, interval, now, f->source_ns, origin);
    const bool slow = hle_fg_slow_cadence(&g_fg.slow, interval, normal);
    const bool rest = hle_fg_rest_history(&g_fg.budget, &g_fg.slow, g_fg.previous_mid);
    const bool late = hle_fg_late_original(slow, g_fg.budget.slot_ns, now, g_guest_present_ns);
    if ((!normal && !slow) || rest || late) {
        g_fg.previous_mid = false;
        g_fg.have_history = false;
        framegen_state(HLE_FG_WARMING_UP);
        return VK_NULL_HANDLE;
    }

    if (!hle_fg_has_budget(&g_fg.budget, now, origin, desired_ns, framegen_in_flight())) {
        g_fg.previous_mid = false;
        g_fg.have_history = false;
        framegen_state(HLE_FG_BUDGET);
        return VK_NULL_HANDLE;
    }

    if (g_fg.width != f->w || g_fg.height != f->h) {
        if (g_fg.engine &&
            wait_value(g_ps.submitted, 1000000000ull) != VK_SUCCESS) return VK_NULL_HANDLE;
        collect_framegen();
        hle_fg_destroy(g_fg.engine);
        g_fg.tried_reduced = hle_fg_start_reduced(g_hvk.props.vendorID, g_hvk.props.deviceName, f->w, f->h);
        g_fg.budget.slow_samples = g_fg.budget.good_samples = 0;
        g_fg.width = f->w;
        g_fg.height = f->h;
        g_fg.have_history = false;
        g_fg.engine = create_framegen(f, g_fg.tried_reduced);
        if (!g_fg.engine && g_fg.tried_reduced) {
            /* Some drivers may support the original path but lack linear blit. */
            g_fg.engine = create_framegen(f, false);
        }
    } else if (g_fg.engine && !g_fg.tried_reduced && hle_fg_reduce(&g_fg.budget, f->w, f->h)) {
        /* Retire all users before swapping the engine. A failed trial must
         * leave the original engine usable and avoid a retry every frame. */
        if (wait_value(g_ps.submitted, 1000000000ull) != VK_SUCCESS) return VK_NULL_HANDLE;
        collect_framegen();
        g_fg.tried_reduced = true;
        HleFrameGen *reduced = create_framegen(f, true);
        if (reduced) {
            hle_fg_destroy(g_fg.engine);
            g_fg.engine = reduced;
            g_fg.have_history = false;
            g_fg.budget.gpu_ns = 0;
        }
    }
    if (!g_fg.engine) {
        framegen_state(HLE_FG_UNAVAILABLE);
        return VK_NULL_HANDLE;
    }

    const bool interpolate = g_fg.have_history &&
        hle_fg_allow_midpoint(&g_fg.budget, &g_fg.slow, g_fg.previous_mid, g_fg.previous_cut);
    VkImageView midpoint = hle_fg_record(g_fg.engine, cmd, g_ps.cur, f->img, f->view, interpolate);
    g_fg.previous_mid = midpoint != VK_NULL_HANDLE;
    framegen_state(midpoint ? HLE_FG_ACTIVE : HLE_FG_WARMING_UP);
    g_fg.have_history = true;
    g_fg.synthetic = g_fg.show_real = midpoint != VK_NULL_HANDLE;
    return midpoint;
}
#endif

void hle_present_end(float sx, float sy, bool fxaa, int upscale, bool average, uint64_t key,
                     bool loupe, float pan_x, float pan_y, uint64_t desired_ns)
{
    g_ps.shown = false;
    const int shader = hle_present_shader_mode();
    const unsigned effect = shader == POST_VHS ? P_VHS : shader == POST_NTSC ? P_NTSC :
                            shader == POST_TEMPORAL ? P_TEMPORAL : P_CRT;
    PsFrame *f = &g_ps.fr[g_ps.cur];
    const uint32_t ww = g_ps.wsize.width, wh = g_ps.wsize.height, iw = g_ps.ext.width, ih = g_ps.ext.height;
    const bool slang_ready = hle_slang_prepare(&T);
    const float full_vw = sx * g_zoom * (float)ww / (g_uv[2] - g_uv[0]);
    const float full_vh = sy * g_zoom * (float)wh / (g_uv[3] - g_uv[1]);
    uint8_t rgb[3][256];
    bool identity;
    if (hle_disp_gamma(rgb, &identity, &g_ps.ramp_gen)) {
        for (unsigned i = 0; i < 256; i++) {
            for (unsigned c = 0; c < 3; c++) {
                g_ps.ramp[c][i] = identity ? (uint8_t)i : rgb[c][i];
            }
        }
        for (unsigned i = 0; i < PS_FRAMES; i++) {
            g_ps.fr[i].ramp_stale = true;  /* a new ramp shows now, with no new frame */
        }
    }
    if (f->ramp_stale) {
        memcpy(g_ps.ubo_map + (size_t)g_ps.cur * PS_RAMP, g_ps.ramp, 768);
        f->ramp_stale = false;
    }
    T.vkResetCommandPool(g_hvk.dev, f->pool, 0);
    VkCommandBuffer cb = f->cb;
    VkCommandBufferBeginInfo bi = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
                                    .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT };
    T.vkBeginCommandBuffer(cb, &bi);
    VkImageView src = g_ps.have ? g_ps.f.view : VK_NULL_HANDLE;
    VkImageView slang_view = VK_NULL_HANDLE;
    uint32_t source_w = g_ps.f.w, source_h = g_ps.f.h;
    if (g_ps.have && slang_ready && full_vw > 0 && full_vh > 0 && full_vw <= 16384 && full_vh <= 16384) {
        const uint32_t slang_w = (uint32_t)(full_vw + .5f), slang_h = (uint32_t)(full_vh + .5f);
        slang_view = hle_slang_frame(&T, cb, g_ps.f.img, g_ps.f.w, g_ps.f.h,
                                    slang_w, slang_h, g_ps.serial);
        if (slang_view) {
            src = slang_view;
            source_w = slang_w;
            source_h = slang_h;
        }
    }
#ifdef HAKUX_FRAME_GENERATION_QA
    VkImageView midpoint = framegen_source(cb, key,
        !fxaa && !shader && !slang_view && !loupe && upscale != HLE_UPSCALE_FSR, desired_ns);
    if (midpoint) src = midpoint;
#endif
    const bool use_builtin_shader = shader && (!slang_view || shader == POST_VHS);
    bool fxaa_done = false;
    /* The frame's writes need no barrier here: each writer of a display
     * image (the swap's blit, the gamma pass, the overlay) ends with one
     * into SHADER_READ_ONLY over all later commands of the queue, ours too
     * (a second queue: the CPU saw the frame complete before it was
     * presented). A barrier of our own drained the GPU at every refresh; a
     * wait on the render timeline at the frame's value sent the submit down
     * a slow path on Qualcomm's driver (Halo 2 at 30 fps, Adreno 830). */
    if (g_ps.have && !slang_view) {
        if (fxaa && g_ps.pipe[P_FXAA] && fxaa_target(g_ps.f.w, g_ps.f.h)) {
            if (g_ps.fx_serial != g_ps.serial) {
                barrier(cb, g_ps.fx_img, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                        VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, 0,
                        VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT);
                rendering(cb, g_ps.fx_view, g_ps.f.w, g_ps.f.h, false);
                static const float whole[24] = { -1.0f, -1.0f, 1.0f, 1.0f, 0, 0, 0, 0, 1.0f, 0, 0, 1.0f,
                                                  1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 0, 0, 0, 0, 0, 1.0f, 1.0f };
                quad(cb, f, 1, g_ps.pipe[P_FXAA], g_ps.f.view, whole, g_ps.f.w, g_ps.f.h);
                T.vkCmdEndRendering(cb);
                barrier(cb, g_ps.fx_img, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                        VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT, VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                        VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
                g_ps.fx_serial = g_ps.serial;
            }
            src = g_ps.fx_view;
            fxaa_done = true;
        }
    }
    const bool down = g_ps.have && (g_ps.f.w > full_vw * 1.01f || g_ps.f.h > full_vh * 1.01f);
    bool fsr = g_ps.have && !slang_view && !shader && !down && upscale == HLE_UPSCALE_FSR &&
        (g_ps.f.w < full_vw * .99f || g_ps.f.h < full_vh * .99f) &&
        g_ps.pipe[P_EASU] && g_ps.pipe[P_RCAS] &&
        full_vw > 0 && full_vh > 0 && full_vw <= 16384 && full_vh <= 16384 &&
        fsr_target((uint32_t)(full_vw + .5f), (uint32_t)(full_vh + .5f));
    if (fsr) {
        if (g_ps.up_serial != g_ps.serial || g_ps.up_fxaa != fxaa_done) {
            barrier(cb, g_ps.up_img, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, 0,
                    VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT);
            rendering(cb, g_ps.up_view, g_ps.up_w, g_ps.up_h, false);
            const float whole[24] = {-1,-1,1,1, (float)g_ps.f.w,(float)g_ps.f.h,
                (float)g_ps.up_w,(float)g_ps.up_h, 1,0,0,1, 1,1,1,1,1,0,0,0, 0,0,1,1};
            quad(cb, f, 2, g_ps.pipe[P_EASU], src, whole, g_ps.up_w, g_ps.up_h);
            T.vkCmdEndRendering(cb);
            barrier(cb, g_ps.up_img, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                    VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT, VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                    VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
            g_ps.up_serial = g_ps.serial; g_ps.up_fxaa = fxaa_done;
        }
        src = g_ps.up_view;
    }
    VkImage dst = g_ps.img[g_ps.idx];
    barrier(cb, dst, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
            VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT, 0, VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
            VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT);
    rendering(cb, g_ps.view[g_ps.idx], iw, ih, true);
    if (g_ps.have) {
        /* the frame's pixels per window pixel: over 1 (either axis) averaged
         * down, under 1 scaled up as chosen */
        sx *= g_zoom; sy *= g_zoom;
        const float vw = sx * (float)ww, vh = sy * (float)wh;
        unsigned p = P_BILINEAR;
        float pc[24] = { -sx + g_shift_x, -sy + g_shift_y, sx + g_shift_x, sy + g_shift_y,
                         0.0f, 0.0f, 0.0f, 0.0f, g_ps.rot[0], g_ps.rot[1], g_ps.rot[2], g_ps.rot[3],
                         g_picture[0], g_picture[1], g_picture[2], g_picture[3], g_picture[4], 0, 0, 0,
                         g_uv[0], g_uv[1], g_uv[2], g_uv[3] };
        if (loupe) {
            loupe_axis(&pc[0], &pc[2], &pc[20], &pc[22], pan_x);
            loupe_axis(&pc[1], &pc[3], &pc[21], &pc[23], pan_y);
        }
        publish_game_quad(pc, pc + 20);
        const float rx = (float)g_ps.f.w * (g_uv[2] - g_uv[0]) / vw * (loupe ? 0.5f : 1.0f);
        const float ry = (float)g_ps.f.h * (g_uv[3] - g_uv[1]) / vh * (loupe ? 0.5f : 1.0f);
        if ((rx > 1.01f || ry > 1.01f) && average && g_ps.pipe[P_AREA]) {
            p = P_AREA;
            pc[4] = rx;
            pc[5] = ry;
        } else if (fsr) {
            p = P_RCAS;
            pc[4] = 0.5f * g_picture[4];
        } else if ((rx < 0.99f || ry < 0.99f) && upscale == HLE_UPSCALE_SGSR && g_picture[4] > 0.0f && g_ps.pipe[P_SGSR]) {
            p = P_SGSR;
            pc[4] = 1.0f / (float)g_ps.f.w;
            pc[5] = 1.0f / (float)g_ps.f.h;
            pc[6] = (float)g_ps.f.w;
            pc[7] = (float)g_ps.f.h;
        }
        if (use_builtin_shader && g_ps.pipe[effect]) {
            p = effect;
            shader_controls(f, shader, vw, vh, source_w, source_h, slang_view != VK_NULL_HANDLE);
        } else if (slang_view) {
            p = P_BILINEAR;
        }
        quad(cb, f, 0, g_ps.pipe[p], src, pc, iw, ih);
        log_path(p, fxaa_done, (uint32_t)(vw + 0.5f), (uint32_t)(vh + 0.5f));
    }
    T.vkCmdEndRendering(cb);
    barrier(cb, dst, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
            VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT,
            VK_PIPELINE_STAGE_2_NONE, 0);
    T.vkEndCommandBuffer(cb);

    /* The present waits for the pass on the GPU: Turnip's hands the
     * compositor a fence over it (Mesa's vk_android.c: a submit and a sync
     * file), and the window's thread goes on to the next refresh. Waiting
     * for the pass here, behind the game's frames on the one queue, held
     * the thread past refreshes whenever the GPU was busy, and the next
     * front frame was replaced before it was picked up ("UI missed").
     * HLE_QUIRK_PRESENT_CPU_WAIT: the image is presented once it's drawn,
     * with nothing left to wait for. Presenting with a semaphore to wait on
     * made Android's present ask Qualcomm's driver for a fence over it,
     * which waited (3-6 ms a refresh) with the queue's lock held, the render
     * thread's submits waiting on it; Halo 2 lost 2% of its frames to GL's
     * presenter. The wait is ours there, unlocked. */
    bool cpu_wait = !g_hvk.caps.timeline || hle_quirk(HLE_QUIRK_PRESENT_CPU_WAIT);
#ifdef HAKUX_FRAME_GENERATION_QA
    /* WSI waits on the per-image semaphore. Keep the driver's original
     * path while warming up or bypassing generation, including 60 Hz. */
    const bool capable = g_ps.have &&
        hle_fg_async_capable(g_hvk.caps.timeline, cpu_wait, g_hvk.props.vendorID,
                             g_hvk.props.deviceName, g_ps.f.w, g_ps.f.h);
    const bool fg_async = g_fg.synthetic && capable;
    const bool plain = !fxaa && !shader && !slang_view && !loupe && upscale == HLE_UPSCALE_BILINEAR;
    const bool async_real = !g_fg.synthetic &&
        hle_fg_async_original(capable, plain, g_fg.enabled, g_fg.have_history);
    if (fg_async || async_real) {
        cpu_wait = false;
    }
#endif
    const uint64_t value = g_ps.submitted + 1;
    VkSemaphoreSubmitInfo wait = { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_SUBMIT_INFO, .semaphore = f->acquired,
                                   .stageMask = VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT };
    VkSemaphoreSubmitInfo sig[2] = {
        { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_SUBMIT_INFO, .semaphore = g_ps.tl, .value = value,
          .stageMask = VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT },
        { .sType = VK_STRUCTURE_TYPE_SEMAPHORE_SUBMIT_INFO, .semaphore = g_ps.drawn[g_ps.idx],
          .stageMask = VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT } };
    VkCommandBufferSubmitInfo cbi = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_SUBMIT_INFO, .commandBuffer = cb };
    VkSubmitInfo2 si = { .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO_2, .waitSemaphoreInfoCount = 1,
                         .pWaitSemaphoreInfos = &wait, .commandBufferInfoCount = 1,
                         .pCommandBufferInfos = &cbi,
                         .signalSemaphoreInfoCount = (g_hvk.caps.timeline ? 1 : 0) + (cpu_wait ? 0 : 1),
                         .pSignalSemaphoreInfos = sig + (g_hvk.caps.timeline ? 0 : 1) };
    VkResult r = VK_SUCCESS;
    if (!g_hvk.caps.timeline) {
        r = T.vkResetFences(g_hvk.dev, 1, &f->done); /* begin waited before reusing this frame */
    }
    if (r == VK_SUCCESS) {
        hle_vk_queue_lock();
        const int64_t ts0 = hle_now_ns();
        r = hle_vk_lost() ? VK_ERROR_DEVICE_LOST :
            T.vkQueueSubmit2(g_hvk.queue, 1, &si, g_hvk.caps.timeline ? VK_NULL_HANDLE : f->done);
        g_submit_ns += hle_now_ns() - ts0;
        hle_vk_queue_unlock();
    }
    if (r == VK_SUCCESS) {
        g_ps.submitted = value;
        f->value = value;
#ifdef HAKUX_FRAME_GENERATION_QA
        if (g_fg.synthetic) {
            f->fg_token = ++g_fg.next_token;
            f->fg_async = fg_async;
        }
#endif
    } else {
        hle_frames_failure(presented_id(), HLE_FRAME_SUBMIT);
        hle_vk_check(r, "vkQueueSubmit2 (present)");
        g_ps.failed = true;            /* no submit consumed this frame's acquire semaphore */
    }
    if (g_ps.using) {
        g_ps.using = false;
        hle_disp_use_end();
    }
    if (r == VK_SUCCESS) {
        const bool fallback = use_builtin_shader && !g_ps.pipe[effect];
        if (cpu_wait) {
            g_ps.pending = (HlePendingPresent){value, key, g_shader_applied_gen, fallback, desired_ns};
            hle_present_flush_pending();
        } else {
            present_submitted(false, key, g_shader_applied_gen, fallback, desired_ns);
        }
    }
    static int64_t s_t0;
    const int64_t now = hle_now_ns();
    if (!s_t0) {
        s_t0 = now;
    } else if (now - s_t0 >= 10000000000ll) {
        const double s = (now - s_t0) / 1e9;
        hle_log("hakuX-hle-back", "present: the queue's lock waited for %.1f ms/s; the presenter's submits "
                "held it %.1f ms/s, its presents %.1f; it waited %.1f ms/s for its passes (%s), %.1f for images",
                hle_vk_queue_wait_ns() / 1e6 / s, g_submit_ns / 1e6 / s, g_present_ns / 1e6 / s,
                g_wait_ns / 1e6 / s,
                hle_quirk(HLE_QUIRK_PRESENT_CPU_WAIT) ? "host wait by default" : "the present waits on the GPU",
                g_acquire_ns / 1e6 / s);
        g_submit_ns = g_present_ns = g_wait_ns = g_acquire_ns = 0;
        s_t0 = now;
    }
}
