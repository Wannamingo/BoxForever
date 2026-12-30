/*
 * hakuX HLE GPU — push-buffer mode's drawing (pbdraw.h).
 */
#include "hw/xbox/hle/base.h"
#include "hw/xbox/hle/host.h"
#include "hw/xbox/hle/pb/scanout_timing.h"
#include "hw/xbox/hle/pb/tex_view.h"
#include "hw/xbox/hle/pb/surface_clip.h"
#include "hw/xbox/hle/pb/vertex_repack.h"
#include "hw/xbox/hle/pb/writeback_policy.h"
#include "hw/xbox/hle/hle.h"
#include "hw/xbox/hle/pb/kelvin.h"
#include "hw/xbox/hle/front/cmd.h"
#include "hw/xbox/hle/front/fe.h"
#include "hw/xbox/hle/pb/pbdraw.h"
#include "hw/xbox/hle/hitch.h"
#include "hw/xbox/hle/pb/pbmode.h"
#include "hw/xbox/hle/pb/pbstate.h"
#include "hw/xbox/hle/vk/back.h"
#include "hw/xbox/hle/vk/display.h"
#include "hw/xbox/hle/vk/frame_metrics.h"
#include "hw/xbox/hle/vk/frame_trace.h"
#include "hw/xbox/hle/vk/guest_ram.h"
#include "hw/xbox/hle/pb/pbres.h"
#include "hw/xbox/hle/tex/xdk.h"
#include "hw/xbox/hle/tex/xdk_res.h"
#include "hw/xbox/hle/tex/xg_swizzle.h"
#include "hw/xbox/hle/mem/barrier.h"
#include "hw/xbox/hle/prop.h"
#include "hw/xbox/hle/front/arena.h"
#include "hw/xbox/hle/mem/guestmem.h"
#include "hw/xbox/hle/shader/ffhw.h"
#include "hw/xbox/hle/shader/vsh.h"

#include "subprojects/nv2a_vsh_cpu/src/nv2a_vsh_emulator.h"

#define XXH_INLINE_ALL
#include "xxhash.h"                     /* span_hash */

/* Kelvin methods read here */
#define NV097_SET_SURFACE_CLIP_HORIZONTAL 0x0200u   /* x 15:0, width 31:16 */
#define NV097_SET_SURFACE_CLIP_VERTICAL   0x0204u
#define NV097_SET_SURFACE_FORMAT          0x0208u   /* colour 3:0, zeta 7:4, type 11:8, log2 w/h */
#define NV097_SET_SURFACE_PITCH           0x020Cu   /* colour 15:0, zeta 31:16 */
#define NV097_SET_SURFACE_COLOR_OFFSET    0x0210u
#define NV097_SET_SURFACE_ZETA_OFFSET     0x0214u
#define NV097_SET_CONTROL0                0x0290u   /* bit 12: float depth */
#define NV097_SET_WINDOW_CLIP_TYPE        0x02B4u   /* 0 inclusive, 1 exclusive */
#define NV097_SET_WINDOW_CLIP_HORIZONTAL  0x02C0u   /* 8 of them: x min 11:0, max 27:16 */
#define NV097_SET_WINDOW_CLIP_VERTICAL    0x02E0u   /* 8 of them: y min 11:0, max 27:16 */
#define NV097_FLIP_INCREMENT_WRITE        0x012Cu
#define NV_PCRTC_START                    0x00600800u
#define NV097_SET_ZPASS_PIXEL_COUNT_ENABLE 0x17CCu  /* 1: a visibility test counts */
#define NV097_SET_ZSTENCIL_CLEAR_VALUE    0x1D8Cu
#define NV097_SET_COLOR_CLEAR_VALUE       0x1D90u
#define NV097_CLEAR_SURFACE               0x1D94u   /* D3DCLEAR flags */
#define NV097_SET_CLEAR_RECT_HORIZONTAL   0x1D98u   /* x1 15:0, x2 31:16 (inclusive) */
#define NV097_SET_CLEAR_RECT_VERTICAL     0x1D9Cu
#define NV097_SET_VIEWPORT_OFFSET         0x0A20u   /* .. 0x0A2C: constant 59 */
#define NV097_SET_VIEWPORT_SCALE          0x0AF0u   /* .. 0x0AFC: constant 58 */
#define NV097_SET_TRANSFORM_PROGRAM       0x0B00u   /* .. 0x0B7C */
#define NV097_SET_TRANSFORM_CONSTANT      0x0B80u   /* .. 0x0BFC */
#define NV097_SET_VERTEX_DATA_ARRAY_OFFSET 0x1720u  /* 16 of them */
#define NV097_SET_VERTEX_DATA_ARRAY_FORMAT 0x1760u  /* type 3:0, size 7:4, stride 31:8 */
#define NV097_SET_BEGIN_END               0x17FCu
#define NV097_ARRAY_ELEMENT16             0x1800u
#define NV097_ARRAY_ELEMENT32             0x1808u
#define NV097_DRAW_ARRAYS                 0x1810u   /* start 23:0, count - 1 31:24 */
#define NV097_INLINE_ARRAY                0x1818u
#define NV097_SET_TRANSFORM_DATA          0x1E80u   /* .. 0x1E8C: a state program's v0 */
#define NV097_LAUNCH_TRANSFORM_PROGRAM    0x1E90u   /* runs the state program at the slot */
#define NV097_SET_TRANSFORM_EXECUTION_MODE 0x1E94u  /* mode 1:0: 0 fixed, 2 program */
#define NV097_SET_TRANSFORM_PROGRAM_LOAD  0x1E9Cu
#define NV097_SET_TRANSFORM_PROGRAM_START 0x1EA0u
#define NV097_SET_TRANSFORM_CONSTANT_LOAD 0x1EA4u
#define NV097_SET_TEXTURE_OFFSET          0x1B00u   /* stage s at + 64 s */
#define NV097_SET_TEXTURE_FORMAT          0x1B04u   /* a D3D header's Format */
#define NV097_SET_TEXTURE_CONTROL0        0x1B0Cu   /* bit 30: enable */
#define NV097_SET_TEXTURE_CONTROL1        0x1B10u   /* linear pitch 31:16 */
#define NV097_SET_TEXTURE_IMAGE_RECT      0x1B1Cu   /* linear width 31:16, height 15:0 */
#define NV097_SET_TEXTURE_PALETTE         0x1B20u   /* offset 31:6 | length 3:2 (256 >> n) */

#define NV097_SET_VERTEX3F                0x1500u   /* x y z: the third word emits */
#define NV097_SET_VERTEX4F                0x1518u   /* x y z w: the fourth word emits */
#define NV097_SET_VERTEX_DATA2F_M         0x1880u   /* attribute a at + 8 a */
#define NV097_SET_VERTEX_DATA2S           0x1900u   /* ... + 4 a: two shorts */
#define NV097_SET_VERTEX_DATA4UB          0x1940u   /* ... + 4 a: four bytes, unit range */
#define NV097_SET_VERTEX_DATA4S_M         0x1980u   /* ... + 8 a: four shorts */
#define NV097_SET_VERTEX_DATA4F_M         0x1A00u   /* ... + 16 a */

/* SET_BEGIN_END's primitives Vulkan has no topology for (converted to
 * indices: hle_draw_prim_indices) */
#define NV2A_PRIM_LINE_LOOP 3u
#define NV2A_PRIM_QUADS     8u

#define VPSCL 58                            /* the viewport's constant slots */
#define VPOFF 59
#define MAX_INDICES (1u << 20)
#define ATTRS 16
#define MAX_IMM 65535u                      /* immediate vertices a draw (16-bit indices) */
#define MAX_INLINE (1u << 20)               /* inline-array words a draw */
#define MAX_SENT 4096
#define SENT_SLOTS (2 * MAX_SENT)

#define MAX_OBJS 128
#define MAX_ZREADS 8
#define TEX_SLOTS 2048u                     /* the texture table (open addressing) */
#define TEX_MAX 1536u                       /* ... this full: the least recently used go (tex_evict) */

typedef struct PbObj {
    uint32_t id;
    HleSurfDesc d;
    uint64_t bound;                     /* when last bound as a target (g_pd.binds) */
    bool cube;                          /* a cube texture's image, its faces' targets views */
    uint64_t cube_used_swap;             /* when the parent was last sampled or a face bound */
    bool tex_view;                      /* exact-size sampling copy, not a guest-memory writer */
    uint32_t view_src;
    uint64_t view_seq;
    uint64_t view_draw;                  /* protects views already selected by the current draw */
    uint64_t written;                   /* g_pd.wseq at its last draw, clear or copy */
    uint32_t written_rows;              /* highest row actually written, not linear_size's guessed height */
    uint64_t edge_hash[2];              /* its bytes on its first and last page (rt_cpu_sync) */
    bool cpu_used;                      /* write back while the CPU still uses its memory */
    uint64_t cpu_frame;                 /* when we last saw a guest write into it */
    uint64_t mem_seq;                   /* g_pd.wseq when a texture took its memory as the
                                           title's data: superseded while written <= it */
    uint64_t bind_hash;                 /* swizzled: its memory sampled at its last bind
                                           (mem_sample_hash; the GPU's draws don't land there) */
} PbObj;

/* A texture the stage registers described: the back end's image of it,
 * defined again when its memory was written (checked once a frame) or its
 * palette changed. */
typedef struct PbTex {
    uint32_t key[4];                    /* offset, format, size, palette or pitch; id 0: free */
    uint32_t id;
    uint32_t pa, bytes;                 /* the memory its texels came from */
    uint32_t pal_hash;
    uint64_t checked;                   /* the epoch it was last checked at */
    uint64_t edge_hash[2];              /* its bytes on its first and last pages, at definition */
    HleMemWriteStamp writes;
    bool ok;                            /* defined (else it can't be: not again) */
} PbTex;

static struct {
    bool on, device;
    uint32_t disp_w, disp_h;            /* the device's display (guest pixels) */
    uint32_t r[0x2000 / 4];             /* the methods read here, as last written */
    bool rt_dirty;
    uint32_t rt, ds;                    /* the bound targets' object ids */
    uint32_t rt_w, rt_h;                /* the targets' physical size */
    uint32_t aa_x, aa_y;                /* their antialiasing scale (1, 2) */
    uint32_t frame_rt, frame_aa_x, frame_aa_y;  /* the last colour target bound that
                                                   covers the display, its antialiasing
                                                   (swap) */
    uint32_t shown_ax, shown_ay;        /* the antialiasing of the frame shown (shown_id) */
    PbObj objs[MAX_OBJS];
    unsigned nobjs;
    uint32_t made;                      /* the object last made (evict_slot) */
    uint64_t binds;                     /* targets bound (PbObj.bound's clock) */
    /* colour textures over a depth buffer's memory: their images, converted
     * from the depth image (HLE_OP_ZREAD) at each use, or the CPU's bytes
     * when it wrote the memory since (zread) */
    struct {
        uint32_t id, src, pa, w, h, pitch, xfmt;
        uint64_t edge_hash[2];          /* the memory's bytes on its first and last page */
    } zr[MAX_ZREADS];
    uint64_t zr_uploads;                /* CPU-written zread memory uploaded (debug) */
    unsigned nzr;
    uint32_t next_id;
    uint64_t clears, swaps;             /* swaps: FLIP_INCREMENT_WRITE's */
    uint64_t recent_swaps[3], swap_times[3];
    unsigned swap_cursor, throttle_count;
    bool pace_backlog;
    uint64_t copied_bytes, packed_bytes, reused_bytes;
    struct { uint64_t value; uint32_t from, len, off; const uint8_t *bytes; } previous;
    uint32_t swap_ids;                  /* every swap's id (those and PCRTC_START's) */
    uint64_t swaps_seen;                /* swaps at the last PCRTC_START */
    uint64_t pcrtc_presents;
    uint64_t epoch;                     /* a frame or 4 ms of draws: textures are checked
                                           for CPU writes once an epoch */
    uint64_t rt_uploads;                /* render targets the CPU wrote (rt_cpu_sync) */
    uint64_t writebacks;                /* small targets copied back to memory */
    uint32_t shown_id;                  /* the object last presented */
    int64_t shown_ns;                   /* ... when (atomic: hle_pbd_scan_due) */
    int64_t last_swap_ns;               /* decoder start or last flip command */
    uint64_t scan_presents;             /* frames on screen the CPU changed, shown again */
    uint64_t shown_written;             /* ... its written then */
    uint64_t wseq;                      /* draws, clears and copies into objects */
    PbObj *rt_obj;                      /* the bound colour target's */
    bool rt_fresh;                      /* no clear or draw into it since its bind, the last
                                           swap or the last pass (rt_first_write) */
    PbObj *ds_obj;                      /* the bound depth target's (ds_written) */
    uint64_t display_repeats;           /* PCRTC_START writes of an unchanged shown object */
    bool overlay_on;
    uint64_t overlays;
    int64_t kick_ns;                    /* the last submit boundary */
    unsigned kick_draws;
    bool vis_open;                      /* a visibility test counts (ZPASS enabled) */
    bool vis_unsent;                    /* reports ended since the last submit boundary */
    uint64_t vis_tests, vis_kicks;
    /* frames swapped, waiting for their flip: decode thread in, vblank out
     * (pend_flipped: one whose flip came before it, hle_pb_flipped) */
    uint32_t pend[8];
    bool pend_flipped[8];
    uint32_t pend_head, pend_tail;
    /* D3D's immediate flip (its trap's handler, before the frame's
     * FLIP_INCREMENT_WRITE): ahead_pa, the bound target's memory while it
     * has a frame drawn since the last swap (set at each trap, atomic);
     * flipped_pa, a flip there: the swap that comes is one flipped */
    uint32_t ahead_pa, flipped_pa;
    /* Recent PCRTC start addresses written by the guest's flip handler.
     * The guest thread records them and the decoder uses them at swap. */
    uint32_t scanout_pa[4];
    unsigned next_scanout_pa;
    uint64_t swap_wseq;                 /* wseq at the last swap */
    uint64_t flipped_presents;
    uint64_t shown;
    int64_t flipped_ns;                 /* the last flip (hle_now_ns) */
    /* the transform unit: program memory and constants, their load points */
    uint32_t pmem[HLE_VSH_MAX_SLOTS][4];
    uint32_t pload, cload;
    uint32_t consts[HLE_VSH_CONSTANTS][4];
    uint32_t xdata[4];                  /* SET_TRANSFORM_DATA: the next state program's v0 */
    /* the last program draw's constant block (constants and current
     * attributes), reused while neither changed and the submission it was
     * tagged for is still the one being gathered */
    uint64_t cgen;                      /* bumped as consts or cur change */
    uint64_t ffgen;                     /* bumped as a register ff_consts reads changes */
    uint64_t blk_gen, blk_ffgen, blk_value;
    uint32_t blk_off;
    bool blk_ok, blk_ff;
    uint64_t blk_reused;
    uint64_t vb_place, vb_copied;       /* vertex ranges read in place, copied */
    uint64_t seq_draws;                 /* DRAW_ARRAYS of one run in order, drawn without indices */
    uint64_t bnd_kicks;                 /* submissions closed for a barrier's waiter */
    uint64_t sent[SENT_SLOTS];              /* program hashes the back end has (a set; 0 free) */
    unsigned nsent;
    uint32_t pgen;                          /* bumped by program memory writes */
    /* the draw being gathered: indices, immediate vertices (each the 16
     * attributes' current values as its position's last word came), or an
     * inline array's words */
    bool in_draw;
    uint32_t prim;
    uint32_t dm[12];                    /* debug: the draw's first methods (method << 16 | value) */
    unsigned ndm;
    float cur[ATTRS][4];
    float *imm;
    uint32_t nimm;
    uint32_t *inl;
    uint32_t ninl;
    uint32_t *idx;
    uint32_t nidx, cap;
    uint16_t *idx16;
    HleCmdState st;
    bool st_sent;
    uint32_t st_gen;                    /* hle_kelvin_state_gen of st */
    uint32_t vp_key[2];
    uint32_t wc_key[17];                /* the window clip the viewport was sent with */
    uint64_t draws, ff, skipped;
    PbTex *tex;                         /* TEX_SLOTS */
    unsigned ntex;
    uint64_t tex_defs, tex_flushes;
} g_pd;

#define R(m) (g_pd.r[(m) >> 2])

/* debug.hakux.pbdraws: draws still to log (drawlog), clears with them */
static int g_dlog_left;

/* The decode thread's waits, for the log line (hle_pbd_phase) */
static volatile int g_phase;            /* 0 none, 1 arena space, 2 ring space */

static uint32_t arena(uint32_t len, uint8_t **ptr)
{
    g_phase = 1;
    uint32_t off = hle_draw_arena_alloc(len, ptr);
    g_phase = 0;
    return off;
}

/* A draw's 16-bit indices: the index buffer is bound at the arena's start
 * (firstIndex), so 16 bytes apart will do where 256 wasted ~120 bytes a
 * draw, and back-to-back draws' indices end up contiguous more often (the
 * back end's strip batching). Vertex copies stay 256 apart: their binding
 * offsets then match from draw to draw, which that batching needs. */
static uint32_t arena_idx(uint32_t len, uint8_t **ptr)
{
    g_phase = 1;
    uint32_t off = hle_draw_arena_alloc16(len, ptr);
    g_phase = 0;
    return off;
}

static void *begin(uint16_t op, uint32_t len)
{
    g_phase = 2;
    void *p = hle_fe_begin(op, len);
    g_phase = 0;
    return p;
}

const char *hle_pbd_phase(void)
{
    return g_phase == 1 ? "arena" : g_phase == 2 ? "ring" : NULL;
}

static void vsh_forget(void);

/* The method words ff_consts reads, a bit each (method >> 2): a change to
 * one bumps ffgen, and a fixed-function draw reuses the last block while
 * none moved (emit). */
static uint64_t g_ff_regs[0x2000 / 4 / 64];

static void ff_regs_init(void)
{
    static const uint32_t ranges[][2] = {   /* [first, end) */
        { 0x03A8, 0x03B8 },     /* emission, scene ambient's alpha */
        { 0x043C, 0x0440 },     /* point size */
        { 0x0480, 0x07C0 },     /* modelview, inverse, composite, texture matrices */
        { 0x0840, 0x0940 },     /* texgen planes */
        { 0x09D0, 0x0A60 },     /* fog plane, specular, ambient, viewport offset, point, eye */
        { 0x1000, 0x1400 },     /* lights */
        { 0x1E28, 0x1E40 },     /* back specular */
    };
    memset(g_ff_regs, 0, sizeof(g_ff_regs));
    for (unsigned i = 0; i < ARRAY_SIZE(ranges); i++) {
        for (uint32_t m = ranges[i][0]; m < ranges[i][1]; m += 4) {
            g_ff_regs[m >> 8] |= 1ull << ((m >> 2) & 63);
        }
    }
}

bool hle_pbd_start(void)
{
    hle_frames_new_epoch();
    memset(&g_pd, 0, sizeof(g_pd));
    __atomic_store_n(&g_pd.last_swap_ns, hle_now_ns(), __ATOMIC_RELAXED);
#ifdef __ANDROID__
    char pace[PROP_VALUE_MAX];
    g_pd.pace_backlog = !hle_prop_get("debug.hakux.backpressure", pace) || atoi(pace) != 0;
#endif
    ff_regs_init();
    vsh_forget();                           /* program memory starts empty */
    g_pd.next_id = 1;
    g_pd.idx = g_new(uint32_t, MAX_INDICES);
    g_pd.idx16 = g_new(uint16_t, MAX_INDICES * 3 / 2 + 8);
    g_pd.cap = MAX_INDICES;
    g_pd.tex = g_new0(PbTex, TEX_SLOTS);
    g_pd.imm = g_new(float, (size_t)MAX_IMM * ATTRS * 4);
    g_pd.inl = g_new(uint32_t, MAX_INLINE);
    for (unsigned a = 0; a < ATTRS; a++) {
        g_pd.cur[a][3] = 1.0f;
    }
    if (!hle_back_running() && hle_back_start() != 0) {
        hle_log("hakuX-hle-pb", "no back end: push-buffer mode draws nothing");
        return false;
    }
    hle_disp_present_late(true);
    g_pd.on = true;
    return true;
}

void hle_pbd_stop(void)
{
    hle_disp_present_late(false);
    hle_barrier_set_stale(0, 0, NULL);
    g_pd.on = false;
}

uint64_t hle_pbd_overlays(void)
{
    return g_pd.overlays;
}

uint64_t hle_pbd_display_repeats(void)
{
    return g_pd.display_repeats;
}

uint64_t hle_pbd_const_reuses(void)
{
    return g_pd.blk_reused;
}

uint64_t hle_pbd_writebacks(void)
{
    return g_pd.writebacks;
}

void hle_pbd_vb_counts(uint64_t *in_place, uint64_t *copied, uint64_t *bnd_kicks, uint64_t *unindexed)
{
    *in_place = g_pd.vb_place;
    *copied = g_pd.vb_copied;
    *bnd_kicks = g_pd.bnd_kicks;
    *unindexed = g_pd.seq_draws;
}

void hle_pbd_counts(uint64_t *clears, uint64_t *swaps, unsigned *objects,
                    uint64_t *rt_uploads)
{
    *rt_uploads = g_pd.rt_uploads;
    *clears = g_pd.clears;
    *swaps = g_pd.swaps + g_pd.pcrtc_presents;
    *objects = g_pd.nobjs;
}

void hle_pbd_draw_counts(uint64_t *draws, uint64_t *ff, uint64_t *skipped, uint64_t *tex_defs)
{
    *draws = g_pd.draws;
    *ff = g_pd.ff;
    *skipped = g_pd.skipped;
    *tex_defs = g_pd.tex_defs;
}

static uint32_t tile_pitch(uint32_t bytes);

#define ARCTIC_THUNDER_TITLE_ID 0x4D570002u

/* The display AvSetDisplayMode set (hle_pb_display_mode): as wide as its
 * frame buffer's rows (exactly, or in their tile pitch), and as tall as the
 * modes of that width are (640 / 720: 480 lines, 576 at 50 Hz; 1280: 720;
 * 1920: 1080). False when none was set or the pitch fits no such width;
 * *seq: the modes set so far. */
/* An SD mode's frame buffer is 480 or 576 lines, which its mode word doesn't
 * tell: bit 30 (50 Hz) marks PAL modes whose buffer is 480 lines as well,
 * the encoder scaling it (Dead or Alive 3's 0x58040415, 720 x 480). The
 * height the title draws at (cur), when it is one of them; half of it when
 * that is (a back buffer supersampled 2x down, Hunter's 640 x 960); by the
 * refresh only else. Taken as 576, DOA3's 480-line targets were made 576
 * lines (linear_size), their write-backs ran 96 lines past them into its
 * push buffer, and the FMV hung on its faults. */
static uint32_t sd_height(uint32_t cur, unsigned hz)
{
    if (cur == 480 || cur == 576) {
        return cur;
    }
    if (cur == 960 || cur == 1152) {
        return cur / 2;
    }
    return hz == 50 ? 576 : 480;
}

/* The display the video mode shows: its width by the frame buffer's pitch,
 * its height the HD modes' or (SD) sd_height of cur, the height the title
 * draws at now. */
static bool mode_size(uint32_t cur, uint32_t *w, uint32_t *h, uint32_t *seq)
{
    static const uint32_t k_w[] = { 640, 720, 1280, 1920 };
    uint32_t pitch, xfmt;
    unsigned hz;
    *seq = hle_pb_display_mode_get(&pitch, &xfmt, &hz);
    const HleFmtInfo *fi = pitch ? hle_fmt_info(xfmt) : NULL;
    const uint32_t bytes = fi && !(fi->flags & (HLE_FI_DEPTH | HLE_FI_DXT)) ? fi->bpp / 8 : 0;
    /* Arctic Thunder draws 640 pixels per row in its RGB565 scanout with
     * 1536-byte rows. Keep the guest pitch and use the active display width. */
    if (g_hle.title.xbe.title_id == ARCTIC_THUNDER_TITLE_ID && xfmt == HLE_XFMT_LIN_R5G6B5 && pitch == 1536) {
        *w = 640;
        *h = sd_height(cur, hz);
        return true;
    }
    /* Kung Fu Chaos halves the SD pitch passed to AvSetDisplayMode when it
     * switches to gameplay. The displayed color target still has 640 pixels
     * per row, but uses only half the SD mode's lines. */
    if (g_hle.title.xbe.title_id == 0x4D530031u && bytes && pitch == 320 * bytes) {
        *w = 640;
        *h = cur == 240 || cur == 288 ? cur : sd_height(cur, hz) / 2;
        return true;
    }
    for (unsigned i = 0; bytes && i < ARRAY_SIZE(k_w); i++) {
        if (k_w[i] * bytes == pitch || tile_pitch(k_w[i] * bytes) == pitch) {
            *w = k_w[i];
            *h = k_w[i] == 1920 ? 1080 : k_w[i] == 1280 ? 720 : sd_height(cur, hz);
            return true;
        }
    }
    return false;
}

/* Double the half-height scanout into the normal SD display image so
 * automatic aspect ratio and the present filters still see SD geometry. */
static uint32_t display_output_height(uint32_t w, uint32_t h, bool moded)
{
    return moded && w == 640 && (h == 240 || h == 288) ? 2 * h : h;
}

static uint32_t g_mode_seen;            /* the video modes set the display followed */
static bool g_disp_moded;               /* the display is the video mode's size (not a guess) */
/* A savestate's display (hle_pbd_state_set), for the device of the run that
 * loads it: a load starts the core again, and the title doesn't set its
 * video mode again. */
static struct {
    uint32_t w, h;
    bool moded;
} g_saved_disp;
static bool g_restored_display;         /* a savestate loaded: the display set at its first swap */

/* The device, at the first render target: the display is that target's
 * size, or the video mode's (mode_sync). */
static void device(uint32_t w, uint32_t h)
{
    if (g_pd.device) {
        return;
    }
    uint32_t mw, mh;
    /* a mode set since a load: its lines as the state's display had them,
     * not guessed from a target bound midway (sd_height) */
    g_disp_moded = mode_size(g_saved_disp.h ? g_saved_disp.h : h, &mw, &mh, &g_mode_seen);
    if (g_disp_moded) {
        w = mw;
        h = mh;
    } else if (g_saved_disp.w && g_saved_disp.h) {
        w = g_saved_disp.w;
        h = g_saved_disp.h;
        g_disp_moded = g_saved_disp.moded;
    }
    if (g_saved_disp.w && g_saved_disp.h) {
        g_restored_display = false;         /* sized by the mode or the state, not a guess */
    }
    g_saved_disp.w = g_saved_disp.h = 0;
    HleCmdDevice *c = begin(HLE_OP_DEVICE_CREATE, sizeof(*c));
    c->disp_w = w;
    c->disp_h = display_output_height(w, h, g_disp_moded);
    c->present_id = 0;
    c->nsurf = 0;
    hle_fe_commit();
    g_pd.device = true;
    g_pd.disp_w = w;
    g_pd.disp_h = h;
    hle_log("hakuX-hle-pb", "device %ux%u", w, h);
}

/* A linear target's size (w x h in, physical): the surface clip bounds only
 * what the passes draw, and titles move it pass by pass (Riddick scissors
 * each light with it). The surface is as wide as its pitch, and a surface
 * as wide as the display (scaled by the antialiasing) as tall as it. Sized
 * by the clip, each clip made another object over the same memory: every
 * one began empty, and Riddick's gameplay drew black, at a few frames a
 * second, one draw per pass. */
/* The NV2A's tile pitches: D3D gives a linear target the smallest that
 * holds its rows (a 720-wide A8R8G8B8 frame buffer, 2880 bytes a row, gets
 * 3072) */
static uint32_t tile_pitch(uint32_t bytes)
{
    static const uint16_t k[] = {
        0x0200, 0x0300, 0x0400, 0x0500, 0x0600, 0x0700, 0x0800, 0x0A00, 0x0C00, 0x0E00,
        0x1000, 0x1400, 0x1800, 0x1C00, 0x2000, 0x2800, 0x3000, 0x3800, 0x4000,
    };
    for (unsigned i = 0; i < ARRAY_SIZE(k); i++) {
        if (k[i] >= bytes) {
            return k[i];
        }
    }
    return 0;
}

static void linear_size(uint32_t pitch, uint32_t xfmt, uint32_t sx, uint32_t sy, uint32_t *w,
                        uint32_t *h)
{
    /* Tomb Raider Legend uses displaced 640x448 views inside 640x480
     * buffers. Expanding each view to the display's height makes its
     * sampling and presentation alternate with the full frame. Keep its
     * actual clip height; other titles retain display-size inference. */
    const bool clip_height = g_hle.title.xbe.title_id == 0x534300FDu;
    const HleFmtInfo *fi = hle_fmt_info(xfmt);
    const uint32_t bytes = fi ? fi->bpp / 8 : 0;
    if (!bytes || !pitch) {
        return;
    }
    const uint32_t pw = MIN(pitch / bytes, 4096u);
    if (pw < *w) {
        return;
    }
    /* a display-wide surface in a padded tile pitch: as wide as the
     * display, not the pitch. Sized by its 768-pixel pitch, Midnight Club
     * 3's 720 x 480 frame buffer showed 48 never drawn columns, a black
     * strip at the right (DOA3, NGB too), and its minimap pass (the clip a
     * 128 x 128 window low in it) made a 768 x 451 object of its own, drawn
     * and never shown */
    static int tilew = -1;                  /* debug: HAKUX_HLE_PB_TILEW=0, the pitch's width (A/B) */
    if (tilew < 0) {
        const char *e = getenv("HAKUX_HLE_PB_TILEW");
        tilew = !e || strcmp(e, "0");
    }
    const uint32_t dw = g_pd.disp_w * sx;
    if (tilew && dw && sy == 1 && *w <= dw && pw > dw && pitch == tile_pitch(dw * bytes)) {
        *w = dw;
        if (!clip_height) *h = MAX(*h, g_pd.disp_h);
        return;
    }
    /* an antialiased view whose samples are the display's pixels: the same
     * rows, as wide as the display. Dead or Alive 2 draws its glow sources
     * at 360 x 240 2x2 over the 720 x 480 frame it has just drawn, in the
     * same memory and depth, then blurs that. Sized by the pitch, the view
     * was an object of its own that nothing cleared or filled, and the glow
     * of earlier frames stayed behind the fighters. */
    if (tilew && g_pd.disp_w && sx > 1 && *w <= g_pd.disp_w && pw > g_pd.disp_w &&
        pitch == tile_pitch(g_pd.disp_w * bytes)) {
        *w = g_pd.disp_w;
        if (!clip_height) *h = MAX(*h, g_pd.disp_h);
        return;
    }
    /* not with vertical antialiasing: a 2x2 view of a display-wide surface
     * covers its rows in half the lines (Forza draws 640 x 240 2x2 into its
     * 1280 x 480 scene target, which a texture then samples) */
    if (!clip_height && g_pd.disp_w && pw == g_pd.disp_w * sx && sy == 1) {
        *h = MAX(*h, g_pd.disp_h);
    }
    *w = pw;
}

static void obj_edges_set(PbObj *o);
static PbObj *obj_of(uint32_t id);

/* After a savestate's load (hle_pbd_restored): a linear colour target made
 * before this many swaps takes its pixels from guest memory, where the save
 * wrote what the GPU had drawn (hle_pbd_park); made later, it is new. */
static uint64_t g_restored_until;

static void restored_pixels(PbObj *o)
{
    const HleFmtInfo *fi = hle_fmt_info(o->d.xfmt);
    if (g_pd.swaps >= g_restored_until || !fi || (fi->flags & (HLE_FI_DEPTH | HLE_FI_DXT))) {
        return;
    }
    const HleRect r = { 0, 0, (int32_t)o->d.w, (int32_t)o->d.h };
    const int32_t pt[1][2] = { { 0, 0 } };
    hle_res_upload(o->id, o->d.pa, o->d.pitch, 1, &r, pt);
    o->written = ++g_pd.wseq;
}

/* The slot a new object takes once all are used: the one bound longest ago
 * (never bound first), and never one still in use: the bound targets, the
 * one shown, a cube or its faces (views into it), a z-read's source, the
 * one just made (a bind makes its colour target, then its depth one).
 * NULL if every one is. */
static bool object_busy(const PbObj *o)
{
    if (o->id == g_pd.rt || o->id == g_pd.ds || o->id == g_pd.shown_id ||
        o->id == g_pd.frame_rt || o->id == g_pd.made ||
        (o->tex_view && o->view_draw == g_pd.draws + 1)) {
        return true;
    }
    for (unsigned j = 0; j < g_pd.nzr; j++) {
        if (g_pd.zr[j].src == o->id) {
            return true;
        }
    }
    return false;
}

static PbObj *evict_slot(uint32_t keep_start, uint32_t keep_end)
{
    PbObj *best = NULL;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        PbObj *o = &g_pd.objs[i];
        if (!o->cube && !o->d.parent &&
            !(o->d.pa >= keep_start && o->d.pa < keep_end) &&
            !object_busy(o) && (!best || o->bound < best->bound)) {
            best = o;
        }
    }
    return best;
}

static void destroy_object(uint32_t id)
{
    HleCmdObjDestroy *x = begin(HLE_OP_OBJ_DESTROY, sizeof(*x));
    x->after = 0;
    x->id = id;
    hle_fe_commit();
}

static void copy_object(uint32_t src, uint32_t dst, uint32_t w, uint32_t h)
{
    HleCmdCopy *c = begin(HLE_OP_COPY, sizeof(*c));
    *c = (HleCmdCopy){ .src = src, .dst = dst, .nrects = 1,
                      .rect = { { 0, 0, (int32_t)w, (int32_t)h } } };
    hle_fe_commit();
}

/* The object for a surface (memory, format, pitch, size), made the first
 * time; 0 if none can be. A linear surface's height is only what its clip
 * reaches (the NV2A has none): a view of the top rows of one already made,
 * same memory, format, pitch and width, is that one, the tallest (its
 * pixels are the same bytes). DOA2 Ultimate draws its character select's
 * model into a 606 x 232 window of its back buffer: an object 311 rows high
 * of its own, drawn and never shown, the model missing. The width stays
 * part of the identity: it comes from the pitch or the display (linear_size),
 * and DOA2's supersampled 1440-wide fight buffer in the same 1536-pixel
 * pitch, shown as the wider one, had 96 never drawn columns. */
static uint32_t object_sized(uint32_t pa, uint32_t xfmt, uint32_t pitch, uint32_t w, uint32_t h,
                             bool tex_view)
{
    uint32_t best = 0;
    uint64_t best_area = 0;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        const HleSurfDesc *d = &g_pd.objs[i].d;
        if (d->pa != pa || d->xfmt != xfmt || d->pitch != pitch || g_pd.objs[i].cube ||
            g_pd.objs[i].tex_view != tex_view) {
            continue;
        }
        if (d->w == w && d->h == h && (!pitch || tex_view)) {
            return g_pd.objs[i].id;
        }
        const uint64_t area = (uint64_t)d->w * d->h;
        if (!tex_view && pitch && d->w == w && d->h >= h && area > best_area) {
            best = g_pd.objs[i].id;
            best_area = area;
        }
    }
    if (best) {
        return best;
    }
    PbObj *o;
    if (g_pd.nobjs < MAX_OBJS) {
        o = &g_pd.objs[g_pd.nobjs++];
    } else {
        o = evict_slot(0, 0);
        if (!o) {
            static unsigned s_full;
            if (s_full++ < 8) {
                hle_log("hakuX-hle-pb", "surface %08x: all %u objects in use (first 8 logged)", pa, MAX_OBJS);
            }
            return 0;
        }
        destroy_object(o->id);
    }
    memset(o, 0, sizeof(*o));
    o->id = g_pd.next_id++;
    o->tex_view = tex_view;
    g_pd.made = o->id;
    o->d.id = o->id;
    o->d.xfmt = xfmt;
    o->d.w = w;
    o->d.h = h;
    o->d.pa = pa;
    o->d.pitch = pitch;
    o->d.levels = 1;
    o->d.faces = 1;
    HleCmdObj *c = begin(HLE_OP_OBJ_CREATE, sizeof(*c));
    c->s = o->d;
    hle_fe_commit();
    if (pitch && !tex_view) {
        hle_mem_written(pa, pitch * h);     /* CPU writes from now on (rt_cpu_sync) */
        obj_edges_set(o);
        restored_pixels(o);
    }
    static unsigned s_logged;
    if (s_logged++ < 32) {
        hle_log("hakuX-hle-pb", "surface %u: %08x format %02x %ux%u pitch %u", o->id, pa, xfmt, w, h,
                pitch);
    }
    return o->id;
}

static void touch_cube(const PbObj *face)
{
    PbObj *owner = face && face->d.parent ? obj_of(face->d.parent) : NULL;
    if (owner && owner->cube) {
        owner->cube_used_swap = g_pd.swaps;
    }
}

/* Make room for newly bound targets under pressure. Forza also reuses the
 * reflection faces' guest addresses when it returns from the race menu,
 * even before the table fills. Drop idle ownership between races so a newly
 * bound face can take its own layout. Keep the pixels in standalone targets:
 * if sampled again, the old cube can still be reconstructed from them. */
static void release_idle_cube(void)
{
    enum { CUBE_IDLE_SWAPS = 60, CUBE_ROOM = 16 };
    if (g_pd.nobjs + CUBE_ROOM <= MAX_OBJS &&
        g_hle.title.xbe.title_id != 0x4D53006Eu) {
        return;
    }
    PbObj *oldest = NULL;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        PbObj *o = &g_pd.objs[i];
        if (!o->cube || object_busy(o) || g_pd.swaps - o->cube_used_swap < CUBE_IDLE_SWAPS ||
            (oldest && o->cube_used_swap >= oldest->cube_used_swap)) {
            continue;
        }
        bool busy = false;
        for (unsigned j = 0; j < g_pd.nobjs && !busy; j++) {
            const PbObj *face = &g_pd.objs[j];
            busy = face->d.parent == o->id && object_busy(face);
        }
        if (!busy) {
            oldest = o;
        }
    }
    if (!oldest) {
        return;
    }
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        PbObj *face = &g_pd.objs[i];
        if (face->d.parent != oldest->id) {
            continue;
        }
        const uint32_t old_id = face->id;
        face->d.id = face->id = g_pd.next_id++;
        face->d.parent = 0;
        face->d.face = 0;
        HleCmdObj *c = begin(HLE_OP_OBJ_CREATE, sizeof(*c));
        c->s = face->d;
        hle_fe_commit();
        if (face->written) {
            copy_object(old_id, face->id, face->d.w, face->d.h);
        }
        destroy_object(old_id);
    }
    hle_log("hakuX-hle-pb", "released idle reflection cube %u at %08x after %llu swaps",
            oldest->id, oldest->d.pa, (unsigned long long)(g_pd.swaps - oldest->cube_used_swap));
    destroy_object(oldest->id);
    PbObj *last = &g_pd.objs[--g_pd.nobjs];
    if (last != oldest) {
        *oldest = *last;
        if (g_pd.rt_obj == last) {
            g_pd.rt_obj = oldest;
        }
        if (g_pd.ds_obj == last) {
            g_pd.ds_obj = oldest;
        }
    }
}

static uint32_t object(uint32_t pa, uint32_t xfmt, uint32_t pitch, uint32_t w, uint32_t h)
{
    return object_sized(pa, xfmt, pitch, w, h, false);
}

/* object() for a linear target whose swizzled twin (alt: that format) may
 * already have an object over the same memory and size: that one. D3D
 * clears a swizzled target through a linear view of its memory (a fill is
 * the same in either order): Conker's 256 x 256 bloom target was never
 * cleared, and the pixels its bright pass alpha-tests away kept every
 * earlier frame's glow. Only that way round. A texture over the object
 * addresses it as its own format says, linear by texel and swizzled
 * normalized, not as the object is laid out (vk/draw.c stage_slot): Fable
 * blurs a silhouette drawn through the linear view with a linear texture,
 * and Conker's character shadows are swizzled textures (by texel, they
 * read one white corner). */
static uint32_t object_view(uint32_t pa, uint32_t xfmt, uint32_t alt, uint32_t pitch, uint32_t w,
                            uint32_t h)
{
    for (unsigned i = 0; alt && i < g_pd.nobjs; i++) {
        const HleSurfDesc *d = &g_pd.objs[i].d;
        if (!g_pd.objs[i].tex_view && d->pa == pa && d->xfmt == alt && d->w == w && d->h == h) {
            return g_pd.objs[i].id;
        }
    }
    return object(pa, xfmt, pitch, w, h);
}

static const HleSurfDesc *object_desc(uint32_t id);

static PbObj *obj_of(uint32_t id)
{
    for (unsigned i = 0; id && i < g_pd.nobjs; i++) {
        if (g_pd.objs[i].id == id) {
            return &g_pd.objs[i];
        }
    }
    return NULL;
}

static uint64_t span_hash(uint32_t pa, uint32_t len);

/* The bound depth target was (or may have been) written: its written, as a
 * colour target's at its draws (zread: the memory's last writer). */
static void ds_written(void)
{
    if (!g_pd.ds) {
        return;
    }
    if (!g_pd.ds_obj || g_pd.ds_obj->id != g_pd.ds) {
        g_pd.ds_obj = obj_of(g_pd.ds);  /* its slot was reused */
    }
    if (g_pd.ds_obj) {
        g_pd.ds_obj->written = ++g_pd.wseq;
    }
}
static bool edge_dirty(uint32_t page);

/* A linear target's memory rarely starts and ends on a page: its first and
 * last page hold other data too. Judged by those pages' dirty bits alone, a
 * CPU write to that data counted as a write to the target, and its rows
 * were uploaded from memory, which holds no pixels the GPU drew (the NV2A's
 * targets live in images here): Midnight Club 3's 384 x 240 glow target
 * shares its pages with data the CPU writes every frame, and when such a
 * write fell between the glow passes and the pass that adds the glow over
 * the scene, the scene was replaced by the memory's stale white for a frame
 * (sporadic white flashes, the HUD drawn over them). As textures do
 * (tex_written): the pages wholly inside the target count by their dirty
 * bits, the first and last by the target's own bytes on them against their
 * hashes at the last sync. */
static void span_edges_set(uint32_t lo, uint32_t len, uint64_t h[2])
{
    const uint32_t hi = lo + len, p0 = lo & ~4095u, pl = (hi - 1) & ~4095u;
    h[0] = span_hash(lo, MIN(hi, p0 + 4096) - lo);
    h[1] = pl != p0 ? span_hash(pl, hi - pl) : 0;
}

static bool span_written(uint32_t lo, uint32_t len, const uint64_t h[2])
{
    const uint32_t hi = lo + len, p0 = lo & ~4095u, pl = (hi - 1) & ~4095u;
    static int whole = -1;                  /* debug: HAKUX_HLE_PB_RTEDGE=0, every page by its bit (A/B) */
    if (whole < 0) {
        const char *e = getenv("HAKUX_HLE_PB_RTEDGE");
        whole = e && !strcmp(e, "0");
    }
    if (whole) {
        return hle_mem_written(lo, len);
    }
    const bool mid = pl > p0 + 4096 && hle_mem_written(p0 + 4096, pl - p0 - 4096);
    const bool first = edge_dirty(p0) && span_hash(lo, MIN(hi, p0 + 4096) - lo) != h[0];
    const bool last = pl != p0 && edge_dirty(pl) && span_hash(pl, hi - pl) != h[1];
    return mid || first || last;
}

static void obj_edges_set(PbObj *o)
{
    span_edges_set(o->d.pa, o->d.pitch * o->d.h, o->edge_hash);
}

static bool obj_written(const PbObj *o)
{
    return span_written(o->d.pa, o->d.pitch * o->d.h, o->edge_hash);
}

/* A texture was defined from [pa, pa + len): the memory holds the title's
 * data there, newer than the images of the colour targets over it drawn
 * before (memory D3D reused). Those images are superseded until drawn
 * again: no writeback (savestate, kept memory, front buffer) puts them over
 * the data. The memory's dirty bits can't tell: the definition consumes
 * them. Conker
 * draws a 640 x 480 target at boot and later loads its menu's textures into
 * that memory; a savestate wrote the old image back over them, and after a
 * load the save screen's frame and pages sampled it as DXT1 (rainbow). */
static void mem_supersedes(uint32_t pa, uint32_t len)
{
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        PbObj *o = &g_pd.objs[i];
        const HleFmtInfo *fi = o->id && !o->cube ? hle_fmt_info(o->d.xfmt) : NULL;
        if (!fi || (fi->flags & HLE_FI_DEPTH) || o->written <= o->mem_seq) {
            continue;
        }
        const uint32_t olen = o->d.pitch ? o->d.pitch * o->d.h : o->d.w * o->d.h * (fi->bpp / 8);
        if (o->d.pa < pa + len && o->d.pa + olen > pa) {
            o->mem_seq = g_pd.wseq;
        }
    }
}

static bool obj_superseded(const PbObj *o)
{
    return o->mem_seq && o->written <= o->mem_seq;
}

/* [pa, pa + len) sampled: 64 bytes a page and the last 64 (a swizzled
 * target's memory at its bind, against the same at a savestate: anything
 * the title put there since changes it; the GPU's draws don't land there) */
static uint64_t mem_sample_hash(uint32_t pa, uint32_t len)
{
    const uint8_t *m = len ? hle_pa_ptr(pa, len) : NULL;
    uint64_t h = 0x9E3779B97F4A7C15ull;
    if (!m) {
        return 0;
    }
    for (uint32_t off = 0;; off = off + 4096 < len ? off + 4096 : len - MIN(len, 64u)) {
        const uint32_t n = MIN(len - off, 64u);
        for (uint32_t i = 0; i + 8 <= n; i += 8) {
            uint64_t w;
            memcpy(&w, m + off + i, 8);
            h = (h ^ w) * 0x100000001B3ull;
            h ^= h >> 29;
        }
        if (off + n >= len) {
            break;
        }
    }
    return h;
}

/* debug: HAKUX_HLE_PB_RTLOG=1 logs the CPU's writes into targets, with the
 * swaps and display starts around them */
static bool rtlog_on(void)
{
    static int on = -1;
    if (on < 0) {
        on = getenv("HAKUX_HLE_PB_RTLOG") != NULL;
    }
    return on || g_dlog_left > 0;       /* and among the draw log's draws (debug.hakux.pbdraws) */
}

static uint64_t pd_frames(void)
{
    return g_pd.swaps + g_pd.pcrtc_presents;
}

/* Target id's memory into its image, whatever was written; used: as
 * rt_cpu_upload's. */
static void rt_upload(PbObj *o, uint32_t id, bool used)
{
    obj_edges_set(o);
    const HleRect r = { 0, 0, (int32_t)o->d.w, (int32_t)o->d.h };
    const int32_t pt[1][2] = { { 0, 0 } };
    hle_res_upload(id, o->d.pa, o->d.pitch, 1, &r, pt);
    o->written = ++g_pd.wseq;
    if (used) {
        o->cpu_used = true;
        o->cpu_frame = pd_frames();
    }
    g_pd.rt_uploads++;
    if (rtlog_on()) {
        hle_log("hakuX-hle-pb", "rt upload %u: %08x %ux%u pitch %u fmt %02x swap %llu", id,
                o->d.pa, o->d.w, o->d.h, o->d.pitch, o->d.xfmt, (unsigned long long)g_pd.swaps);
    }
}

/* The CPU wrote render target id's memory since it was last looked at (a
 * movie frame copied into the frame buffer: Riddick's Bink): its rows go
 * into the image before the GPU draws on it or shows it. True if they did.
 * used: the target counts as one the CPU uses (writeback at each unbind). */
static bool rt_cpu_upload(uint32_t id, bool used)
{
    PbObj *o = obj_of(id);
    if (!o || !o->d.pitch || !obj_written(o)) {
        return false;
    }
    rt_upload(o, id, used);
    return true;
}

static bool rt_cpu_sync(uint32_t id)
{
    return rt_cpu_upload(id, true);
}

static uint32_t memory_rows(const PbObj *o)
{
    return o->written_rows ? MIN(o->written_rows, o->d.h) : o->d.h;
}

static bool scans_out(uint32_t pa);

static bool sims_offscreen_target(const HleSurfDesc *d)
{
    /* The Sims can release a small render target before binding the next
     * one. The deferred readback then overwrites the game's reused heap
     * memory. Texture sampling still uses the rendered Vulkan image. */
    return g_hle.title.xbe.title_id == 0x4541002Fu &&
           (uint64_t)d->pitch * d->h <= WRITEBACK_MAX;
}

/* A small linear colour target the frame moves off goes back into guest
 * memory with the next submission (the NV2A renders into memory, and a
 * title may read a target's texels without a lock once its fence passes):
 * Forza averages its scene into an 80 x 30 L8 target and reads it on the
 * CPU for its exposure; reading what was there, it drew its races far too
 * bright. A CPU access to the memory waits for the copy (the barrier).
 *
 * A target the CPU wrote goes back too, whatever its size: a title that
 * uses a target's memory from the CPU may read it as well. Splinter Cell
 * Chaos Theory reads its loading picture's TGA pixels into a frame buffer
 * and, leaving the loading screen, copies its front buffer into the texture
 * it fades the menu in from; the memory still held the TGA's bytes, and four
 * small upside-down copies of the picture faded in across the top of the
 * screen. HAKUX_HLE_PB_CPUWB=0: small targets only (A/B). */
static void writeback(uint32_t id)
{
    static int cpu_wb = -1;
    if (cpu_wb < 0) {
        const char *e = getenv("HAKUX_HLE_PB_CPUWB");
        cpu_wb = !(e && !strcmp(e, "0"));
    }
    const HleSurfDesc *d = id ? object_desc(id) : NULL;
    const HleFmtInfo *fi = d ? hle_fmt_info(d->xfmt) : NULL;
    PbObj *o = d ? obj_of(id) : NULL;
    if (!fi || !o || !d->pitch || (fi->flags & (HLE_FI_DEPTH | HLE_FI_DXT)) ||
        sims_offscreen_target(d)) {
        return;
    }
    const uint64_t bytes = (uint64_t)d->pitch * d->h;
    if (!pb_writeback_eligible(bytes, cpu_wb, o->cpu_used)) {
        return;
    }
    if (bytes > WRITEBACK_MAX) {
        /* Psychonauts decodes Bink frames into the double-width colour
         * surface. It switches away from that target before sampling it.
         * Preserve the CPU's pixels at the switch: a GPU readback would
         * clear their dirty state and copy the previous image over them. */
        if (g_hle.title.xbe.title_id == 0x4D4A0012u && d->xfmt == HLE_XFMT_LIN_A8R8G8B8 &&
            d->w == 1280 && d->pitch == 5120 && (d->h == 480 || d->h == 576) &&
            rt_cpu_sync(id)) {
            return;
        }
        /* The Android lazy fill applies only to a displayed surface. Keep
         * the old policy for other targets. Check for a pending CPU write
         * before expiry and still schedule this last writeback. */
        const uint64_t frame = pd_frames();
        if (pb_writeback_expired(frame, o->cpu_frame) && scans_out(d->pa) &&
            !rt_cpu_sync(id)) {
            o->cpu_used = false;
            hle_log("hakuX-hle-pb", "writeback: scanout %08x inactive for %llu frames, final copy",
                    d->pa, (unsigned long long)(frame - o->cpu_frame));
        }
    }
    const uint32_t rows = memory_rows(o), len = d->pitch * rows;
    const uint32_t fb = hle_res_rb_fb(len);
    HleCmdReadback *rb = begin(HLE_OP_READBACK, sizeof(*rb));
    memset(rb, 0, sizeof(*rb));
    rb->value = 0;
    rb->surf = id;
    rb->pa = d->pa;
    rb->pitch = d->pitch;
    rb->arena_off = HLE_RB_DIRECT;
    rb->copy_rows = rows;
    hle_res_rb_land(rb, fb, len, hle_fe_last_value() + 1);     /* the next submission */
    hle_barrier_arm_landing(d->pa, len, hle_fe_last_value() + 1);
    hle_fe_commit();
    g_pd.writebacks++;
}

/* A D24S8 depth target can reuse the rows of a 32-bit colour target with
 * the same address, width and pitch. The colour pass's words are the depth
 * buffer's to the NV2A.
 * Mercenaries copies its scene depth out as colour into a target and then
 * depth-tests its sky dome against that memory as a depth buffer (and
 * fades the dome by it through a texture); with the two images apart the
 * dome failed against an empty depth buffer, the sky stayed black and
 * geometry smeared over it. The back end converts the colour image into
 * the depth image (HLE_OP_ZWRITE) when the colour one was written later.
 * Psychonauts views the first 576 rows of a 640-row colour target as
 * depth to occlude the glow sources before blurring their colour. */
static void zwrite_from_colour(uint32_t ds)
{
    const HleSurfDesc *d = object_desc(ds);
    if (!d || !d->pitch || (d->xfmt != HLE_XFMT_LIN_D24S8 && d->xfmt != HLE_XFMT_D24S8)) {
        return;
    }
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        const PbObj *o = &g_pd.objs[i];
        const HleFmtInfo *oi = o->d.pa == d->pa && o->id != ds && !o->cube && !o->tex_view ? hle_fmt_info(o->d.xfmt) : NULL;
        if (oi && !(oi->flags & HLE_FI_DEPTH) && oi->bpp == 32 && o->d.w == d->w &&
            o->d.pitch == d->pitch && o->d.h >= d->h) {
            HleCmdZWrite *z = begin(HLE_OP_ZWRITE, sizeof(*z));
            z->dst = ds;
            z->src = o->id;
            hle_fe_commit();
            return;
        }
    }
}

/* The window clip (Dead or Alive 3's SetScissors: its character select
 * draws the fighter clipped to the portrait's frame): 8 rectangles, corners
 * in logical pixels, both included; inclusive (draw inside them) or
 * exclusive (outside). Unused ones: D3D sets the first over the whole
 * surface (w x h) when it clips nothing, and leaves the rest at 0, one pixel
 * at the origin. The used ones' box, [x1, y1, x2, y2), clips an inclusive
 * set (their union when they're apart); an exclusive one isn't done (a
 * scissor can't). False: no clip. */
static bool window_clip(uint32_t w, uint32_t h, int32_t r[4])
{
    int32_t b[4] = { INT32_MAX, INT32_MAX, INT32_MIN, INT32_MIN };
    for (unsigned i = 0; i < 8; i++) {
        const uint32_t x = R(NV097_SET_WINDOW_CLIP_HORIZONTAL + 4 * i), y = R(NV097_SET_WINDOW_CLIP_VERTICAL + 4 * i);
        const int32_t x1 = x & 0xFFF, x2 = ((x >> 16) & 0xFFF) + 1, y1 = y & 0xFFF, y2 = ((y >> 16) & 0xFFF) + 1;
        if ((!x && !y) || (x1 == 0 && y1 == 0 && x2 >= (int32_t)w && y2 >= (int32_t)h)) {
            continue;
        }
        b[0] = MIN(b[0], x1);
        b[1] = MIN(b[1], y1);
        b[2] = MAX(b[2], x2);
        b[3] = MAX(b[3], y2);
    }
    if (b[0] == INT32_MAX || (R(NV097_SET_WINDOW_CLIP_TYPE) & 1)) {
        return false;
    }
    memcpy(r, b, sizeof(b));
    return true;
}

/* A video mode set since the display last followed one: the display is its
 * size. CreateDevice binds its back buffer before it sets the mode, and the
 * back buffer needn't be the frame shown: Hunter: The Reckoning - Redeemer
 * supersamples, a 640 x 960 back buffer D3D's Present filters into the
 * 640 x 480 frame it shows. Sized by the back buffer, the display (and every
 * surface as wide as it, the frame's own) was 640 x 960, the frames in its
 * top half. Before the targets that follow are sized (linear_size). */
static void mode_sync(void)
{
    uint32_t w, h, seq;
    const bool ok = mode_size(g_pd.disp_h, &w, &h, &seq);
    if (seq == g_mode_seen || !g_pd.device) {
        return;
    }
    g_mode_seen = seq;
    g_disp_moded = ok;
    if (!ok || (w == g_pd.disp_w && h == g_pd.disp_h)) {
        return;
    }
    HleCmdDevice *c = begin(HLE_OP_DEVICE_RESET, sizeof(*c));
    memset(c, 0, sizeof(*c));
    c->disp_w = w;
    c->disp_h = display_output_height(w, h, true);
    hle_fe_commit();
    hle_log("hakuX-hle-pb", "scanout %ux%u, display %ux%u: the video mode's (was %ux%u)",
            w, h, w, display_output_height(w, h, true), g_pd.disp_w, g_pd.disp_h);
    g_pd.disp_w = w;
    g_pd.disp_h = h;
}


/* A colour target that covers the display (its video mode known): one that
 * can be D3D's back buffer, a frame the display shows (swap). Linear, as
 * back buffers are: a swizzled reflection or glow target as large isn't. */
static bool covers_display(const PbObj *o)
{
    return o && o->d.pitch && g_disp_moded && g_pd.disp_w && o->d.w >= g_pd.disp_w &&
           o->d.h >= g_pd.disp_h;
}

static bool empty_linear_clip(void)
{
    return hle_pb_empty_linear_clip(R(NV097_SET_SURFACE_FORMAT),
                                    R(NV097_SET_SURFACE_CLIP_HORIZONTAL),
                                    R(NV097_SET_SURFACE_CLIP_VERTICAL));
}

/* The targets the surface methods describe, bound when they changed. */
static unsigned g_input_mode;
static uint64_t g_last_input;
void hle_pb_input_mode(unsigned mode);
void hle_pb_input_arrived(void);
void hle_pb_input_mode(unsigned mode)
{
    __atomic_store_n(&g_input_mode, mode, __ATOMIC_RELAXED);
}
void hle_pb_input_arrived(void)
{
    if (__atomic_load_n(&g_input_mode, __ATOMIC_RELAXED))
        __atomic_store_n(&g_last_input, hle_now_ns(), __ATOMIC_RELAXED);
}

static void sync_rt(void)
{
    mode_sync();
    if (!g_pd.rt_dirty || empty_linear_clip()) {
        return;
    }
    g_pd.rt_dirty = false;
    uint32_t fmt = R(NV097_SET_SURFACE_FORMAT), cf = fmt & 0xF, zf = (fmt >> 4) & 0xF;
    bool swz = ((fmt >> 8) & 0xF) == 2, zfloat = R(NV097_SET_CONTROL0) & 0x1000u;
    uint32_t cw = R(NV097_SET_SURFACE_CLIP_HORIZONTAL) >> 16, cx = R(NV097_SET_SURFACE_CLIP_HORIZONTAL) & 0xFFFF;
    uint32_t ch = R(NV097_SET_SURFACE_CLIP_VERTICAL) >> 16, cy = R(NV097_SET_SURFACE_CLIP_VERTICAL) & 0xFFFF;
    uint32_t w = cx + cw, h = cy + ch;
    /* antialiasing (SET_SURFACE_FORMAT 15:12: 1 center-corner 2x horizontal, 2
     * square-offset 2x2): the clip is in logical pixels, the surface (pitch,
     * image) twice as wide / high; positions scale by it on the NV2A */
    const uint32_t aa = (fmt >> 12) & 0xF, sx = aa ? 2 : 1, sy = aa == 2 ? 2 : 1;
    if (swz) {
        w = 1u << ((fmt >> 16) & 0xF);
        h = 1u << ((fmt >> 24) & 0xF);
    }
    if (!w || !h || w > 4096 || h > 4096) {
        return;
    }
    device(w, h);
    if (!swz) {
        w *= sx;
        h *= sy;
    }
    g_pd.aa_x = swz ? 1 : sx;
    g_pd.aa_y = swz ? 1 : sy;
    uint32_t cpitch = R(NV097_SET_SURFACE_PITCH) & 0xFFFF, zpitch = R(NV097_SET_SURFACE_PITCH) >> 16;
    uint32_t cpa = R(NV097_SET_SURFACE_COLOR_OFFSET) & 0x0FFFFFFFu;
    uint32_t zpa = R(NV097_SET_SURFACE_ZETA_OFFSET) & 0x0FFFFFFFu;
    uint32_t cx_fmt = hle_kelvin_color_xfmt(cf, swz);
    uint32_t zx_fmt = (zf == 1 || zf == 2) ? hle_kelvin_depth_xfmt(zf == 2, zfloat, swz) : 0;
    /* no surface where D3D left none: offset 0, or (linear) a pitch short of
     * the width (its "no depth buffer" is offset 0, pitch 64: Riddick's
     * image of that lost the device) */
    const uint32_t cbpp = cf == 9 ? 1 : cf <= 3 || cf == 10 ? 2 : 4, zbpp = zf == 1 ? 2 : 4;
    if (!cpa || (!swz && cpitch < w * cbpp)) {
        cx_fmt = 0;
    }
    if (!zpa || (!swz && zpitch < w * zbpp)) {
        zx_fmt = 0;
    }
    if (!swz) {                         /* the surfaces' size, not the clip's */
        if (cx_fmt) {
            linear_size(cpitch, cx_fmt, sx, sy, &w, &h);
        } else if (zx_fmt) {
            linear_size(zpitch, zx_fmt, sx, sy, &w, &h);
        }
    }
    uint32_t rt = cx_fmt ? object_view(cpa, cx_fmt, swz ? 0 : hle_kelvin_color_xfmt(cf, true),
                                       swz ? 0 : cpitch, w, h) : 0;
    uint32_t ds = zx_fmt ? object_view(zpa, zx_fmt,
                                       swz ? 0 : hle_kelvin_depth_xfmt(zf == 2, zfloat, true),
                                       swz ? 0 : zpitch, w, h) : 0;
    g_pd.binds++;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        if (g_pd.objs[i].id == rt || g_pd.objs[i].id == ds) {
            g_pd.objs[i].bound = g_pd.binds;
            touch_cube(&g_pd.objs[i]);
        }
    }
    if (ds && ds != g_pd.ds) {
        zwrite_from_colour(ds);
    }
    if (rt != g_pd.rt || ds != g_pd.ds) {
        if (rt != g_pd.rt) {
            writeback(g_pd.rt);
        }
        g_pd.rt = rt;
        g_pd.rt_obj = obj_of(rt);
        g_pd.ds_obj = obj_of(ds);
        g_pd.ds = ds;
        if (g_pd.rt_obj && !g_pd.rt_obj->d.pitch) {
            const HleFmtInfo *rfi = hle_fmt_info(g_pd.rt_obj->d.xfmt);
            g_pd.rt_obj->bind_hash = rfi ? mem_sample_hash(g_pd.rt_obj->d.pa, g_pd.rt_obj->d.w * g_pd.rt_obj->d.h *
                                                                                  (rfi->bpp / 8))
                                         : 0;
        }
        /* the objects' size: a view of a part of one is the whole (object()) */
        const PbObj *so = g_pd.rt_obj ? g_pd.rt_obj : g_pd.ds_obj;
        g_pd.rt_w = so ? so->d.w : w;
        g_pd.rt_h = so ? so->d.h : h;
        HleCmdSetRt *s = begin(HLE_OP_SET_RT, sizeof(*s));
        s->rt = rt;
        s->ds = ds;
        hle_fe_commit();
        rt_cpu_sync(rt);
        g_pd.rt_fresh = true;
        g_pd.vp_key[0] = g_pd.vp_key[1] = ~0u;
    }
    if (rt && covers_display(g_pd.rt_obj)) {
        g_pd.frame_rt = rt;
        g_pd.frame_aa_x = g_pd.aa_x;
        g_pd.frame_aa_y = g_pd.aa_y;
    }
    /* the surface clip: the draws' viewport rect and scissor; the window
     * clip narrows the scissor */
    uint32_t wc[17];
    wc[0] = R(NV097_SET_WINDOW_CLIP_TYPE);
    for (unsigned i = 0; i < 16; i++) {
        wc[1 + i] = R(NV097_SET_WINDOW_CLIP_HORIZONTAL + 4 * i);
    }
    if (g_pd.vp_key[0] != R(NV097_SET_SURFACE_CLIP_HORIZONTAL) ||
        g_pd.vp_key[1] != R(NV097_SET_SURFACE_CLIP_VERTICAL) || memcmp(g_pd.wc_key, wc, sizeof(wc))) {
        g_pd.vp_key[0] = R(NV097_SET_SURFACE_CLIP_HORIZONTAL);
        g_pd.vp_key[1] = R(NV097_SET_SURFACE_CLIP_VERTICAL);
        memcpy(g_pd.wc_key, wc, sizeof(wc));
        HleCmdViewport *v = begin(HLE_OP_VIEWPORT, sizeof(*v));
        v->x = swz ? 0 : cx * sx;           /* target (physical) pixels */
        v->y = swz ? 0 : cy * sy;
        v->w = swz ? w : cw * sx;
        v->h = swz ? h : ch * sy;
        v->minz = 0.0f;
        v->maxz = 1.0f;
        int32_t r[4];
        if (window_clip(swz ? w : cx + cw, swz ? h : cy + ch, r)) {
            v->clip = 1;
            v->cx1 = MAX(r[0] * (int32_t)g_pd.aa_x, (int32_t)v->x);
            v->cy1 = MAX(r[1] * (int32_t)g_pd.aa_y, (int32_t)v->y);
            v->cx2 = MIN(r[2] * (int32_t)g_pd.aa_x, (int32_t)(v->x + v->w));
            v->cy2 = MIN(r[3] * (int32_t)g_pd.aa_y, (int32_t)(v->y + v->h));
        }
        hle_fe_commit();
    }
}

/* Before the first clear or draw into the target since its bind, a swap or
 * the end of a pass (the decoder caught up with PUT; what the guest does
 * before its next kick comes before the commands it kicks): what the CPU
 * wrote there goes in first, so that the GPU's writes land over it, as the
 * NV2A's do in memory. Checked at the swap and the display start only, the
 * writes went over the draws before them: Splinter Cell Chaos Theory reads
 * its logo's 8-bit TGA pixels into the back buffer between two kicks of a
 * frame (the second one draws over them, and its flip is a trap whose
 * handler starts the display there), and the bytes covered the top quarter
 * of the frame as four small upside-down copies. Once a pass that draws,
 * not a draw (rt_cpu_sync hashes the target's dirty edge pages). */
static void rt_first_write(void)
{
    if (g_pd.rt_fresh) {
        g_pd.rt_fresh = false;
        rt_cpu_sync(g_pd.rt);
    }
}

/* A float depth buffer (CONTROL0 bit 12) holds the depth itself: D3D's range
 * is 0 .. 1e30 for F24S8 and 0 .. 511.9375 (the format's maximum) for F16,
 * its far plane what it sets as CLIP_MAX. The image (D32_SFLOAT) holds it
 * over that maximum, as the shadow-buffer compares read it (psh.c k_max):
 * the largest scale whose product with the maximum stays within 1.0, so a
 * vertex on the far plane does not clip. Unscaled, Touge R's scene (F24S8,
 * the far plane at 1e30) clipped or clamped to 1.0 against its clear at 0.0
 * and failed its LESSEQUAL test: the screen black under the HUD. */
static float zfloat_scale(bool z24)
{
    static float s[2];
    if (!s[z24]) {
        const float m = z24 ? 1.0e30f : 511.9375f;
        float v = 1.0f / m;
        while (m * v > 1.0f) {
            v = nextafterf(v, 0.0f);
        }
        s[z24] = v;
    }
    return s[z24];
}

/* A float depth buffer's clear value (F24: 8-bit exponent, 16-bit mantissa;
 * F16: 4-bit exponent biased 7, 12-bit mantissa) as the top of the depths
 * it stands for: the NV2A tests at the format's precision, and a far-plane
 * vertex lands on D3D's far clear, short of 1e30 by the mantissa it drops. */
static float zfloat_clear(uint32_t v, bool z24)
{
    if (!v) {
        return 0.0f;
    }
    uint32_t b = z24 ? (v << 7) | 0x7Fu : ((v << 11) + 0x3C000000u) | 0x7FFu;
    float f;
    memcpy(&f, &b, 4);
    return isfinite(f) ? MIN(f * zfloat_scale(z24), 1.0f) : 1.0f;
}

static void clear(uint32_t flags)
{
    /* An empty clip leaves the old target bound. Do not mark or clear it. */
    if (empty_linear_clip()) {
        return;
    }
    sync_rt();
    rt_first_write();
    if (!g_pd.rt && !g_pd.ds) {
        return;
    }
    uint32_t hr = R(NV097_SET_CLEAR_RECT_HORIZONTAL), vr = R(NV097_SET_CLEAR_RECT_VERTICAL);
    uint32_t zs = R(NV097_SET_ZSTENCIL_CLEAR_VALUE), zf = (R(NV097_SET_SURFACE_FORMAT) >> 4) & 0xF;
    bool zfloat = R(NV097_SET_CONTROL0) & 0x1000u;
    /* the rect in logical pixels, the surface's scaled by its antialiasing */
    const int32_t ax = (int32_t)MAX(g_pd.aa_x, 1u), ay = (int32_t)MAX(g_pd.aa_y, 1u);
    HleRect r = { (int32_t)(hr & 0xFFFF) * ax, (int32_t)(vr & 0xFFFF) * ay,
                  (int32_t)((hr >> 16) + 1) * ax, (int32_t)((vr >> 16) + 1) * ay };
    HleCmdClear *c = begin(HLE_OP_CLEAR, sizeof(*c));
    c->flags = flags & 0xF3;
    c->color = R(NV097_SET_COLOR_CLEAR_VALUE);
    if ((R(NV097_SET_SURFACE_FORMAT) & 0xF) == 3) {     /* R5G6B5: the value is in its format */
        uint32_t v = c->color;
        c->color = 0xFF000000u | ((v >> 11) & 0x1F) * 255 / 31 << 16 |
                   ((v >> 5) & 0x3F) * 255 / 63 << 8 | (v & 0x1F) * 255 / 31;
    }
    if (zf == 2) {
        c->z = zfloat ? zfloat_clear(zs >> 8, true) : (zs >> 8) / 16777215.0f;
        c->stencil = zs & 0xFF;
    } else {
        c->z = zfloat ? zfloat_clear(zs & 0xFFFF, false) : (zs & 0xFFFF) / 65535.0f;
    }
    if (r.x1 > 0 || r.y1 > 0 || (uint32_t)r.x2 < g_pd.rt_w || (uint32_t)r.y2 < g_pd.rt_h) {
        c->nrects = 1;
        c->rect[0] = r;
    }
    if (g_dlog_left > 0) {
        hle_log("hakuX-hle-pb", "clear %02x rt %u ds %u colour %08x z %g s %u rect %d,%d-%d,%d of %ux%u",
                c->flags, g_pd.rt, g_pd.ds, c->color, c->z, c->stencil, r.x1, r.y1, r.x2, r.y2,
                g_pd.rt_w, g_pd.rt_h);
    }
    hle_fe_commit();
    if (g_pd.rt_obj && (c->flags & HLE_CLEAR_TARGET)) {
        g_pd.rt_obj->written = ++g_pd.wseq;
        g_pd.rt_obj->written_rows = MAX(g_pd.rt_obj->written_rows, MIN((uint32_t)MAX(r.y2, 0), g_pd.rt_obj->d.h));
    }
    if (c->flags & (HLE_CLEAR_ZBUFFER | HLE_CLEAR_STENCIL)) {
        ds_written();
    }
    g_pd.clears++;
}

static void front_fill(uint32_t pa, uint32_t len);

/* After a savestate's load the device's display is the first target bound
 * (device()), which a frame resumed midway names: Burnout 3's was a 64 x 32
 * one, and every frame went to a 64 x 32 display stretched to the screen. A
 * boot binds the back buffer first (CreateDevice). The first frame swapped
 * after the load is the display's: its logical size (the antialiasing scale
 * off) resizes the display, once. Only for a state without its display
 * (v1), and not a display the video mode sized: the target bound at a swap
 * needn't be the frame (swap), and Double-S.T.E.A.L 2's, 32 x 16, made a
 * 32 x 16 display after a load, every frame black again. */
static void restored_display(void)
{
    g_restored_display = false;
    if (g_disp_moded) {
        return;
    }
    const PbObj *o = g_pd.rt_obj;
    const uint32_t w = o ? o->d.w / MAX(g_pd.aa_x, 1u) : 0, h = o ? o->d.h / MAX(g_pd.aa_y, 1u) : 0;
    if (!g_pd.device || !w || !h || (w == g_pd.disp_w && h == g_pd.disp_h)) {
        return;
    }
    HleCmdDevice *c = begin(HLE_OP_DEVICE_RESET, sizeof(*c));
    memset(c, 0, sizeof(*c));
    c->disp_w = w;
    c->disp_h = h;
    hle_fe_commit();
    hle_log("hakuX-hle-pb", "savestate: display %ux%u from the first frame swapped (was %ux%u, the first "
            "target bound)", w, h, g_pd.disp_w, g_pd.disp_h);
    g_pd.disp_w = w;
    g_pd.disp_h = h;
}

/* After a swap the frame on screen is the GPU's image, and its memory is
 * older. The NV2A draws into memory and scans it out: a title that draws
 * into its front buffer on the CPU (Midtown Madness 3's loading prompt,
 * GetBackBuffer(-1) and LockRect, in a corner of the faded menu) writes over
 * the frame there, and one may read it (Forza copies the background behind
 * its loading spinner out of it, after BlockUntilIdle, and blends the turbo
 * over the copy: from memory the GPU never wrote, a black square). The
 * memory has no guest access meanwhile: the first read or write has the
 * frame copied into it first (front_fill). Titles that leave their frame
 * buffers alone pay nothing once those are protected (mem/barrier.c keeps
 * them so until they are touched). */
static void front_stale(const PbObj *o)
{
    const HleFmtInfo *fi = o && o->d.pitch && !o->cube ? hle_fmt_info(o->d.xfmt) : NULL;
    const bool colour = fi && !(fi->flags & (HLE_FI_DEPTH | HLE_FI_DXT));
    hle_barrier_set_stale(colour ? o->d.pa : 0, colour ? o->d.pitch * memory_rows(o) : 0, front_fill);
}

static void shown_part(const PbObj *o, uint32_t ax, uint32_t ay, uint32_t *w, uint32_t *h);

static bool scans_out(uint32_t pa)
{
    for (unsigned i = 0; i < ARRAY_SIZE(g_pd.scanout_pa); i++) {
        if (pa && __atomic_load_n(&g_pd.scanout_pa[i], __ATOMIC_ACQUIRE) == pa) {
            return true;
        }
    }
    return false;
}

/* Area 51 draws its HUD over the scene in a framebuffer, then rebinds the
 * scene target before Present. A known framebuffer completed after that
 * target is the frame to display. */
static PbObj *frame_after(const PbObj *bound)
{
    if (!bound || !g_disp_moded || !g_pd.disp_w || !g_pd.disp_h || scans_out(bound->d.pa)) {
        return NULL;
    }

    uint32_t pitch, xfmt;
    unsigned hz;
    hle_pb_display_mode_get(&pitch, &xfmt, &hz);
    PbObj *best = NULL;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        PbObj *o = &g_pd.objs[i];
        const HleSurfDesc *d = &o->d;
        if (o == bound || o->cube || o->tex_view || d->parent || !d->pitch ||
            o->written <= g_pd.swap_wseq || o->written <= bound->written ||
            d->w < g_pd.disp_w || d->h < g_pd.disp_h || !scans_out(d->pa)) {
            continue;
        }
        const HleFmtInfo *fi = hle_fmt_info(d->xfmt);
        if (fi && !(fi->flags & (HLE_FI_DEPTH | HLE_FI_DXT)) &&
            (!pitch || (d->pitch == pitch && d->xfmt == xfmt)) &&
            (!best || o->written > best->written)) {
            best = o;
        }
    }
    return best;
}

/* FLIP_INCREMENT_WRITE: the frame in the colour target is done; it goes to
 * the display (D3D's vblank handler shows it there too). The display scans
 * out D3D's back buffer, whatever is bound: a target smaller than the
 * display both ways can't be the frame, and the last one bound that covers
 * it, drawn since the swap before, is shown instead. Double-S.T.E.A.L 2
 * binds a 32 x 16 target after its frame, before its Present, and that went
 * on screen, black, for every frame. */
static void swap(void)
{
    if (g_hle.title.xbe.title_id == 0x4c410013u) { /* Republic Commando */
        /* During startup this title can queue thousands of flips per second.
         * Their timeline values delay retirement of later upload allocations.
         * Keep the GPU queue within the pending flip capacity. Wait for actual
         * GPU progress so the display FPS limit remains independent. */
        const uint64_t queued = hle_fe_last_value();
        const uint64_t completed = hle_tl_completed();
        const uint64_t capacity = ARRAY_SIZE(g_pd.pend);
        if (queued > completed && queued - completed >= capacity) {
            hle_fe_commit();
            hle_tl_wait(queued - capacity + 1);
        }
    }
    /* Repeatedly outpacing the renderer makes the next CPU write stall behind
     * the entire queue. Only pace already committed SWAPs, with a bounded wait. */
    const unsigned cursor = g_pd.swap_cursor;
    const uint64_t older = g_pd.recent_swaps[cursor];
    const uint64_t now = hle_now_ns();
    /* Limit work queued ahead of input. Only wait on committed swaps and
     * keep the wait bounded even when the presentation surface is gone. */
    const unsigned input_mode = __atomic_load_n(&g_input_mode, __ATOMIC_RELAXED);
    if (input_mode) {
        const uint64_t last = __atomic_load_n(&g_last_input, __ATOMIC_RELAXED);
        const bool active = last && (last >= now || now-last < 120000000ull);
        const bool tight = input_mode == 2 || active;
        const unsigned i = (cursor + (tight ? 2 : 1)) % ARRAY_SIZE(g_pd.recent_swaps);
        const uint64_t fence = g_pd.recent_swaps[i];
        if (fence && fence > hle_tl_completed()) {
            const uint64_t age = now - g_pd.swap_times[i];
            const uint64_t budget = input_mode == 2 ? 6000000ull :
                active ? MIN(age/4, 3000000ull) : 750000ull;
            hle_fe_commit();
            hle_tl_pace(fence, now + budget);
            if (hle_frame_trace_active())
                hle_frame_trace("input_pace","mode=%u active=%u wait_us=%llu",input_mode,
                    (unsigned)active,(unsigned long long)((hle_now_ns()-now)/1000));
        }
    }
    if (g_pd.pace_backlog && older && now > g_pd.swap_times[cursor] + 80000000ull &&
        older > hle_tl_completed()) {
        hle_fe_commit();
        hle_tl_pace(older, now + 80000000ull);
        if ((g_pd.throttle_count++ & 127) == 0) {
            hle_log("hakuX-hle-pace", "backpressure #%u: oldest %llu ms, waited %llu us, ring %u bytes",
                    g_pd.throttle_count, (unsigned long long)((now-g_pd.swap_times[cursor])/1000000),
                    (unsigned long long)((hle_now_ns()-now)/1000), hle_ring_used(hle_fe_ring()));
        }
    }
    sync_rt();
    if (!g_pd.rt) {
        return;
    }
    if (g_restored_display) {
        restored_display();
    }
    uint32_t id = g_pd.rt, ax = g_pd.aa_x, ay = g_pd.aa_y;
    PbObj *fo = g_pd.rt_obj;
    if (fo && g_disp_moded && g_pd.disp_w && g_pd.disp_h && fo->d.w < g_pd.disp_w &&
        fo->d.h < g_pd.disp_h) {
        PbObj *f = obj_of(g_pd.frame_rt);
        if (f && f->written > g_pd.swap_wseq) {
            id = g_pd.frame_rt;
            fo = f;
            ax = g_pd.frame_aa_x;
            ay = g_pd.frame_aa_y;
        }
    }
    PbObj *fb = ax == 1 && ay == 1 ? frame_after(fo) : NULL;
    if (fb) {
        static bool s_logged;
        if (!s_logged) {
            s_logged = true;
            hle_log("hakuX-hle-pb", "swap: presenting framebuffer %08x drawn after bound target %08x",
                    fb->d.pa, fo->d.pa);
        }
        id = fb->id;
        fo = fb;
    }
    /* memory the CPU wrote is the image now: nothing older to fill */
    front_stale(rt_cpu_sync(id) ? NULL : fo);
    g_pd.rt_fresh = true;
    if (rtlog_on()) {
        hle_log("hakuX-hle-pb", "swap %llu: shows %u, %u bound (clears %llu draws %llu)",
                (unsigned long long)g_pd.swaps + 1, id, g_pd.rt, (unsigned long long)g_pd.clears,
                (unsigned long long)g_pd.draws);
    }
    g_pd.shown_id = id;
    g_pd.shown_ax = ax;
    g_pd.shown_ay = ay;
    __atomic_store_n(&g_pd.shown_ns, hle_now_ns(), __ATOMIC_RELAXED);
    g_pd.shown_written = fo ? fo->written : 0;
    HleCmdSwap *c = begin(HLE_OP_SWAP, sizeof(*c));
    c->value = hle_fe_next_value();
    c->swap_id = ++g_pd.swap_ids;
    shown_part(fo, ax, ay, &c->src_w, &c->src_h);
    g_pd.swaps++;
    g_pd.epoch++;
    g_pd.kick_ns = hle_now_ns();
    __atomic_store_n(&g_pd.last_swap_ns, g_pd.kick_ns, __ATOMIC_RELAXED);
    g_pd.vis_unsent = false;                /* a swap submits */
    c->surf = id;
    c->dump_off = HLE_SWAP_NO_DUMP;
    g_pd.recent_swaps[cursor] = c->value;
    g_pd.swap_times[cursor] = g_pd.kick_ns;
    g_pd.swap_cursor = (cursor + 1) % ARRAY_SIZE(g_pd.recent_swaps);
    if (hle_frame_trace_active()) {
        hle_frame_trace("swap_queue", "id=%u value=%llu submit=%llu done=%llu ring=%u copy=%llu pack=%llu reuse=%llu",
            c->swap_id, (unsigned long long)c->value, (unsigned long long)hle_tl_submitted(),
            (unsigned long long)hle_tl_completed(), hle_ring_used(hle_fe_ring()),
            (unsigned long long)g_pd.copied_bytes, (unsigned long long)g_pd.packed_bytes,
            (unsigned long long)g_pd.reused_bytes);
    }
    hle_frames_producer(c->swap_id, HLE_FRAME_GUEST);
    hle_frame_trace("guest_swap", "%u %u", hle_frames_epoch(), c->swap_id);
    hle_hitch_pb_swap(c->swap_id);          /* before the back end stamps its stages */
    hle_fe_commit();
    const uint32_t pa = fo ? fo->d.pa : 0;
    const uint32_t flipped = __atomic_exchange_n(&g_pd.flipped_pa, 0, __ATOMIC_ACQ_REL);
    uint32_t head = g_pd.pend_head;
    if (head - __atomic_load_n(&g_pd.pend_tail, __ATOMIC_ACQUIRE) < ARRAY_SIZE(g_pd.pend)) {
        g_pd.pend[head % ARRAY_SIZE(g_pd.pend)] = c->swap_id;
        g_pd.pend_flipped[head % ARRAY_SIZE(g_pd.pend)] = pa && flipped == pa;
        __atomic_store_n(&g_pd.pend_head, head + 1, __ATOMIC_RELEASE);
    }
    g_pd.swap_wseq = g_pd.wseq;
    release_idle_cube();
    __atomic_store_n(&g_pd.ahead_pa, 0, __ATOMIC_RELEASE);
}

void hle_pbd_trap(void)
{
    const PbObj *o = g_pd.on ? g_pd.rt_obj : NULL;
    __atomic_store_n(&g_pd.ahead_pa, o && o->written > g_pd.swap_wseq ? o->d.pa : 0, __ATOMIC_RELEASE);
}

static uint32_t object_at(uint32_t pa);

/* The part of object o the display shows: as many of its pixels from its top
 * left as the display has (ax x ay samples each: an antialiased target's),
 * as the NV2A's scanout reads them; it scales nothing. A frame buffer made
 * taller than the frame (a surface as wide as the display is as tall as it,
 * and Hunter: The Reckoning - Redeemer's display was its 640 x 960 back
 * buffer until it set its video mode) shows its frame, not all of itself
 * squeezed into the display. Whole when it is no bigger, or while the
 * display's size is a guess (no video mode known: the first target bound). */
static void shown_part(const PbObj *o, uint32_t ax, uint32_t ay, uint32_t *w, uint32_t *h)
{
    const bool crop = o && g_disp_moded && g_pd.disp_w && g_pd.disp_h;
    *w = crop ? MIN(g_pd.disp_w * MAX(ax, 1u), o->d.w) : 0;
    *h = crop ? MIN(g_pd.disp_h * MAX(ay, 1u), o->d.h) : 0;
}

/* id goes on screen as it is now, with no flip: the display scans out the
 * memory it points at */
static void present_now(uint32_t id, HleFrameSource source)
{
    const PbObj *o = obj_of(id);
    /* the frame shown again keeps its antialiasing (a swap's frame needn't be
     * the target bound) */
    const uint32_t ax = id == g_pd.shown_id ? g_pd.shown_ax : id == g_pd.rt ? g_pd.aa_x : 1;
    const uint32_t ay = id == g_pd.shown_id ? g_pd.shown_ay : id == g_pd.rt ? g_pd.aa_y : 1;
    g_pd.shown_id = id;
    g_pd.shown_ax = ax;
    g_pd.shown_ay = ay;
    __atomic_store_n(&g_pd.shown_ns, hle_now_ns(), __ATOMIC_RELAXED);
    g_pd.shown_written = o ? o->written : 0;
    HleCmdSwap *c = begin(HLE_OP_SWAP, sizeof(*c));
    c->value = hle_fe_next_value();
    c->swap_id = ++g_pd.swap_ids;
    c->surf = id;
    c->dump_off = HLE_SWAP_NO_DUMP;
    shown_part(o, ax, ay, &c->src_w, &c->src_h);
    hle_frames_producer(c->swap_id, source);
    hle_frame_trace("scanout", "%u %u source=%d", hle_frames_epoch(), c->swap_id, source);
    hle_hitch_pb_swap(c->swap_id);
    hle_hitch_frame(c->swap_id, HLE_FR_FLIP);   /* shown as it is set */
    hle_fe_commit();
    g_pd.kick_ns = hle_now_ns();
    g_pd.vis_unsent = false;
    hle_disp_present(c->swap_id);           /* applies once the back end writes it */
    g_pd.epoch++;
}

bool hle_pbd_flip_due(void)
{
    if (!g_pd.on || __atomic_load_n(&g_pd.pend_tail, __ATOMIC_ACQUIRE) ==
                    __atomic_load_n(&g_pd.pend_head, __ATOMIC_ACQUIRE)) {
        return false;
    }
    const int64_t t = __atomic_load_n(&g_pd.flipped_ns, __ATOMIC_RELAXED);
    return t && hle_now_ns() - t < 1000000000;
}

void hle_pbd_display(uint32_t pa, bool flip)
{
    if (!g_pd.on) {
        return;
    }
    if (flip || g_pd.swaps != g_pd.swaps_seen) {
        /* D3D's flip: its vblank handler presents. A swap waited for it when
         * the start was written (flip), or one came since the last start.
         * The decoder a frame ahead (the next swap in before this start)
         * made the second test miss the start of the frame after: that
         * presented the render target again, half drawn, as a frame of its
         * own (PGR2's menus every few seconds: a front the UI never shows). */
        g_pd.swaps_seen = g_pd.swaps;
        return;
    }
    uint32_t id = object_at(pa & 0x0FFFFFFFu);
    if (!id) {
        static unsigned s_logged;
        if (s_logged++ < 4) {
            hle_log("hakuX-hle-pb", "display start %08x: no render target there (not shown)", pa);
        }
        return;
    }
    /* the object shown, nothing new in it: the display already shows that
     * memory (a write of PCRTC_START's value again changes nothing). D3D
     * 3925's vblank handler writes it after a flip, and PGR1 once more:
     * each frame was presented twice. */
    const PbObj *o = obj_of(id);
    if (!rt_cpu_sync(id) && id == g_pd.shown_id && o && o->written == g_pd.shown_written) {
        g_pd.display_repeats++;
        return;
    }
    if (rtlog_on()) {
        hle_log("hakuX-hle-pb", "display %08x: shows %u after swap %llu (was %u)", pa, id,
                (unsigned long long)g_pd.swaps, g_pd.shown_id);
    }
    present_now(id, HLE_FRAME_GUEST);
    g_pd.pcrtc_presents++;
}

/* A swap whose flip came before it (hle_pb_flipped) and no flip since, the
 * title idle: the frame the console shows, presented (the newest such; the
 * ones before it go). Heroes draws its tutorial prompts once over the scene
 * and waits on a button: no flip came to present them. */
static bool present_flipped(void)
{
    const size_t n = ARRAY_SIZE(g_pd.pend);
    uint32_t tail = __atomic_load_n(&g_pd.pend_tail, __ATOMIC_ACQUIRE), take, id;
    do {
        const uint32_t head = __atomic_load_n(&g_pd.pend_head, __ATOMIC_ACQUIRE);
        take = head;
        for (uint32_t i = tail; i != head; i++) {
            if (g_pd.pend_flipped[i % n]) {
                take = i;
            }
        }
        if (take == head) {
            return false;
        }
        id = g_pd.pend[take % n];
    } while (!__atomic_compare_exchange_n(&g_pd.pend_tail, &tail, take + 1, false, __ATOMIC_ACQ_REL,
                                          __ATOMIC_ACQUIRE));
    __atomic_store_n(&g_pd.shown_ns, hle_now_ns(), __ATOMIC_RELAXED);
    hle_frame_trace("scanout_flipped", "%u %u", hle_frames_epoch(), id);
    hle_hitch_frame(id, HLE_FR_FLIP);
    hle_disp_present(id);
    if (g_pd.flipped_presents++ < 4) {
        hle_log("hakuX-hle-pb", "scanout: swap %u, flipped before it came, had no flip since: shown "
                "(first 4 logged)", id);
    }
    return true;
}

bool hle_pbd_scan_due(void)
{
    const int64_t shown = __atomic_load_n(&g_pd.shown_ns, __ATOMIC_RELAXED);
    const int64_t last_swap = __atomic_load_n(&g_pd.last_swap_ns, __ATOMIC_RELAXED);
    return g_pd.on && pb_scanout_due(hle_now_ns(), shown, last_swap);
}

void hle_pbd_scanout(void)
{
    if (rtlog_on() && g_pd.on) {
        static int64_t s_logged_for;        /* once an idle period */
        const PbObj *o = obj_of(g_pd.shown_id);
        if (s_logged_for != g_pd.shown_ns) {
            s_logged_for = g_pd.shown_ns;
            hle_log("hakuX-hle-pb", "scanout check: shown %u (%08x %ux%u) idle %lld ms, flips pending %u",
                    g_pd.shown_id, o ? o->d.pa : 0, o ? o->d.w : 0, o ? o->d.h : 0,
                    (long long)((hle_now_ns() - g_pd.shown_ns) / 1000000),
                    __atomic_load_n(&g_pd.pend_head, __ATOMIC_ACQUIRE) -
                        __atomic_load_n(&g_pd.pend_tail, __ATOMIC_ACQUIRE));
        }
    }
    if (!hle_pbd_scan_due()) {
        return;
    }
    if (present_flipped()) {
        return;
    }
    /* What the CPU wrote there (not a target the CPU uses from now on: its
     * unbinds aren't written back), or what the GPU drew there since it was
     * shown: front-buffer rendering, Conker's "Loading..." screen while its
     * level loads, drawn into the frame on screen with no flip). */
    uint32_t id = g_pd.shown_id;
    const int64_t last_swap = __atomic_load_n(&g_pd.last_swap_ns, __ATOMIC_RELAXED);
    if (pb_scanout_no_flip(hle_now_ns(), last_swap)) {
        /* Look up the live display address, including after a state load.
         * A full-frame CopyRects updates the target's write sequence. The
         * next VBlank picks up that copy, or the last of several copies. */
        const uint32_t front = object_at(hle_host_gpu_reg(NV_PCRTC_START) & 0x0FFFFFFFu);
        if (front) {
            id = front;
        }
    }
    const bool cpu = rt_cpu_upload(id, false);
    const PbObj *so = obj_of(id);
    const bool gpu = !cpu && so && so->written &&
        (id != g_pd.shown_id || so->written != g_pd.shown_written);
    if (!cpu && !gpu) {
        return;
    }
    /* swaps still waiting for their flip this long get none: D3D shows the
     * frame of a display mode change itself (AvSetDisplayMode with it, no
     * vblank flip), as Midtown Madness 3's last one before its loading
     * prompt. This present supersedes them; a late flip of one would bring
     * the older frame back. */
    uint32_t tail = __atomic_load_n(&g_pd.pend_tail, __ATOMIC_ACQUIRE);
    const uint32_t head = __atomic_load_n(&g_pd.pend_head, __ATOMIC_ACQUIRE);
    while (tail != head &&
           !__atomic_compare_exchange_n(&g_pd.pend_tail, &tail, head, false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
    }
    if (g_pd.scan_presents++ < 4) {
        hle_log("hakuX-hle-pb", "scanout: the %s wrote the frame on screen (%u) and the title doesn't "
                "flip: shown again (first 4 logged)", cpu ? "CPU" : "GPU", id);
    }
    present_now(id, HLE_FRAME_SCANOUT);
}

void hle_pbd_cpu_display(uint32_t pa)
{
    uint32_t pitch, xfmt, w, h, seq;
    unsigned hz;
    if (!g_pd.on) {
        return;
    }
    if (g_pd.device) {
        /* PersistDisplay selects a copy of the legal screen with
         * AvSetDisplayMode. Republic Commando reuses the previous framebuffer
         * as working memory while the copy is on screen. */
        const uint32_t id = object_at(pa & 0x0FFFFFFFu);
        PbObj *o = obj_of(id);
        const PbObj *shown = obj_of(g_pd.shown_id);
        if (o && shown && o->d.pa != shown->d.pa) {
            front_stale(rt_cpu_sync(id) ? NULL : o);
            present_now(id, HLE_FRAME_FORCED);
            hle_log("hakuX-hle-pb", "display mode: presenting framebuffer %08x (%ux%u)",
                    o->d.pa, o->d.w, o->d.h);
        }
        return;
    }
    hle_pb_display_mode_get(&pitch, &xfmt, &hz);
    if (!mode_size(0, &w, &h, &seq)) {
        hle_log("hakuX-hle-pb", "frame buffer %08x: no video mode it fits (pitch %u format %02x): not shown", pa,
                pitch, xfmt);
        return;
    }
    device(w, h);
    const uint32_t id = object(pa & 0x0FFFFFFFu, xfmt, pitch, w, h);
    PbObj *o = obj_of(id);
    if (!o) {
        return;
    }
    rt_upload(o, id, false);
    present_now(id, HLE_FRAME_FORCED);
    hle_log("hakuX-hle-pb", "frame buffer %08x %ux%u format %02x: the title draws it with the CPU (no GPU device), "
            "shown as written", pa, w, h, xfmt);
}

void hle_pbd_gamma(const uint8_t rgb[3][256])
{
    if (!g_pd.on) {
        return;
    }
    HleCmdGamma *c = begin(HLE_OP_GAMMA, sizeof(*c));
    c->immediate = 1;
    memcpy(c->rgb, rgb, sizeof(c->rgb));
    hle_fe_commit();
    static unsigned s_logged;
    if (s_logged++ < 4) {
        hle_log("hakuX-hle-pb", "gamma ramp r=%u,%u,%u,%u g=%u,%u b=%u,%u", rgb[0][0], rgb[0][64],
                rgb[0][128], rgb[0][255], rgb[1][128], rgb[1][255], rgb[2][128], rgb[2][255]);
    }
}

void hle_pbd_overlay(bool show)
{
    if (!g_pd.on || !g_pd.device) {
        return;
    }
    const uint32_t size_in = hle_host_gpu_reg(0x008928);
    const bool on = show && size_in != 0xFFFFFFFFu;
    uint32_t w = 0, h = 0, off = HLE_ARENA_FULL;
    int32_t src[4], dst[4];
    if (on) {
        const uint32_t base = hle_host_gpu_reg(0x008900), offset = hle_host_gpu_reg(0x008920);
        const uint32_t fmt = hle_host_gpu_reg(0x008958), pitch = fmt & 0x1FFF;
        const uint32_t pout = hle_host_gpu_reg(0x008948), sout = hle_host_gpu_reg(0x008950);
        const uint32_t ow = sout & 0xFFF, oh = (sout >> 16) & 0xFFF;
        uint32_t iw = size_in & 0x7FF, ih = (size_in >> 16) & 0x7FF;
        iw = MIN(iw, ow ? ow : iw);         /* larger than the output: capped, not scaled */
        ih = MIN(ih, oh ? oh : ih);
        /* a linear YUY2 (CR8YB8CB8YA8) or UYVY surface's header words */
        const uint32_t code = ((fmt >> 16) & 3) == 1 ? HLE_XFMT_YUY2 : HLE_XFMT_UYVY;
        const uint32_t h5[5] = { HLE_COMMON_TYPE_SURFACE | 1, (base + offset) & 0x0FFFFFFFu, 0,
                                 0x00010029u | code << 8,
                                 (MAX(iw, 1u) - 1) | (MAX(ih, 1u) - 1) << HLE_SIZE_HEIGHT_SHIFT |
                                     (MAX(pitch, 64u) / 64 - 1) << HLE_SIZE_PITCH_SHIFT };
        off = iw && ih ? hle_draw_overlay_upload(h5, &w, &h) : HLE_ARENA_FULL;
        src[0] = 0; src[1] = 0; src[2] = (int32_t)w; src[3] = (int32_t)h;
        dst[0] = (int32_t)(pout & 0xFFF);
        dst[1] = (int32_t)((pout >> 16) & 0xFFF);
        dst[2] = dst[0] + (int32_t)ow;
        dst[3] = dst[1] + (int32_t)oh;
    }
    if (!on && !g_pd.overlay_on) {
        return;
    }
    if (on && off == HLE_ARENA_FULL) {
        return;                             /* not shown this time (logged by the upload) */
    }
    HleCmdOverlay *c = begin(HLE_OP_OVERLAY, sizeof(*c));
    memset(c, 0, sizeof(*c));
    c->on = on;
    if (on) {
        c->arena_off = off;
        c->w = w;
        c->h = h;
        memcpy(c->src, src, sizeof(src));
        memcpy(c->dst, dst, sizeof(dst));
    }
    const HleSurfDesc *sd = g_pd.shown_id ? object_desc(g_pd.shown_id) : NULL;
    c->fb_w = sd ? sd->w : 640;
    c->fb_h = sd ? sd->h : 480;
    hle_fe_commit();
    g_pd.overlay_on = on;
    g_pd.overlays++;
    /* the overlay is scanned out with the frame on screen: a title that
     * plays a movie through it without flipping still shows it (as D3D
     * mode's UpdateOverlay does) */
    if (on && g_pd.shown_id && hle_now_ns() - g_pd.shown_ns > 50000000) {
        HleCmdSwap *s = begin(HLE_OP_SWAP, sizeof(*s));
        s->value = hle_fe_next_value();
        s->swap_id = ++g_pd.swap_ids;
        s->surf = g_pd.shown_id;
        s->dump_off = HLE_SWAP_NO_DUMP;
        shown_part(obj_of(g_pd.shown_id), g_pd.shown_ax, g_pd.shown_ay, &s->src_w, &s->src_h);
        hle_frames_producer(s->swap_id, HLE_FRAME_FORCED);
        hle_frame_trace("overlay_scanout", "%u %u", hle_frames_epoch(), s->swap_id);
        hle_hitch_pb_swap(s->swap_id);      /* a frame to the monitor, not a gap */
        hle_hitch_frame(s->swap_id, HLE_FR_FLIP);
        hle_fe_commit();
        hle_disp_present(s->swap_id);
        g_pd.epoch++;
    }
    static unsigned s_logged;
    if (s_logged++ < 4 || g_dlog_left > 0) {
        hle_log("hakuX-hle-pb", "overlay %s: %ux%u -> %d,%d-%d,%d", on ? "on" : "off", w, h,
                on ? dst[0] : 0, on ? dst[1] : 0, on ? dst[2] : 0, on ? dst[3] : 0);
    }
}

void hle_pb_flipped(uint32_t start)
{
    if (!g_pd.on) {
        return;
    }
    /* The display at the target being drawn: D3D's immediate flip, done by
     * its trap's handler before the frame's FLIP_INCREMENT_WRITE (Dungeons
     * & Dragons Heroes, Project Gotham Racing 2, Blinx). It still presents
     * the frame before, as below: the GPU here finishes a frame well after
     * the guest flips it, and that frame's lead keeps the cadence (shown at
     * their swaps, Blinx's 30 fps frames went on screen as each was written,
     * 9-14 ms on, and juddered). The swap that comes is marked flipped, for
     * when no flip follows it (hle_pbd_scanout). */
    const uint32_t pa = start & 0x0FFFFFFFu;
    if (pa && !scans_out(pa)) {
        const unsigned i = g_pd.next_scanout_pa++ % ARRAY_SIZE(g_pd.scanout_pa);
        __atomic_store_n(&g_pd.scanout_pa[i], pa, __ATOMIC_RELEASE);
    }
    if (pa && __atomic_load_n(&g_pd.ahead_pa, __ATOMIC_ACQUIRE) == pa) {
        __atomic_store_n(&g_pd.flipped_pa, pa, __ATOMIC_RELEASE);
    }
    /* the oldest swap waiting; hle_pbd_scanout may drop them meanwhile */
    uint32_t tail = __atomic_load_n(&g_pd.pend_tail, __ATOMIC_ACQUIRE), id;
    do {
        if (tail == __atomic_load_n(&g_pd.pend_head, __ATOMIC_ACQUIRE)) {
            return;                                 /* a flip of nothing we drew */
        }
        id = g_pd.pend[tail % ARRAY_SIZE(g_pd.pend)];
    } while (!__atomic_compare_exchange_n(&g_pd.pend_tail, &tail, tail + 1, false, __ATOMIC_ACQ_REL,
                                          __ATOMIC_ACQUIRE));
    __atomic_store_n(&g_pd.flipped_ns, hle_now_ns(), __ATOMIC_RELAXED);     /* once a frame */
    hle_frame_trace("guest_flip", "%u %u", hle_frames_epoch(), id);
    hle_hitch_frame(id, HLE_FR_FLIP);
    hle_disp_present(id);
    g_pd.shown++;
}

static uint64_t fnv64(const void *p, size_t n)
{
    const uint8_t *b = p;
    uint64_t h = 0xcbf29ce484222325ull;
    for (size_t i = 0; i < n; i++) {
        h = (h ^ b[i]) * 0x100000001b3ull;
    }
    return h;
}

/* The last slots hashed, per source (a program, the fixed-function key):
 * a draw's program is the same as the last one's almost always, and a
 * memcmp of its slots is cheaper than hashing them (Crimson Sea hashed
 * ~2300 programs a frame, ~4% of the decoder, with fnv64). */
typedef struct VshHash {
    uint32_t n;
    bool ok;
    uint64_t h;
    uint32_t pgen, start;               /* a program's: the memory and start it was read at */
    uint8_t slots[16 * HLE_VSH_MAX_SLOTS];
} VshHash;
static VshHash g_vh_prog, g_vh_ff;

/* Whether the back end has program h; if not, it is counted as sent. A
 * set: the list searched every draw was ~4000 long after a while. Full,
 * it starts over (the back end keeps them all: a few are sent again). */
static bool vsh_sent(uint64_t h)
{
    if (!h) {
        return false;                   /* the free mark: sent each time */
    }
    unsigned i = (unsigned)(h ^ h >> 29) & (SENT_SLOTS - 1);
    for (; g_pd.sent[i]; i = (i + 1) & (SENT_SLOTS - 1)) {
        if (g_pd.sent[i] == h) {
            return true;
        }
    }
    if (g_pd.nsent >= MAX_SENT) {
        memset(g_pd.sent, 0, sizeof(g_pd.sent));
        g_pd.nsent = 0;
        i = (unsigned)(h ^ h >> 29) & (SENT_SLOTS - 1);
    }
    g_pd.sent[i] = h;
    g_pd.nsent++;
    return false;
}

/* Program h (n slots) to the back end, once. */
static uint64_t vsh_put(uint64_t h, const void *slots, uint32_t n)
{
    if (vsh_sent(h)) {
        return h;
    }
    HleCmdVsh *c = begin(HLE_OP_VSH, sizeof(HleCmdVsh) + 16 * n);
    c->hash = h;
    c->nslots = n;
    memcpy(c + 1, slots, 16 * n);
    hle_fe_commit();
    return h;
}

/* n program slots (a program, or a fixed-function key) to the back end,
 * once: their hash (vc: the source's last, reused when the slots match). */
static uint64_t send_vsh(const void *slots, uint32_t n, VshHash *vc)
{
    uint64_t h;
    if (vc->ok && vc->n == n && !memcmp(vc->slots, slots, 16 * n)) {
        h = vc->h;
    } else {
        h = XXH3_64bits(slots, 16 * n);     /* fnv64's byte chain: ~2% of the decoder in Halo 2 */
        vc->ok = n <= HLE_VSH_MAX_SLOTS;
        if (vc->ok) {
            vc->n = n;
            vc->h = h;
            memcpy(vc->slots, slots, 16 * n);
        }
    }
    return vsh_put(h, slots, n);
}

static void vsh_forget(void)
{
    g_vh_prog.ok = g_vh_ff.ok = false;
}

/* The program from PROGRAM_START to its final instruction. */
static uint64_t program(void)
{
    uint32_t start = R(NV097_SET_TRANSFORM_PROGRAM_START);
    if (start >= HLE_VSH_MAX_SLOTS) {
        return 0;
    }
    /* no program memory written and the same start as the last draw's:
     * its program, its slots not compared again (up to 2 KB a draw) */
    VshHash *vc = &g_vh_prog;
    if (vc->ok && vc->pgen == g_pd.pgen && vc->start == start) {
        return vsh_put(vc->h, vc->slots, vc->n);
    }
    uint32_t n = 0;
    while (start + n < HLE_VSH_MAX_SLOTS) {
        n++;
        if (g_pd.pmem[start + n - 1][3] & 1) {      /* the final flag */
            break;
        }
    }
    const uint64_t h = send_vsh(g_pd.pmem[start], n, vc);
    vc->pgen = g_pd.pgen;
    vc->start = start;
    return h;
}

/* ---- the fixed-function vertex stage (shader/ffhw.h) ---- */

/* n method words from m on, as floats */
static void regs_f(float *out, uint32_t m, unsigned n)
{
    memcpy(out, &g_pd.r[m >> 2], 4 * n);
}

static uint8_t texgen_mode(uint32_t v)
{
    switch (v) {
    case 0x2400: return HLE_FFHW_TG_EYE;
    case 0x2401: return HLE_FFHW_TG_OBJECT;
    case 0x2402: return HLE_FFHW_TG_SPHERE;
    case 0x8512: return HLE_FFHW_TG_REFLECTION;
    case 0x8511: return HLE_FFHW_TG_NORMAL;
    default: return HLE_FFHW_TG_OFF;
    }
}

/* The fixed-function state as the methods left it: its key, sent as a
 * program's slots. */
static uint64_t ff_program(void)
{
    HleFfhwKey k;
    memset(&k, 0, sizeof(k));
    k.magic = HLE_FFHW_MAGIC;
    k.skin = R(0x0328) & 7;
    k.lighting = R(0x0314) & 1;
    k.normalize = R(0x03A4) & 1;
    uint32_t lc = R(0x0294);
    k.separate_spec = lc & 1;
    k.local_eye = (lc >> 16) & 1;
    k.alpha_mat_spec = (lc >> 17) & 1;
    k.specular = R(0x03B8) & 1;
    k.fog = R(0x02A4) ? (uint8_t)((R(0x02A0) & 7) + 1) : 0;
    uint32_t cm = R(0x0298);
    for (unsigned i = 0; i < 4; i++) {
        k.src[i] = (cm >> (2 * i)) & 3;
    }
    uint32_t le = R(0x03BC);
    for (unsigned i = 0; i < 8; i++) {
        k.light[i] = (le >> (2 * i)) & 3;
    }
    for (unsigned s = 0; s < 4; s++) {
        for (unsigned j = 0; j < 4; j++) {
            k.texgen[s][j] = texgen_mode(R(0x03C0 + 16 * s + 4 * j));
        }
        k.texmat |= (uint8_t)((R(0x0420 + 4 * s) & 1) << s);
    }
    k.points = R(0x0318) & 1;
    return send_vsh(&k, HLE_FFHW_SLOTS, &g_vh_ff);
}

/* Its constants (ffhw.h's layout) from the transform and lighting methods. */
static void ff_consts(float (*c)[4])
{
    memset(c, 0, HLE_VSH_CONSTANTS * 16);
    regs_f(c[HLE_FFHW_C_COMPOSITE], 0x0680, 16);
    regs_f(c[HLE_FFHW_C_MODELVIEW], 0x0480, 64);
    regs_f(c[HLE_FFHW_C_INVMODELVIEW], 0x0580, 64);
    regs_f(c[HLE_FFHW_C_TEXMAT], 0x06C0, 64);
    regs_f(c[HLE_FFHW_C_TEXGEN], 0x0840, 64);
    regs_f(c[HLE_FFHW_C_VPOFF], NV097_SET_VIEWPORT_OFFSET, 4);
    regs_f(c[HLE_FFHW_C_FOGPLANE], 0x09D0, 4);
    regs_f(c[HLE_FFHW_C_EYE], 0x0A50, 4);
    regs_f(c[HLE_FFHW_C_AMBIENT], 0x0A10, 3);
    regs_f(&c[HLE_FFHW_C_AMBIENT][3], 0x03B4, 1);
    regs_f(c[HLE_FFHW_C_EMISSION], 0x03A8, 3);
    float sp[6], spb[6];
    regs_f(sp, 0x09E0, 6);
    regs_f(spb, 0x1E28, 6);
    c[HLE_FFHW_C_PARAMS][0] = hle_ffhw_specular_power(sp);
    c[HLE_FFHW_C_PARAMS][1] = hle_ffhw_specular_power(spb);
    c[HLE_FFHW_C_PARAMS][2] = (R(0x043C) & 0x1FF) / 8.0f;
    regs_f(c[HLE_FFHW_C_POINT], 0x0A30, 8);
    for (unsigned i = 0; i < 8; i++) {
        float (*l)[4] = &c[HLE_FFHW_C_LIGHTS + HLE_FFHW_LIGHT_VEC4 * i];
        uint32_t b = 0x1000 + 128 * i;
        regs_f(l[HLE_FFHW_L_AMBIENT], b + 0x00, 3);
        regs_f(l[HLE_FFHW_L_DIFFUSE], b + 0x0C, 3);
        regs_f(l[HLE_FFHW_L_SPECULAR], b + 0x18, 3);
        regs_f(l[HLE_FFHW_L_RANGE], b + 0x24, 1);
        regs_f(l[HLE_FFHW_L_HALF], b + 0x28, 3);
        regs_f(l[HLE_FFHW_L_DIRECTION], b + 0x34, 3);
        regs_f(l[HLE_FFHW_L_FALLOFF], b + 0x40, 3);
        regs_f(l[HLE_FFHW_L_SPOT], b + 0x4C, 4);
        regs_f(l[HLE_FFHW_L_POSITION], b + 0x5C, 3);
        regs_f(l[HLE_FFHW_L_ATTENUATION], b + 0x68, 3);
    }
}

/* Bytes of one element of an NV2A vertex array format (type 3:0, size 7:4) */
static uint32_t attr_bytes(uint32_t fmt)
{
    uint32_t type = fmt & 0xF, size = (fmt >> 4) & 0xF;
    switch (type) {
    case 0: case 4: return size;            /* UB_D3D, UB_OGL */
    case 1: case 5: return 2 * size;        /* S1, S32K */
    case 2: return 4 * size;                /* F */
    case 6: return 4 * size;                /* CMP: three in a word */
    default: return 4 * size;
    }
}

/* ---- 2D blits ---- */

/* A 2D blit specifies a linear row pitch and pixel size. Prefer the image
 * with that layout when a later render target aliases the same address. */
static uint32_t object_for_view(uint32_t pa, HleTexView view)
{
    const PbObj *best = NULL, *latest = NULL;
    HleTexView best_view = { 0 };
    const bool trace = view.pitch && g_hle.title.xbe.title_id == 0x54510018u;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        const PbObj *o = &g_pd.objs[i];
        const HleFmtInfo *oi = o->d.pa == pa && !o->cube && !o->tex_view ? hle_fmt_info(o->d.xfmt) : NULL;
        if (!oi || (oi->flags & HLE_FI_DEPTH)) {
            continue;
        }
        const HleTexView candidate = { o->d.pitch, o->d.w, o->d.h, oi->bpp };
        if (!best || hle_tex_view_prefer(view, candidate, o->bound, best_view, best->bound)) {
            best = o;
            best_view = candidate;
        }
        if (trace && (!latest || o->bound > latest->bound)) {
            latest = o;
        }
    }
    if (latest && latest != best) {
        static unsigned logged;
        if (logged < 8) {
            logged++;
            hle_log("hakuX-hle-pb", "blit alias %08x: pitch %u bpp %u selected surface %u over %u (pitch %u)",
                    pa, view.pitch, view.bpp, best->id, latest->id, latest->d.pitch);
        }
    }
    return best ? best->id : 0;
}

static uint32_t object_at(uint32_t pa)
{
    return object_for_view(pa, (HleTexView){ 0 });
}

/* A colour target whose memory is exactly face f of a cube (w x w texels
 * of bytes each at pa + f * stride): swizzled, or linear rows of w. */
static bool face_target(const PbObj *o, uint32_t pa, uint32_t w, uint32_t bytes)
{
    const HleFmtInfo *oi = !o->cube && !o->tex_view && !o->d.parent &&
                           o->d.pa == pa && o->d.w == w && o->d.h == w ?
                           hle_fmt_info(o->d.xfmt) : NULL;
    return oi && !(oi->flags & (HLE_FI_DEPTH | HLE_FI_DXT)) && oi->bpp / 8 == bytes &&
           (!o->d.pitch || o->d.pitch == w * bytes);
}

/* A cube texture (format code, w x w) over the memory of six face targets
 * (pa + face * stride): an image of its own whose faces those targets
 * become, views into it (as D3D mode's cube render targets), so what the
 * faces render is what the cube samples. Every target over a face's memory
 * becomes its view, whatever its layout, as a 2D texture over a target's
 * memory samples its image (texture). Made once; 0 when a face has no
 * target. Forza renders its cars' reflection cube this way; sampled as
 * face 0's 2D image, the cars' glass and roofs came out white. Sega GT
 * 2002's sun cube for its cars' highlights is cleared black each frame
 * through linear targets (five faces) and its sun drawn into the sixth
 * swizzled: with swizzled faces only, no cube, and the cars were white. */
static uint32_t cube_of_targets(uint32_t pa, uint32_t code, uint32_t w, uint32_t stride)
{
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        if (g_pd.objs[i].cube && g_pd.objs[i].d.pa == pa && g_pd.objs[i].d.w == w) {
            g_pd.objs[i].cube_used_swap = g_pd.swaps;
            return g_pd.objs[i].id;
        }
    }
    const HleFmtInfo *fi = hle_fmt_info(code);
    const uint32_t bytes = fi ? fi->bpp / 8 : 0;
    uint32_t xfmt = 0;  /* a target's: one the GPU renders (the texture's may not be, A4R4G4B4) */
    for (unsigned f = 0; f < 6; f++) {
        bool found = false;
        for (unsigned i = 0; i < g_pd.nobjs && !found; i++) {
            found = face_target(&g_pd.objs[i], pa + f * stride, w, bytes);
            if (found && !f) {
                xfmt = g_pd.objs[i].d.xfmt;
            }
        }
        if (!found) {
            return 0;
        }
    }
    PbObj *c;
    if (g_pd.nobjs < MAX_OBJS) {
        c = &g_pd.objs[g_pd.nobjs++];
    } else {
        c = evict_slot(pa, pa + 6 * stride);
        if (!c) {
            return 0;
        }
        destroy_object(c->id);
    }
    memset(c, 0, sizeof(*c));
    c->id = g_pd.next_id++;
    c->cube = true;
    c->cube_used_swap = g_pd.swaps;
    c->d = (HleSurfDesc){ .id = c->id, .xfmt = xfmt, .w = w, .h = w, .pa = pa, .levels = 1, .faces = 6 };
    HleCmdObj *oc = begin(HLE_OP_OBJ_CREATE, sizeof(*oc));
    oc->s = c->d;
    hle_fe_commit();
    for (unsigned f = 0; f < 6; f++) {
        uint32_t old_ids[MAX_OBJS], old_count = 0;
        uint32_t newest_old = 0, newest_view = 0;
        uint64_t newest_write = 0;
        for (unsigned i = 0; i < g_pd.nobjs; i++) {
            PbObj *o = &g_pd.objs[i];
            if (!face_target(o, pa + f * stride, w, bytes)) {
                continue;
            }
            const uint32_t old_id = o->id;
            old_ids[old_count++] = old_id;
            o->id = g_pd.next_id++;
            o->d.id = o->id;
            o->d.parent = c->id;
            o->d.face = (uint16_t)f;
            o->d.levels = 1;
            o->d.faces = 1;
            HleCmdObj *v = begin(HLE_OP_OBJ_CREATE, sizeof(*v));
            v->s = o->d;
            hle_fe_commit();
            if (o->written > newest_write) {
                newest_write = o->written;
                newest_old = old_id;
                newest_view = o->id;
            }
            if (g_pd.rt == old_id) {
                g_pd.rt = 0;                /* bound again at the next draw */
                g_pd.rt_obj = NULL;
                g_pd.rt_dirty = true;
            }
            if (g_pd.made == old_id) {
                g_pd.made = o->id;
            }
            if (g_pd.frame_rt == old_id) {
                g_pd.frame_rt = o->id;
            }
            if (g_pd.shown_id == old_id) {
                g_pd.shown_id = o->id;
            }
        }
        /* The guest may have rendered all faces before sampling the cube. */
        if (newest_old) {
            copy_object(newest_old, newest_view, w, w);
        }
        for (unsigned i = 0; i < old_count; i++) {
            destroy_object(old_ids[i]);
        }
    }
    hle_log("hakuX-hle-pb", "cube %u: %ux%u at %08x (face stride %x) from its face targets", c->id,
            w, w, pa, stride);
    return c->id;
}

static const HleSurfDesc *object_desc(uint32_t id)
{
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        if (g_pd.objs[i].id == id) {
            return &g_pd.objs[i].d;
        }
    }
    return NULL;
}

void hle_pbd_blit_begin(uint32_t sbase, uint32_t sp, uint32_t dbase, uint32_t dp, uint32_t bpp)
{
    if (!g_pd.on || !g_pd.device) {
        return;
    }
    rt_cpu_sync(object_for_view(sbase, (HleTexView){ .pitch = sp, .bpp = bpp * 8 }));
    rt_cpu_sync(object_for_view(dbase, (HleTexView){ .pitch = dp, .bpp = bpp * 8 }));
}

void hle_pbd_blit(uint32_t sbase, uint32_t sp, uint32_t dbase, uint32_t dp, uint32_t bpp,
                  uint32_t ix, uint32_t iy, uint32_t ox, uint32_t oy, uint32_t w, uint32_t h)
{
    if (!g_pd.on || !g_pd.device) {
        return;
    }
    uint32_t src = object_for_view(sbase, (HleTexView){ .pitch = sp, .bpp = bpp * 8 });
    const HleTexView dst_view = { dp, ox + w, oy + h, bpp * 8 };
    uint32_t dst = object_for_view(dbase, dst_view);
    if (g_dlog_left > 0) {
        hle_log("hakuX-hle-pb", "blit %08x/%u -> %08x/%u bpp %u %ux%u from %u,%u to %u,%u objects %u -> %u",
                sbase, sp, dbase, dp, bpp, w, h, ix, iy, ox, oy, src, dst);
    }
    if (src) {
        /* from a render target: the GPU's copy, into an image of the
         * destination's memory (made with the source's format), which a
         * texture over that memory then samples */
        const HleSurfDesc *sd = object_desc(src), *dd = object_desc(dst);
        const HleFmtInfo *df = dd ? hle_fmt_info(dd->xfmt) : NULL;
        const HleTexView existing = { dd ? dd->pitch : 0, dd ? dd->w : 0,
                                      dd ? dd->h : 0, df ? df->bpp : 0 };
        /* Sharing a base address does not make an image the blit's destination.
         * Tomb Raider's full-frame copy reuses a 128x128 shadow map's memory.
         * Copying into that image clips most of the reflection away. */
        if (sd && dp && bpp && !hle_tex_view_fits(dst_view, existing)) {
            const uint32_t old_dst = dst;
            dst = object(dbase, sd->xfmt, dp, MAX(dp / bpp, ox + w), oy + h);
            if (rtlog_on()) {
                hle_log("hakuX-hle-pb", "blit destination %08x pitch %u: incompatible image %u, using %u for %ux%u",
                        dbase, dp, old_dst, dst, ox + w, oy + h);
            }
        }
        if (!dst || dst == src) {
            return;
        }
        HleCmdCopy *c = begin(HLE_OP_COPY, sizeof(*c));
        c->src = src;
        c->dst = dst;
        c->nrects = 1;
        c->rect[0] = (HleRect){ (int32_t)ix, (int32_t)iy, (int32_t)(ix + w), (int32_t)(iy + h) };
        c->x[0] = (int32_t)ox;
        c->y[0] = (int32_t)oy;
        hle_fe_commit();
        /* the blit's rows in memory are the source's stale ones, not the
         * CPU's: the image holds the copy. Otogi 2 blits its blur target
         * back over the blur's source between passes, and copies its frame
         * for the colour passes: both took the memory's rows over the
         * copies, and its glow drew black. */
    } else if (dst) {
        /* into a render target from memory: its rows, as copied, uploaded */
        const HleRect r = { (int32_t)ox, (int32_t)oy, (int32_t)(ox + w), (int32_t)(oy + h) };
        const int32_t pt[1][2] = { { (int32_t)ox, (int32_t)oy } };
        hle_res_upload(dst, dbase, dp, 1, &r, pt);
    }
    PbObj *dd = obj_of(dst);
    if (dd) {
        /* blit_begin synced earlier CPU writes; this blit's rows are now
         * in the image (a copy or an upload). Consume their dirty state in
         * both cases. Without imported RAM the upload snapshots its rows
         * into the arena and does not arm a guest-memory read barrier, so
         * it leaves the CPU blit's dirty pages behind. A later decoder
         * boundary then uploads the stale memory over intervening draws:
         * Syberia's background erased parts of its 3D characters and menu.
         * Refresh the edge hashes too, as rt_cpu_upload does. */
        if (dd->d.pitch) {
            hle_mem_written(dd->d.pa, dd->d.pitch * dd->d.h);
            obj_edges_set(dd);
        }
        dd->written = ++g_pd.wseq;
        dd->written_rows = MAX(dd->written_rows, MIN(oy + h, dd->d.h));
    }
}

/* ---- textures ---- */

static uint32_t hash32(const void *p, size_t n)
{
    return (uint32_t)XXH3_64bits(p, n);
}

/* skipped draws by reason (debug: the log line) */
enum {
    SK_EMIT_ARENA,
    SK_DRAW_IMM_ARENA,
    SK_DRAW_INLINE_ARENA,
    SK_DRAW_ARRAYS_SPAN,
    SK_DRAW_ARRAYS_ARENA,
    SK_DRAW_ARRAYS_ARENA2,
    SK_DRAW_EMPTY,
    SK_DRAW_NO_TARGET,
    SK_N
};
static const char *const k_skip_name[SK_N] = {
    "emit_arena",
    "draw_imm_arena",
    "draw_inline_arena",
    "draw_arrays_span",
    "draw_arrays_arena",
    "draw_arrays_arena2",
    "draw_empty",
    "draw_no_target",
};
static uint64_t g_skips[SK_N];

static void skip(unsigned why)
{
    g_pd.skipped++;
    g_skips[why]++;
}

void hle_pbd_skip_reasons(char *buf, size_t len)
{
    size_t o = 0;
    buf[0] = 0;
    for (unsigned i = 0; i < SK_N && o < len; i++) {
        if (g_skips[i]) {
            o += (size_t)snprintf(buf + o, len - o, " %s=%llu", k_skip_name[i],
                                  (unsigned long long)g_skips[i]);
        }
    }
}

/* Every texture forgotten (the table full): their images go. */
static void tex_flush(void)
{
    for (unsigned i = 0; i < TEX_SLOTS; i++) {
        if (g_pd.tex[i].id) {
            HleCmdObjDestroy *x = begin(HLE_OP_OBJ_DESTROY, sizeof(*x));
            x->after = 0;
            x->id = g_pd.tex[i].id;
            hle_fe_commit();
        }
    }
    memset(g_pd.tex, 0, TEX_SLOTS * sizeof(PbTex));
    g_pd.ntex = 0;
    g_pd.tex_flushes++;
}

static int cmp_u64(const void *a, const void *b)
{
    uint64_t x = *(const uint64_t *)a, y = *(const uint64_t *)b;
    return x < y ? -1 : x > y;
}

/* The table full: the quarter of its textures checked longest ago go, their
 * images with them, and the rest are placed again (open addressing has no
 * deletion). Keys of memory a title has reused piled up until every texture
 * went at once, and the working set was defined again over the next frames.
 * None checked this epoch goes: the draw being built may hold its id. */
static void tex_evict(void)
{
    static uint64_t when[TEX_SLOTS];
    static PbTex keep[TEX_SLOTS];
    unsigned n = 0, nkeep = 0;
    for (unsigned i = 0; i < TEX_SLOTS; i++) {
        if (g_pd.tex[i].id) {
            when[n++] = g_pd.tex[i].checked;
        }
    }
    qsort(when, n, sizeof(when[0]), cmp_u64);
    /* a quarter: all checked before the cut, and as many checked at it as
     * that leaves room for (a scene's textures all checked at one epoch) */
    const uint64_t cut = when[n / 4];
    unsigned ties = n / 4;
    for (unsigned i = 0; when[i] < cut; i++) {
        ties--;
    }
    for (unsigned i = 0; i < TEX_SLOTS; i++) {
        PbTex *t = &g_pd.tex[i];
        if (!t->id) {
            continue;
        }
        bool go = t->checked != g_pd.epoch && (t->checked < cut || (t->checked == cut && ties));
        ties -= go && t->checked == cut;
        if (!go) {
            keep[nkeep++] = *t;
            continue;
        }
        HleCmdObjDestroy *x = begin(HLE_OP_OBJ_DESTROY, sizeof(*x));
        x->after = 0;
        x->id = t->id;
        hle_fe_commit();
    }
    if (nkeep == n) {
        tex_flush();                    /* all of them checked this epoch */
        return;
    }
    memset(g_pd.tex, 0, TEX_SLOTS * sizeof(PbTex));
    for (unsigned i = 0; i < nkeep; i++) {
        uint32_t h = hash32(keep[i].key, sizeof(keep[i].key)) % TEX_SLOTS;
        while (g_pd.tex[h].id) {
            h = (h + 1) % TEX_SLOTS;
        }
        g_pd.tex[h] = keep[i];
    }
    g_pd.ntex = nkeep;
    hle_log("hakuX-hle-pb", "textures: table full, the %u checked longest ago dropped (%u kept)", n - nkeep,
            nkeep);
}

/* A 32-bit linear colour texture (w x h at pa, channels from the depth
 * word's bytes as map says) over a D24S8 target's memory reads the target's
 * depth words, as the NV2A's memory holds them (Conker's glow mask: its
 * depth buffer as R8G8B8A8, stencil in alpha). Its own image, converted from
 * the depth image before each draw that samples it (the back end skips an
 * unchanged one); 0 when no such target is there. xfmt: the texture's
 * format, 32-bit, or LIN_L16 twice the target's width (map[0] =
 * HLE_ZREAD_HALVES): Midtown Madness 3 reads its depth buffer as 1280 x 480
 * L16, the words' upper halves its depth's top 16 bits, into the alpha its
 * sky dome blends in by (DST_ALPHA); read from memory the GPU never wrote,
 * the alpha stayed 0 and the sky was the clear colour. */
static uint32_t zread(uint32_t pa, uint32_t w, uint32_t h, uint32_t pitch, const uint8_t map[4], uint32_t xfmt)
{
    const bool halves = map[0] == HLE_ZREAD_HALVES;
    const uint32_t row_bytes = w * (halves ? 2u : 4u);
    pitch = MAX(pitch, row_bytes);
    /* hle_res_upload stages full rows, including their padding. */
    if (!w || !h || (uint64_t)pa + (uint64_t)pitch * h > hle_ram_size()) {
        return 0;
    }
    const PbObj *src = NULL;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        const PbObj *o = &g_pd.objs[i];
        if (o->d.pa == pa && o->d.w * (halves ? 2 : 1) == w && o->d.h == h &&
            (o->d.xfmt == HLE_XFMT_D24S8 || o->d.xfmt == HLE_XFMT_LIN_D24S8) &&
            (!src || o->bound > src->bound)) {
            src = o;
        }
    }
    if (!src) {
        return 0;
    }
    /* the memory's last writer: a colour target bound there after the depth
     * buffer holds the texels the texture reads. Oddworld copies its scene
     * into a 640 x 480 colour target and binds the same memory as a depth
     * buffer for a later pass; its composite then sampled that pass's depth
     * (cleared: 0xFFFFFF00, yellow as A8R8G8B8) instead of the scene, and the
     * frame went yellow behind the level's loading hint. Or one written
     * there since the depth buffer last was (a draw, clear or blit): Splinter
     * Cell Chaos Theory's thermal vision blits its frame over its depth
     * buffer and shimmers it from there; the depth's bytes came out as
     * green / yellow / red contour bands. That target's texels are read in
     * the texture's byte order (tex_order: Mercenaries' sky) */
    for (unsigned k = 0; k < g_pd.nobjs; k++) {
        const PbObj *o = &g_pd.objs[k];
        const HleFmtInfo *oi = o->d.pa == pa && !o->cube && !o->tex_view &&
                               (o->bound > src->bound || o->written > src->written) ?
                               hle_fmt_info(o->d.xfmt) : NULL;
        if (oi && !(oi->flags & HLE_FI_DEPTH)) {
            return 0;
        }
    }
    unsigned i = 0;
    while (i < g_pd.nzr && !(g_pd.zr[i].pa == pa && g_pd.zr[i].w == w && g_pd.zr[i].h == h &&
                             g_pd.zr[i].pitch == pitch && g_pd.zr[i].xfmt == xfmt)) {
        i++;
    }
    const bool fresh = i == g_pd.nzr;
    if (fresh) {
        if (g_pd.nzr == MAX_ZREADS) {
            i = (unsigned)(g_pd.binds % MAX_ZREADS);  /* one replaced */
            HleCmdObjDestroy *x = begin(HLE_OP_OBJ_DESTROY, sizeof(*x));
            x->after = 0;
            x->id = g_pd.zr[i].id;
            hle_fe_commit();
        } else {
            g_pd.nzr++;
        }
        g_pd.zr[i].id = g_pd.next_id++;
        g_pd.zr[i].pa = pa;
        g_pd.zr[i].w = w;
        g_pd.zr[i].h = h;
        g_pd.zr[i].pitch = pitch;
        g_pd.zr[i].xfmt = xfmt;
        HleCmdObj *c = begin(HLE_OP_OBJ_CREATE, sizeof(*c));
        memset(c, 0, sizeof(*c));
        c->s = (HleSurfDesc){ .id = g_pd.zr[i].id, .xfmt = halves ? xfmt : HLE_XFMT_LIN_A8R8G8B8,
                              .w = w, .h = h, .pa = pa, .pitch = pitch, .levels = 1, .faces = 1 };
        hle_fe_commit();
        hle_log("hakuX-hle-pb", "texture %08x (%ux%u pitch %u) reads depth target %u", pa, w, h, pitch, src->id);
    }
    /* What the CPU wrote into the memory since is the memory's now: its rows
     * go into the texture's image, and the back end converts the depth image
     * again only once the depth buffer is written after them (cmd_zread).
     * Splinter Cell Chaos Theory draws its boot and loading pictures from its
     * depth buffer's memory, written on the CPU: converted from the cleared
     * depth image instead, they were 0xFFFFFF00, a yellow screen). Max Payne 2's
     * widescreen videos use padded rows in the same memory. */
    {
        const uint32_t len = pitch * (h - 1) + row_bytes;
        if (fresh ? hle_mem_written(pa, len) : span_written(pa, len, g_pd.zr[i].edge_hash)) {
            const HleRect r = { 0, 0, (int32_t)w, (int32_t)h };
            const int32_t pt[1][2] = { { 0, 0 } };
            hle_res_upload(g_pd.zr[i].id, pa, pitch, 1, &r, pt);
            if (g_pd.zr_uploads++ < 8) {
                hle_log("hakuX-hle-pb", "texture %08x over depth target %u: the CPU's writes (%ux%u, "
                        "first 8 logged)", pa, src->id, w, h);
            }
            span_edges_set(pa, len, g_pd.zr[i].edge_hash);
        } else if (fresh) {
            span_edges_set(pa, len, g_pd.zr[i].edge_hash);
        }
    }
    g_pd.zr[i].src = src->id;
    HleCmdZRead *z = begin(HLE_OP_ZREAD, sizeof(*z));
    z->dst = g_pd.zr[i].id;
    z->src = src->id;
    memcpy(z->map, map, 4);
    hle_fe_commit();
    return g_pd.zr[i].id;
}

/* A texture's span starts and ends inside pages it may share with other
 * data the CPU rewrites (dynamic vertices, other resources). Checked by the
 * pages' dirty bits alone, at every use, such a page was write-protected
 * again by each draw and written by the CPU before the next: a host fault a
 * page a draw and the texture defined (uploaded) again each time; Burnout 3
 * redefined ~90 textures a frame and took ~14k faults a second. Instead the
 * pages wholly inside the span count by their dirty bits; the first and last
 * by the span's bytes on them against their hashes at definition. A dirty
 * edge page is left writable (no fault per write), and its bytes compared at
 * each use: XXH3 (NEON), as a serial multiply chain they were ~22% of the
 * decoder in a Burnout 3 race. */
static uint64_t span_hash(uint32_t pa, uint32_t len)
{
    const uint8_t *m = hle_pa_ptr(pa, len);
    return m ? XXH3_64bits(m, len) : 0;
}

static void tex_snapshot(PbTex *t)
{
    const uint32_t lo = t->pa, hi = lo + t->bytes, p0 = lo & ~4095u, pl = (hi - 1) & ~4095u;
    t->writes = hle_mem_write_stamp(lo, t->bytes);
    t->edge_hash[0] = span_hash(lo, MIN(hi, p0 + 4096) - lo);
    t->edge_hash[1] = pl != p0 ? span_hash(pl, hi - pl) : 0;
}

static bool edge_dirty(uint32_t page)
{
    return hle_host_mem_dirty((uint32_t)(hle_ram_addr_base() + page));
}

static bool tex_written(PbTex *t)
{
    if (!t->bytes) {
        return false;
    }
    const uint32_t lo = t->pa, hi = lo + t->bytes, p0 = lo & ~4095u, pl = (hi - 1) & ~4095u;
    const bool mid = pl > p0 + 4096 && hle_mem_written(p0 + 4096, pl - p0 - 4096);
    /* Another resource can consume the dirty bits. Keep each texture's
     * own snapshot of the write counts. Hash just the bytes on shared pages. */
    const bool edge0 = edge_dirty(p0), edgel = pl != p0 && edge_dirty(pl);
    const HleMemWriteStamp writes = hle_mem_write_stamp(lo, t->bytes);
    const bool first = (edge0 || writes.first != t->writes.first) &&
                       span_hash(lo, MIN(hi, p0 + 4096) - lo) != t->edge_hash[0];
    const bool last = pl != p0 && (edgel || writes.last != t->writes.last) &&
                      span_hash(pl, hi - pl) != t->edge_hash[1];
    if (mid || writes.middle != t->writes.middle || first || last) {
        if (!mid && !edge0 && !edgel) {
            static unsigned logged;
            if (logged < 8) {
                logged++;
                hle_log("hakuX-hle-pb", "texture %08x+%u changed after dirty bits were consumed", lo, t->bytes);
            }
        }
        return true;
    }
    t->writes = writes;
    return false;
}

/* Palettes hashed, by address (direct-mapped), their bytes kept for the
 * compare: equal bytes, equal hash. A palette was hashed for each draw of
 * each paletted stage (128 rounds of multiplies; Crimson Sea ~4% of the
 * decoder); one entry per stage missed, its stages switching palettes
 * from draw to draw. */
#define PAL_HASHES 64u
typedef struct PalHash {
    bool ok;
    uint32_t pa, n, hash;
    uint8_t bytes[4 * 256];
} PalHash;
static PalHash g_pal_hash[PAL_HASHES];

/* A linear texture over memory a colour target with its pitch and texel size
 * covers from an earlier address (a part of it, past its first row or texel):
 * that part of the target, copied by the GPU into the texture's image (the
 * object there, dst, else a new one) when the target was drawn after the
 * image was last written, before the draw that samples it (the NV2A reads
 * the memory before the draw writes it). Breakdown draws its 640 x 448 scene
 * at row 16 of a 640 x 480 frame buffer, into a target of its own there or
 * the frame buffer clipped to it, and samples it from row 16 for its post
 * pass: from memory, which holds nothing the GPU drew, or the target there
 * not drawn this frame, the pass painted the scene black under its HUD. 0:
 * no such target. */
static uint32_t target_part(uint32_t pa, uint32_t code, const HleFmtInfo *fi, uint32_t pitch,
                            uint32_t w, uint32_t h, PbObj *dst)
{
    PbObj *src = NULL;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        PbObj *o = &g_pd.objs[i];
        const HleFmtInfo *oi = !o->cube && !o->tex_view && o->d.pitch == pitch && !o->d.parent ? hle_fmt_info(o->d.xfmt) : NULL;
        if (oi && !(oi->flags & HLE_FI_DEPTH) && oi->bpp == fi->bpp && o->d.pa < pa &&
            pa - o->d.pa < pitch * o->d.h && (!src || o->written > src->written)) {
            src = o;
        }
    }
    const uint32_t bytes = fi->bpp / 8, rel = src ? pa - src->d.pa : 0;
    const uint32_t x = bytes ? rel % pitch / bytes : 0, y = src ? rel / pitch : 0;
    if (!src || !bytes || rel % pitch % bytes || x + w > src->d.w || y + h > src->d.h || !src->written ||
        (dst && src->written <= dst->written)) {
        return dst ? dst->id : 0;           /* the image there is the newer */
    }
    if (!dst) {
        dst = obj_of(object(pa, code, pitch, w, h));
        if (!dst || dst == src) {
            return 0;
        }
    }
    rt_cpu_sync(src->id);
    HleCmdCopy *c = begin(HLE_OP_COPY, sizeof(*c));
    memset(c, 0, sizeof(*c));
    c->src = src->id;
    c->dst = dst->id;
    c->nrects = 1;
    c->rect[0] = (HleRect){ (int32_t)x, (int32_t)y, (int32_t)(x + w), (int32_t)(y + h) };
    hle_fe_commit();
    hle_mem_written(pa, pitch * h);         /* the image holds the copy, not the memory */
    dst->written = ++g_pd.wseq;
    dst->written_rows = MAX(dst->written_rows, MIN(h, dst->d.h));
    return dst->id;
}

/* The row pitch may include columns outside a linear texture's IMAGE_RECT.
 * Sampling the full target lets blur taps read that padding instead of the
 * texture's border (Sands of Time: 40/20/10-wide bloom in 48/32/16-wide rows).
 * Keep the target intact; cache a GPU copy with the exact sampling bounds.
 * These copies never write guest RAM or supersede the original target. */
static uint32_t copy_texture_view(PbObj *src, HleTexView view, uint32_t pa, uint32_t x, uint32_t y,
                                  uint64_t written)
{
    const uint32_t src_id = src->id;
    const uint32_t src_w = src->d.w, src_h = src->d.h;
    const uint64_t bound = src->bound;
    g_pd.made = src_id;                     /* do not evict the source while making its copy */
    const uint32_t id = object_sized(pa, src->d.xfmt, view.pitch, view.w, view.h, true);
    PbObj *dst = obj_of(id);
    if (!dst) return 0;
    dst->view_draw = g_pd.draws + 1;
    dst->bound = bound;
    if (dst->view_src != src_id || dst->view_seq != written) {
        HleCmdCopy *c = begin(HLE_OP_COPY, sizeof(*c));
        memset(c, 0, sizeof(*c));
        c->src = src_id;
        c->dst = id;
        c->nrects = 1;
        c->rect[0] = (HleRect){ (int32_t)x, (int32_t)y, (int32_t)(x + view.w), (int32_t)(y + view.h) };
        hle_fe_commit();
        if (!x && !y && !dst->view_src) {
            static unsigned logged;
            if (logged++ < 8) {
                hle_log("hakuX-hle-pb", "texture bounds: %u %ux%u -> %u %ux%u (pitch %u)",
                        src_id, src_w, src_h, id, view.w, view.h, view.pitch);
            }
        }
        dst->view_src = src_id;
        dst->view_seq = written;
    }
    return id;
}

static uint32_t texture_bounds(PbObj *src, HleTexView view)
{
    if (!src) return 0;
    const uint32_t src_id = src->id;
    const HleFmtInfo *fi = hle_fmt_info(src->d.xfmt);
    const HleTexView target = { src->d.pitch, src->d.w, src->d.h, fi ? fi->bpp : 0 };
    if (!hle_tex_view_needs_crop(view, target)) return src_id;
    const uint32_t id = copy_texture_view(src, view, src->d.pa, 0, 0, src->written);
    return id ? id : src_id;
}

/* The Two Thrones places its reduced glow images inside a colour target.
 * Older full-size surfaces share their starting addresses. Take the small
 * rectangle from the newer atlas before checking those surfaces for CPU
 * uploads, including when the game switches targets to composite the glow. */
static uint32_t two_thrones_glow_view(uint32_t pa, uint32_t format, HleTexView view, const PbObj *exact,
                                      uint64_t written_before_draw, uint32_t rows_before_draw)
{
    if (g_hle.title.xbe.title_id != 0x55530058u || format != HLE_XFMT_LIN_A8R8G8B8 ||
        !exact || exact->d.xfmt != format || view.pitch != 2560 || exact->d.pitch != view.pitch ||
        exact->d.w != 640 || exact->d.h != 480) {
        return 0;
    }
    const uint32_t row = view.w == 160 && view.h == 120 ? 240 : view.w == 80 && view.h == 60 ? 360 : 0;
    const uint32_t offset = row * view.pitch;
    if (!row || pa < offset) {
        return 0;
    }
    PbObj *atlas = NULL;
    uint64_t newest = exact->written;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        PbObj *o = &g_pd.objs[i];
        if (o->d.pa != pa - offset || o->d.xfmt != format || o->d.pitch != view.pitch ||
            o->d.w != 640 || o->d.h != 480 || o->cube || o->tex_view || o->d.parent) {
            continue;
        }
        const uint64_t written = o == g_pd.rt_obj ? written_before_draw : o->written;
        const uint32_t rows = o == g_pd.rt_obj ? rows_before_draw : o->written_rows;
        if (written > newest && rows >= row + view.h) {
            atlas = o;
            newest = written;
        }
    }
    if (!atlas) return 0;
    const bool compositing = atlas != g_pd.rt_obj;
    const uint32_t id = copy_texture_view(atlas, view, pa, 0, row, newest);
    if (id) {
        static unsigned logged[2];
        if (logged[compositing] < 4) {
            logged[compositing]++;
            hle_log("hakuX-hle-pb", "The Two Thrones: glow atlas row %u -> texture %u (%s)", row, id,
                    compositing ? "composition target" : "atlas pass");
        }
    }
    return id;
}

/* The texture stage s samples: the object id, 0 if it can't be drawn;
 * *unset when the stage has none (CONTROL0 disabled), *lin when its format
 * is linear (sampled by texel coordinates). */
static uint32_t texture(unsigned s, bool *unset, bool *lin, uint64_t rt_written, uint32_t rt_rows)
{
    uint32_t b = 64 * s;
    *unset = false;
    *lin = false;
    if (!(R(NV097_SET_TEXTURE_CONTROL0 + b) & 0x40000000u)) {
        *unset = true;
        return 0;
    }
    uint32_t off = R(NV097_SET_TEXTURE_OFFSET + b), fmt = R(NV097_SET_TEXTURE_FORMAT + b);
    uint32_t code = HLE_FMT_CODE(fmt), size = 0, pa = off & 0x0FFFFFFFu;
    const HleFmtInfo *fi = hle_fmt_info(code);
    *lin = fi && (fi->flags & HLE_FI_LIN);
    const uint32_t pitch = *lin ? R(NV097_SET_TEXTURE_CONTROL1 + b) >> 16 : 0;
    if (*lin) {
        uint32_t rect = R(NV097_SET_TEXTURE_IMAGE_RECT + b);
        size = (MAX(rect >> 16, 1u) - 1) | (MAX(rect & 0xFFFF, 1u) - 1) << HLE_SIZE_HEIGHT_SHIFT |
               (MAX(pitch, 64u) / 64 - 1) << HLE_SIZE_PITCH_SHIFT;
        static const uint8_t k_halves[4] = { HLE_ZREAD_HALVES, 0, 0, 0 };
        uint8_t map[4];
        uint32_t zid = hle_res_zread_map(code, map) ? zread(pa, rect >> 16, rect & 0xFFFF, pitch, map, code) :
                       code == HLE_XFMT_LIN_L16 ? zread(pa, rect >> 16, rect & 0xFFFF, pitch, k_halves, code) : 0;
        if (zid) {
            return zid;
        }
    }
    /* A render target's memory: its image (with what the CPU wrote there).
     * Keep the texture's kind, colour or depth. Linear views first prefer
     * targets covering their dimensions with the same pitch and texel size:
     * Warrior Within's 640x480 Bink frame shares an address with a 320x240
     * postprocess target bound later. Sampling the latter changes the row
     * layout and clamps the bottom half to its last row. Within compatible
     * layouts (or with no match), keep the most recently bound target, as
     * memory D3D reuses holds several (Fable's glow). */
    const bool want_depth = fi && (fi->flags & HLE_FI_DEPTH);
    if ((fmt & 4) && fi && (fi->flags & HLE_FI_SWZ) && fi->bpp >= 8) {
        /* a cube: its faces' targets, if that is what its memory is */
        const uint32_t cw = 1u << ((fmt >> 20) & 0xF), levels = MAX((fmt >> 16) & 0xF, 1u);
        uint32_t stride = 0;
        for (uint32_t l = 0; l < levels; l++) {
            const uint32_t lw = MAX(cw >> l, 1u);
            stride += lw * lw * (fi->bpp / 8);
        }
        stride = (stride + 127) & ~127u;    /* faces 128-byte aligned (XGSetCubeTextureHeader) */
        const uint32_t cube = cube_of_targets(pa, code, cw, stride);
        if (cube) {
            return cube;
        }
    }
    /* A compressed texture is never a target's image (the NV2A renders into
     * no DXT format): over a target's memory it is the title's data, loaded
     * there since. Forza's loading screen before each track is a 1024 x 512
     * DXT5 picture in the memory its menus' depth buffer and a 1280 x 240
     * colour pass used; sampled as that target, the CPU's DXT bytes uploaded
     * into it as colour, the picture was the clear colour (teal). */
    const bool dxt = fi && (fi->flags & HLE_FI_DXT);
    const uint32_t rect = *lin ? R(NV097_SET_TEXTURE_IMAGE_RECT + b) : 0;
    const HleTexView view = { pitch,
                              rect >> 16, rect & 0xFFFF, fi ? fi->bpp : 0 };
    const bool apex_ram_atlas = hle_tex_apex_ram_atlas(g_hle.title.xbe.title_id, fmt);
    PbObj *best = NULL;
    HleTexView best_view = { 0 };
    for (unsigned i = 0; !dxt && !apex_ram_atlas && i < g_pd.nobjs; i++) {
        PbObj *o = &g_pd.objs[i];
        const HleFmtInfo *oi = o->d.pa == pa && !o->cube && !o->tex_view ? hle_fmt_info(o->d.xfmt) : NULL;
        const HleTexView candidate = { o->d.pitch, o->d.w, o->d.h, oi ? oi->bpp : 0 };
        if (oi && !!(oi->flags & HLE_FI_DEPTH) == want_depth &&
            (!best || hle_tex_view_prefer(view, candidate, o->bound, best_view, best->bound))) {
            best = o;
            best_view = candidate;
        }
    }
    /* Beyond Good & Evil creates linear and swizzled 128 x 128 A8R8G8B8
     * render images over the same address. An unwritten swizzled image can
     * win on bind order alone and hide the pixels already drawn there. */
    if (best && !best->written && best->d.xfmt == HLE_XFMT_A8R8G8B8 &&
        code == HLE_XFMT_A8R8G8B8 && !(fmt & HLE_FMT_CUBEMAP) &&
        HLE_FMT_GET(fmt, HLE_FMT_DIM_SHIFT) == 2 && HLE_FMT_GET(fmt, HLE_FMT_MIPMAP_SHIFT) == 1 &&
        HLE_FMT_GET(fmt, HLE_FMT_USIZE_SHIFT) == 7 && HLE_FMT_GET(fmt, HLE_FMT_VSIZE_SHIFT) == 7 &&
        best_view.w == 128 && best_view.h == 128 && g_hle.title.xbe.title_id == 0x55530018u) {
        for (unsigned i = 0; i < g_pd.nobjs; i++) {
            PbObj *o = &g_pd.objs[i];
            const HleTexView linear = { o->d.pitch, o->d.w, o->d.h, 32 };
            if (o->d.pa == pa && o->d.xfmt == HLE_XFMT_LIN_A8R8G8B8 && !o->cube && !o->tex_view &&
                o->written && !obj_superseded(o) &&
                hle_tex_view_use_linear_alias(best_view, best->written, linear, o->written_rows)) {
                const uint32_t end = pa + linear.pitch * linear.h;
                uint32_t page = pa & ~4095u;
                while (page < end && !edge_dirty(page)) {
                    page += 4096;
                }
                if (page < end) {
                    continue;
                }
                static unsigned logged;
                if (logged < 4) {
                    logged++;
                    hle_log("hakuX-hle-pb", "swizzled texture %08x: unwritten image %u, using linear image %u",
                            pa, best->id, o->id);
                }
                return o->id;
            }
        }
    }
    const uint32_t glow_view = two_thrones_glow_view(pa, code, view, best, rt_written, rt_rows);
    if (glow_view) {
        return glow_view;
    }
    if (best) {
        rt_cpu_sync(best->id);
        touch_cube(best);
    }
    if (fi && (fi->flags & HLE_FI_LIN) && !want_depth && !dxt && (!best || best->d.pitch)) {
        const uint32_t rect = R(NV097_SET_TEXTURE_IMAGE_RECT + b);
        const uint32_t part = target_part(pa, code, fi, R(NV097_SET_TEXTURE_CONTROL1 + b) >> 16,
                                          rect >> 16, rect & 0xFFFF, best);
        if (part) {
            return texture_bounds(obj_of(part), view);
        }
    }
    if (best) {
        return best->id;
    }
    uint32_t pal_reg = code == HLE_XFMT_P8 ? R(NV097_SET_TEXTURE_PALETTE + b) : 0;
    uint32_t key[4] = { off, fmt, size, *lin ? pitch : pal_reg };
    uint32_t h = hash32(key, sizeof(key)) % TEX_SLOTS;
    PbTex *t = &g_pd.tex[h];
    while (t->id && memcmp(t->key, key, sizeof(key))) {
        h = (h + 1) % TEX_SLOTS;
        t = &g_pd.tex[h];
    }
    bool redefine = false;
    if (!t->id) {
        if (g_pd.ntex >= TEX_MAX) {
            tex_evict();
            return texture(s, unset, lin, rt_written, rt_rows);
        }
        memcpy(t->key, key, sizeof(key));
        t->id = g_pd.next_id++;
        t->checked = g_pd.epoch;
        g_pd.ntex++;
        redefine = true;
    } else if (t->ok) {
        /* texels written since, checked at every use: the decoder copies a
         * texture's texels when it decodes the draw, before any later fence
         * lets the CPU write them again (Crimson Skies writes each label's
         * string into one texture between its draws) */
        t->checked = g_pd.epoch;
        redefine = tex_written(t);
    }
    static uint32_t pal[256];
    uint32_t npal = 0, pal_hash = 0;
    const uint8_t *pal_mem = NULL;
    if (pal_reg) {
        /* hashed by words where it is (byte by byte, 4 stages a draw, it was
         * a sixth of the decoder's time); copied only to define */
        npal = 256u >> ((pal_reg >> 2) & 3);
        pal_mem = hle_pa_ptr(pal_reg & 0x0FFFFFC0u, 4 * npal);
        if (pal_mem) {
            const uint32_t ppa = pal_reg & 0x0FFFFFC0u;
            PalHash *ph = &g_pal_hash[(ppa >> 6) % PAL_HASHES];
            if (ph->ok && ph->pa == ppa && ph->n == npal && !memcmp(ph->bytes, pal_mem, 4 * npal)) {
                pal_hash = ph->hash;
            } else {
                uint64_t h = 0x9E3779B97F4A7C15ull;
                for (uint32_t i = 0; i < 4 * npal; i += 8) {
                    uint64_t w;
                    memcpy(&w, pal_mem + i, 8);
                    h = (h ^ w) * 0x100000001B3ull;
                    h ^= h >> 29;
                }
                pal_hash = (uint32_t)(h ^ (h >> 32));
                ph->ok = true;
                ph->pa = ppa;
                ph->n = npal;
                ph->hash = pal_hash;
                memcpy(ph->bytes, pal_mem, 4 * npal);
            }
        } else {
            npal = 0;
        }
        redefine |= t->ok && pal_hash != t->pal_hash;
    }
    if (redefine && pal_mem) {
        memcpy(pal, pal_mem, 4 * npal);
    }
    if (redefine) {
        const uint32_t h5[5] = { HLE_COMMON_TYPE_TEXTURE | 1, off, 0, fmt, size };
        HleResDesc desc;
        HleResInfo info;
        t->ok = hle_draw_tex_desc(h5, pitch, &desc, &info) && info.bytes && hle_pa_ptr(pa, info.bytes);
        t->pa = pa;
        t->bytes = t->ok ? info.bytes : 0;
        t->pal_hash = pal_hash;
        if (t->ok) {
            /* Arm writes and snapshot before copying. A CPU write during
             * the upload must still invalidate this texture at its next use. */
            hle_mem_written(pa, t->bytes);
            tex_snapshot(t);
            t->ok = hle_draw_tex_define(t->id, h5, &desc, &info, pal, npal);
        }
        if (t->ok) {
            mem_supersedes(pa, t->bytes);
            g_pd.tex_defs++;
        }
    }
    return t->ok ? t->id : 0;
}

/* Stage s's 32-bit byte order where the object it samples (id) is a colour
 * target, A8R8G8B8 or X8R8G8B8 as the NV2A renders, and the texture's format
 * another 8888 order: HLE_DRAW_ORD_*, the back end reading the target's
 * texels in the texture's order (vk/surf.c hle_surf_order_view). 0: the
 * target's own order, or no target (a texture, a z-read: their own bytes). */
static uint32_t tex_order(unsigned s, uint32_t id)
{
    uint32_t ord;
    switch (HLE_FMT_CODE(R(NV097_SET_TEXTURE_FORMAT + 64 * s))) {
    case HLE_XFMT_A8B8G8R8: case HLE_XFMT_LIN_A8B8G8R8:
        ord = HLE_DRAW_ORD_ABGR;
        break;
    case HLE_XFMT_B8G8R8A8: case HLE_XFMT_LIN_B8G8R8A8:
        ord = HLE_DRAW_ORD_BGRA;
        break;
    case HLE_XFMT_R8G8B8A8: case HLE_XFMT_LIN_R8G8B8A8:
        ord = HLE_DRAW_ORD_RGBA;
        break;
    default:
        return 0;
    }
    const PbObj *o = obj_of(id);
    if (!o || o->cube) {
        return 0;
    }
    switch (o->d.xfmt) {
    case HLE_XFMT_A8R8G8B8: case HLE_XFMT_X8R8G8B8:
    case HLE_XFMT_LIN_A8R8G8B8: case HLE_XFMT_LIN_X8R8G8B8:
        return ord;
    default:
        return 0;
    }
}

static void state(void)
{
    /* nothing it is built from changed since the last draw's (most change
     * only their textures, arrays, transforms and constants): that state.
     * hle_kelvin_state alone was ~7% of Blinx's decoder, every draw. */
    const uint32_t gen = hle_kelvin_state_gen();
    if (g_pd.st_sent && gen == g_pd.st_gen && g_pd.st.xs == MAX(g_pd.aa_x, 1u) &&
        g_pd.st.ys == MAX(g_pd.aa_y, 1u)) {
        return;
    }
    HleCmdState st;
    memset(&st, 0, sizeof(st));
    st.xs = MAX(g_pd.aa_x, 1u);
    st.ys = MAX(g_pd.aa_y, 1u);
    st.aa = st.xs > 1 || st.ys > 1;         /* the NV2A scales screen positions */
    hle_kelvin_state(&st);
    g_pd.st_gen = gen;
    /* what changed only: Blinx flips its cull face ~3500 times a frame,
     * and the whole state went each time (1.3 KB, ~5 MB a frame) */
    g_phase = 2;
    hle_fe_state(&st, &g_pd.st, &g_pd.st_sent);
    g_phase = 0;
}

/* Jade Empire aliases Z24S8 as A8R8G8B8 and adds -1 (oD0.b) to the
 * stencil byte on front faces, +1 (oB0.b) on back faces. Vulkan can apply
 * both operations directly to the stencil attachment on depth pass. */
static bool jade_stencil_volume(const HleCmdDraw *d)
{
    if (g_hle.title.xbe.title_id != 0x4d53006du || d->vsh != 0x9205675513de0b6full ||
        !g_pd.rt_obj || !g_pd.ds_obj) {
        return false;
    }
    const HleSurfDesc *colour = &g_pd.rt_obj->d;
    const HleSurfDesc *depth = &g_pd.ds_obj->d;
    return colour->xfmt == HLE_XFMT_LIN_A8R8G8B8 && depth->xfmt == HLE_XFMT_LIN_D24S8 &&
           colour->pa == depth->pa && colour->pitch && colour->pitch == depth->pitch &&
           colour->w == depth->w && colour->h == depth->h &&
           R(0x0304) && R(0x0344) == 1 && R(0x0348) == 1 && R(0x0350) == 0xf006 &&
           R(0x0358) == 1 && R(0x030C) && !R(0x035C) && !R(0x0300) && !R(0x032C);
}

/* debug: a new value of debug.hakux.pbdraws=<n> logs the next n draws: the
 * target, each stage's texture registers and object, the vertex source, the
 * skinning mode and the first two attributes' formats (position, weights) */
static void drawlog(const HleCmdDraw *d, bool ff)
{
#ifdef __ANDROID__
    static HleProp prop;
    static unsigned polls;
    char v[PROP_VALUE_MAX];
    if ((polls++ & 255) == 0 && hle_prop_new(&prop, "debug.hakux.pbdraws", v)) {
        g_dlog_left = atoi(v);
    }
#endif
    if (g_dlog_left <= 0) {
        return;
    }
    g_dlog_left--;
    char tx[768];
    int o = 0;
    for (unsigned s = 0; s < 4; s++) {
        uint32_t b = 64 * s;
        if (!R(NV097_SET_TEXTURE_OFFSET + b) && !R(NV097_SET_TEXTURE_FORMAT + b)) {
            continue;
        }
        const uint32_t fmt = R(NV097_SET_TEXTURE_FORMAT + b);
        if (!(d->tex_unset & (1u << s)) && hle_tex_apex_ram_atlas(g_hle.title.xbe.title_id, fmt)) {
            uint32_t id = d->tex[s];
            hle_log("hakuX-hle-pb", "APEX atlas draw %llu stage %u: address %08x format %08x object %u (%s)",
                    (unsigned long long)g_pd.draws, s, R(NV097_SET_TEXTURE_OFFSET + b), fmt, id,
                    !id ? "unavailable" : obj_of(id) ? "render target" : "guest texture");
        }
        o += snprintf(tx + o, sizeof(tx) - (size_t)o, " t%u=%u%s[%08x f%08x c0 %08x c1 %08x r %08x"
                      " a %08x b %08x]", s,
                      d->tex[s], (d->tex_unset >> s) & 1 ? "(off)" : "", R(NV097_SET_TEXTURE_OFFSET + b),
                      R(NV097_SET_TEXTURE_FORMAT + b), R(NV097_SET_TEXTURE_CONTROL0 + b),
                      R(NV097_SET_TEXTURE_CONTROL1 + b), R(NV097_SET_TEXTURE_IMAGE_RECT + b),
                      R(0x1B08 + b), R(0x1B24 + b));
    }
    hle_log("hakuX-hle-pb", "draw %llu: %s prim %u count %u rt %u ds %u nbind %u stride %u surf "
            "[f%08x c%08x z%08x p%08x clip %08x %08x mask %08x] f0 %08x %08x %08x %08x n %08x at %x/%x/%x bl %x/%08x "
            "z %x/%x/%x po %x %08x %08x skin %x va01 %08x %08x zclip %08x %08x zmm %x%s",
            (unsigned long long)g_pd.draws, ff ? "ff" : "prog", d->prim, d->count, g_pd.rt, g_pd.ds,
            d->nbind, d->bind_stride[0], R(NV097_SET_SURFACE_FORMAT), R(NV097_SET_SURFACE_COLOR_OFFSET),
            R(NV097_SET_SURFACE_ZETA_OFFSET), R(NV097_SET_SURFACE_PITCH),
            R(NV097_SET_SURFACE_CLIP_HORIZONTAL), R(NV097_SET_SURFACE_CLIP_VERTICAL), R(0x0358),
            R(0x0A60), R(0x0A64), R(0x0A68), R(0x0A6C), R(0x1E60), R(0x0300), R(0x033C), R(0x0340),
            R(0x0304), R(0x034C), R(0x030C), R(0x035C), R(0x0354), R(0x0338), R(0x0384), R(0x0388), R(0x0328),
            R(NV097_SET_VERTEX_DATA_ARRAY_FORMAT), R(NV097_SET_VERTEX_DATA_ARRAY_FORMAT + 4),
            R(0x0394), R(0x0398), R(0x1D78), tx);
}

/* A submit boundary: what was recorded goes to the GPU. */
static void kick(void)
{
    g_pd.epoch++;
    g_pd.vis_unsent = false;
    HleCmdFence *f = begin(HLE_OP_KICK, sizeof(*f));
    f->value = hle_fe_next_value();
    hle_fe_commit();
}

/* ---- visibility tests ----
 * D3D's Begin pushes SET_ZPASS_PIXEL_COUNT_ENABLE 1, its End 0 and then
 * GET_REPORT: the back end counts the draws between in occlusion queries
 * and writes the report (time stamp, pixels, status 0) once the GPU has
 * run them. A report written at once with no pixels hid every object
 * Fable tests for occlusion. */
/* debug (A/B of the GPU's cost): HAKUX_HLE_PB_NOVIS=1, no occlusion queries:
 * every visibility test reports all its pixels passed (pbmode.c) */
bool hle_pbd_novis(void)
{
    static int off = -1;
    if (off < 0) {
        const char *e = getenv("HAKUX_HLE_PB_NOVIS");
        off = e && !strcmp(e, "1");
    }
    return off;
}

/* debug: HAKUX_HLE_PB_KICK_MS, the periodic submit boundary's interval
 * (default 4; 0: none, a frame's swap submits) */
static int64_t kick_interval_ns(void)
{
    static int64_t ns = -1;
    if (ns < 0) {
        const char *e = getenv("HAKUX_HLE_PB_KICK_MS");
        ns = e ? (int64_t)atoi(e) * 1000000 : 4000000;
    }
    return ns;
}

static void vis_begin(void)
{
    if (!g_pd.device || g_pd.vis_open || hle_pbd_novis()) {
        return;
    }
    sync_rt();
    g_pd.vis_open = true;
    begin(HLE_OP_VIS_BEGIN, 0);
    hle_fe_commit();
}

bool hle_pbd_vis_report(uint32_t pa)
{
    if (!g_pd.on || !g_pd.device || hle_pbd_novis()) {
        return false;
    }
    g_pd.vis_open = false;
    HleCmdVis *c = begin(HLE_OP_VIS_END, sizeof(*c));
    c->index = HLE_VIS_NO_INDEX;
    c->div = MAX(g_pd.aa_x, 1u) * MAX(g_pd.aa_y, 1u);
    c->report = pa;
    c->pad = 0;
    c->expect = hle_fe_last_value() + 1;
    hle_fe_commit();
    g_pd.vis_unsent = true;
    g_pd.vis_tests++;
    return true;
}

/* ---- memory kept across a quick reboot ----
 * D3D's PersistDisplay copies the frame on screen into a contiguous surface
 * (CopyRects: a blit, into an image of that memory here) and persists it for
 * the next title, which the core boots afresh with the persisted memory
 * restored (native/kernel/mm.c). Before that the images over the memory go
 * back into it, the last writer last: Splinter Cell Chaos Theory draws its
 * mission's loading screen over the menu's last frame; restored from memory
 * the GPU never wrote, it was black around the loading video. Requests come
 * from the guest's thread, the decode thread serves them when it is idle. */
#define KEEP_MAX 8
static struct {
    uint32_t pa[KEEP_MAX], len[KEEP_MAX];
    uint32_t req, done;                 /* requests made, served (atomics) */
    uint64_t value;                     /* the submission the served readbacks complete with */
} g_keep;

void hle_pbd_keep(uint32_t pa, uint32_t len)
{
    const uint32_t r = __atomic_load_n(&g_keep.req, __ATOMIC_RELAXED);
    g_keep.pa[r % KEEP_MAX] = pa;
    g_keep.len[r % KEEP_MAX] = len;
    __atomic_store_n(&g_keep.req, r + 1, __ATOMIC_RELEASE);
}

/* The colour images over [pa, end) a draw, clear or copy wrote, back into
 * guest memory with the submission of value v, in the order they were
 * written. gpu_newer (a savestate's, over all of RAM): only those whose
 * memory the CPU hasn't written since the GPU did; the decoder keeps objects
 * after a title stops drawing into their memory, and one written back over
 * the data the title keeps there now corrupted it (PGR2 read a NULL pointer
 * right after a save). Returns how many. */
static unsigned writeback_range(uint32_t pa, uint32_t end, uint64_t v, bool gpu_newer, const char *what)
{
    unsigned n = 0, kept = 0;
    uint64_t after = 0;
    for (;;) {
        PbObj *next = NULL;
        for (unsigned i = 0; i < g_pd.nobjs; i++) {
            PbObj *o = &g_pd.objs[i];
            const HleFmtInfo *fi = hle_fmt_info(o->d.xfmt);
            if (o->written > after && (!next || o->written < next->written) && !o->cube &&
                o->d.pitch && o->d.pa < end && o->d.pa + o->d.pitch * o->d.h > pa && fi &&
                !(fi->flags & (HLE_FI_DEPTH | HLE_FI_DXT))) {
                next = o;
            }
        }
        if (!next) {
            break;
        }
        after = next->written;
        if (gpu_newer && sims_offscreen_target(&next->d)) {
            kept++;
            continue;
        }
        const uint32_t rows = memory_rows(next), len = next->d.pitch * rows;
        if (obj_superseded(next)) {
            /* the title's data is there now (a texture defined from it) */
            if (gpu_newer) {
                hle_log("hakuX-hle-pb", "%s: surface %u (%08x %ux%u) kept: textures took its memory since "
                        "its last draw", what, next->id, next->d.pa, next->d.w, next->d.h);
            }
            kept++;
            continue;
        }
        if (gpu_newer && obj_written(next)) {
            /* memory is newer: it stays, and the check's clear is undone
             * (rt_cpu_sync uploads it before the GPU next uses the image) */
            hle_mem_mark_written(next->d.pa, len);
            kept++;
            continue;
        }
        const uint32_t fb = hle_res_rb_fb(len);
        HleCmdReadback *rb = begin(HLE_OP_READBACK, sizeof(*rb));
        memset(rb, 0, sizeof(*rb));
        rb->surf = next->id;
        rb->pa = next->d.pa;
        rb->pitch = next->d.pitch;
        rb->arena_off = HLE_RB_DIRECT;
        rb->copy_rows = rows;
        hle_res_rb_land(rb, fb, len, v);
        hle_barrier_arm_landing(next->d.pa, len, v);
        hle_fe_commit();
        if (!gpu_newer) {
            hle_log("hakuX-hle-pb", "%s %08x+%u: surface %u (%08x %ux%u) written back", what, pa, end - pa,
                    next->id, next->d.pa, next->d.w, next->d.h);
        }
        n++;
    }
    if (gpu_newer) {
        hle_log("hakuX-hle-pb", "%s: %u surfaces written back, %u whose memory is newer kept", what, n, kept);
    }
    return n;
}

static void keep_serve(void)
{
    const uint32_t r = __atomic_load_n(&g_keep.req, __ATOMIC_ACQUIRE);
    if (r == g_keep.done) {
        return;
    }
    unsigned n = 0;
    const uint64_t v = hle_fe_last_value() + 1;     /* the kick below */
    for (uint32_t q = g_keep.done; g_pd.on && g_pd.device && q != r; q++) {
        const uint32_t pa = g_keep.pa[q % KEEP_MAX], end = pa + g_keep.len[q % KEEP_MAX];
        n += writeback_range(pa, end, v, false, "kept memory");
    }
    if (n) {
        kick();
    }
    g_keep.value = n ? v : 0;
    __atomic_store_n(&g_keep.done, r, __ATOMIC_RELEASE);
}

bool hle_pbd_keep_wait(uint64_t timeout_ns)
{
    const uint32_t r = __atomic_load_n(&g_keep.req, __ATOMIC_ACQUIRE);
    const int64_t t0 = hle_now_ns();
    while (__atomic_load_n(&g_keep.done, __ATOMIC_ACQUIRE) != r) {
        if ((uint64_t)(hle_now_ns() - t0) > timeout_ns) {
            hle_log("hakuX-hle-pb", "kept memory: the decoder did not get to it in %llu ms",
                    (unsigned long long)(timeout_ns / 1000000));
            return false;
        }
        hle_pb_kick();                  /* the decoder serves it when it is idle */
        g_usleep(1000);
    }
    if (g_keep.value) {
        hle_tl_wait(g_keep.value);
    }
    return true;
}

/* front_stale's copy: the guest's thread asks at its first write, the
 * decode thread copies the images over the range into it at its next pass,
 * wherever it is in the push buffer (stalled on a flip, it waits for the
 * guest); the write waits for the copy (hle_mem_first_write) */
static struct {
    uint32_t pa, len;
    uint32_t req, done;                 /* requests made, served (atomics) */
} g_front;
static __thread bool t_decoder;         /* the decode thread (hle_pbd_front_serve) */

static void front_fill(uint32_t pa, uint32_t len)
{
    if (t_decoder) {
        return;                         /* it can't wait for itself */
    }
    g_front.pa = pa;
    g_front.len = len;
    const uint32_t r = __atomic_add_fetch(&g_front.req, 1, __ATOMIC_ACQ_REL);
    const int64_t t0 = hle_now_ns();
    while (__atomic_load_n(&g_front.done, __ATOMIC_ACQUIRE) != r) {
        if (hle_now_ns() - t0 > 100000000) {
            hle_log("hakuX-hle-pb", "front buffer %08x: the decoder did not copy the frame in 100 ms "
                    "(the CPU writes over older memory)", pa);
            return;
        }
        hle_pb_kick();
        g_usleep(200);
    }
}

void hle_pbd_front_serve(void)
{
    t_decoder = true;
    const uint32_t r = __atomic_load_n(&g_front.req, __ATOMIC_ACQUIRE);
    if (r == g_front.done) {
        return;
    }
    if (rtlog_on()) {
        hle_log("hakuX-hle-pb", "front buffer %08x+%u: the CPU's first write, shown %u", g_front.pa,
                g_front.len, g_pd.shown_id);
    }
    if (g_pd.on && g_pd.device) {
        /* not over memory the CPU wrote since (the range reused for data) */
        const uint64_t v = hle_fe_last_value() + 1;     /* the kick below */
        if (writeback_range(g_front.pa, g_front.pa + g_front.len, v, true, "front buffer")) {
            kick();
        }
    }
    __atomic_store_n(&g_front.done, r, __ATOMIC_RELEASE);
}

void hle_pbd_idle(void)
{
    /* reports ended with nothing after them would wait for the next frame's
     * submission: a title that waits on one (its fence passed) waits as long */
    if (g_pd.on && g_pd.vis_unsent) {
        g_pd.vis_kicks++;
        kick();
    }
    /* Syberia's Bink menu updates guest memory between the background and
     * UI kicks. An idle-boundary upload can replace the newly drawn
     * background with the old frame, retaining previous menu pages. The
     * image is separate from guest RAM even when that RAM is imported.
     * Its normal bind/sample/flip sync points still upload CPU frames;
     * avoid the extra whole-target upload between those kicks. Other
     * titles (Chaos Theory's loading pictures) need the idle sync. */
    if (g_hle.title.xbe.title_id != 0x4D490006u) {
        g_pd.rt_fresh = true;
    }
    keep_serve();
}

void hle_pbd_vis_counts(uint64_t *tests, uint64_t *kicks)
{
    *tests = g_pd.vis_tests;
    *kicks = g_pd.vis_kicks;
}

/* The rest of a draw whose vertices and indices d holds: the stages'
 * textures, the constants (a program's, or the fixed-function stage's from
 * its methods) and the attributes' current values after them, the state
 * and the vertex shader; emitted. */
static void emit(HleCmdDraw *d)
{
    const bool ff = (R(NV097_SET_TRANSFORM_EXECUTION_MODE) & 3) != 2;
    uint8_t *cb;
    uint32_t c_off;
    /* a draw whose constants and current attributes are the last one's, in
     * the same submission (its block lives until that completes): that
     * block. Crimson Sea's 2300 draws a frame copied 3.3 KB each; a
     * fixed-function draw's block (ff_consts) holds while none of the
     * registers it is made of changed (ffgen). */
    if (g_pd.blk_ok && g_pd.blk_ff == ff && g_pd.blk_gen == g_pd.cgen &&
        (!ff || g_pd.blk_ffgen == g_pd.ffgen) && g_pd.blk_value == hle_fe_last_value()) {
        c_off = g_pd.blk_off;
        g_pd.blk_reused++;
    } else {
        c_off = arena(sizeof(g_pd.consts) + sizeof(g_pd.cur), &cb);
        if (c_off == HLE_ARENA_FULL) {
            skip(SK_EMIT_ARENA);
            return;
        }
        if (ff) {
            ff_consts((float (*)[4])cb);
        } else {
            memcpy(cb, g_pd.consts, sizeof(g_pd.consts));
        }
        memcpy(cb + sizeof(g_pd.consts), g_pd.cur, sizeof(g_pd.cur));
        g_pd.blk_ok = true;
        g_pd.blk_ff = ff;
        g_pd.blk_ffgen = g_pd.ffgen;
        g_pd.blk_off = c_off;
        g_pd.blk_gen = g_pd.cgen;
        g_pd.blk_value = hle_fe_last_value();   /* after arena(): it may have kicked */
    }
    rt_first_write();
    /* A feedback snapshot reads the target before the draw below is emitted. */
    const uint64_t rt_written = g_pd.rt_obj ? g_pd.rt_obj->written : 0;
    const uint32_t rt_rows = g_pd.rt_obj ? g_pd.rt_obj->written_rows : 0;
    if (g_pd.rt_obj) {
        g_pd.rt_obj->written = ++g_pd.wseq;
        const uint32_t clip = R(NV097_SET_SURFACE_CLIP_VERTICAL);
        const uint32_t rows = ((clip & 0xFFFF) + (clip >> 16)) * MAX(g_pd.aa_y, 1u);
        g_pd.rt_obj->written_rows = MAX(g_pd.rt_obj->written_rows, MIN(rows, g_pd.rt_obj->d.h));
    }
    if (g_pd.ds && ((R(0x030C) && R(0x035C)) || (R(0x032C) && (R(0x0360) & 0xFF)))) {
        ds_written();                   /* depth test and writes, or stencil writes */
    }
    for (unsigned s = 0; s < 4; s++) {
        bool unset, lin;
        d->tex[s] = texture(s, &unset, &lin, rt_written, rt_rows);
        d->tex_unset |= (uint32_t)unset << s;
        d->tex_lin |= (uint32_t)lin << s;
        d->tex_ord |= tex_order(s, d->tex[s]) << 2 * s;
    }
    state();
    uint32_t zf = (R(NV097_SET_SURFACE_FORMAT) >> 4) & 0xF;
    d->vsh = ff ? ff_program() : program();
    if (jade_stencil_volume(d)) {
        d->flags |= HLE_DRAW_STENCIL_VOLUME;
        ds_written();
    }
    d->consts_off = c_off;
    /* the integer formats' 2^-n, the shaders adding the rest (HLE_ZNORM_GLSL);
     * a float format's own (zfloat_scale) */
    d->zscale = (R(NV097_SET_CONTROL0) & 0x1000u) ? zfloat_scale(zf == 2) : zf == 1 ? 1.0f / 65536.0f
                                                                           : 1.0f / 16777216.0f;
    d->ff_ubo = HLE_DRAW_NO_UBO;
    drawlog(d, ff);
    HleCmdDraw *c = begin(HLE_OP_DRAW, sizeof(*c));
    *c = *d;
    hle_fe_commit();
    g_pd.draws++;
    g_pd.ff += ff;
    /* a submit boundary every 4 ms of draws (checked every 256): a title
     * that flips rarely, or not through FLIP_INCREMENT_WRITE, would grow one
     * submission without end (Riddick's lost the device). A visibility test
     * ended since the last one goes at the next check: its report sooner,
     * the title that reads it a frame later waits less for it (the report
     * gate, mem/barrier.h hle_barrier_report_pushed; Blinx) */
    if (++g_pd.kick_draws >= 256) {
        g_pd.kick_draws = 0;
        int64_t now = hle_now_ns();
        const int64_t every = kick_interval_ns();
        if (every && (now - g_pd.kick_ns >= every || g_pd.vis_unsent)) {
            g_pd.kick_ns = now;
            kick();
        }
    }
}

/* Indices 0 .. n - 1 converted for the primitive into the arena (d's
 * count and index buffer); false without room. */
static bool sequential(HleCmdDraw *d, uint32_t n)
{
    uint32_t cnt = hle_draw_prim_count(g_pd.prim, n);
    uint8_t *ib;
    uint32_t ib_off = cnt ? arena_idx(2 * cnt + 4, &ib) : HLE_ARENA_FULL;
    if (ib_off == HLE_ARENA_FULL) {
        return false;
    }
    hle_draw_prim_indices(g_pd.prim, NULL, n, 0, (uint16_t *)ib);
    d->prim = hle_draw_prim_topology(g_pd.prim);
    d->count = cnt;
    d->ib_off = ib_off;
    return true;
}

/* Immediate vertices: one binding, the 16 attributes as float4s. */
static void draw_imm(void)
{
    HleCmdDraw d;
    memset(&d, 0, sizeof(d));
    uint32_t n = g_pd.nimm, len = n * ATTRS * 16;
    uint8_t *dst;
    uint32_t off = arena(len, &dst);
    if (off == HLE_ARENA_FULL || !sequential(&d, n)) {
        skip(SK_DRAW_IMM_ARENA);
        return;
    }
    memcpy(dst, g_pd.imm, len);
    d.nbind = 1;
    d.bind_off[0] = off;
    d.bind_stride[0] = ATTRS * 16;
    for (unsigned a = 0; a < ATTRS; a++) {
        d.attr[a] = (4u << 4 | 2u) | (16u * a) << 16;       /* F, 4 components */
    }
    emit(&d);
}

/* An inline array: vertices of the enabled attributes' formats, packed in
 * attribute order (the arrays' offsets and strides aside). */
static void draw_inline(void)
{
    HleCmdDraw d;
    memset(&d, 0, sizeof(d));
    uint32_t vsize = 0;
    for (unsigned a = 0; a < ATTRS; a++) {
        uint32_t fmt = R(NV097_SET_VERTEX_DATA_ARRAY_FORMAT + 4 * a);
        if ((fmt >> 4) & 0xF) {
            d.attr[a] = (fmt & 0xFF) | vsize << 16;
            vsize += (attr_bytes(fmt) + 3) & ~3u;
        }
    }
    uint32_t len = g_pd.ninl * 4, n = vsize ? len / vsize : 0;
    uint8_t *dst;
    uint32_t off = n && n <= MAX_IMM ? arena(n * vsize, &dst) : HLE_ARENA_FULL;
    if (off == HLE_ARENA_FULL || !sequential(&d, n)) {
        skip(SK_DRAW_INLINE_ARENA);
        return;
    }
    memcpy(dst, g_pd.inl, n * vsize);
    d.nbind = 1;
    d.bind_off[0] = off;
    d.bind_stride[0] = vsize;
    emit(&d);
}

/* Vertex arrays read in place: the GPU fetches them from guest RAM (the
 * imported RAM buffer, offset = PA) as the NV2A does, and the first CPU
 * write to their pages waits for the draws (the barrier); a range whose
 * pages made a write wait (the CPU rewrites them while the GPU reads) is
 * copied to the arena instead. Crimson Sea copied the same meshes about 2000
 * times a frame, a fifth of its decoder. HAKUX_HLE_VB_COPY=1 keeps the
 * copies (A/B), as in D3D mode. */
static bool vb_in_place(void)
{
    static int on = -1;
    if (on < 0) {
        on = g_hram.zero_copy && !getenv("HAKUX_HLE_VB_COPY");
    }
    return on;
}

/* The decode thread, between methods: a guest store waits for `value` (the
 * barrier): the submission still open is closed and goes out at once. */
void hle_pbd_boundary(uint64_t value)
{
    if (g_pd.on && hle_fe_last_value() < value) {
        g_pd.bnd_kicks++;
        kick();
    }
    hle_back_urgent();
}

/* debug: HAKUX_HLE_PB_VBRACE=1 (via debug.hakux.env), a vertex range copied
 * again in the same frame with other bytes than its last copy is logged
 * (hakuX-hle-pb vbrace): the CPU rewrote vertices between two draws. posoff
 * is the position's offset in a vertex (-1: none), hashed apart: a changed
 * position moves the draw's depth. */
static void vbrace(uint32_t from, uint32_t len, uint32_t stride, int posoff, const uint8_t *copy)
{
    static int on = -1;
    if (on < 0) {
        const char *e = getenv("HAKUX_HLE_PB_VBRACE");
        on = e && atoi(e) > 0;
    }
    if (!on) {
        return;
    }
    static struct {
        uint32_t from, len;
        uint64_t swap, draw, h, hp;
        int64_t ns;
        uint32_t get, put;
    } t[256];
    static unsigned logged;
    const int64_t now = hle_now_ns();
    uint32_t get, put;
    hle_pb_debug_pos(&get, &put);
    uint64_t h = fnv64(copy, len), hp = 0;
    for (uint32_t o = (uint32_t)posoff; posoff >= 0 && stride && o + 12 <= len; o += stride) {
        hp = (hp ^ fnv64(copy + o, 12)) * 0x100000001b3ull;
    }
    unsigned i = (from ^ (from >> 12) ^ len * 31u) & 255u;
    if (t[i].from == from && t[i].len == len && t[i].swap == g_pd.swaps && t[i].h != h &&
        (++logged <= 16 || (logged & 255) == 0)) {
        hle_log("hakuX-hle-pb", "vbrace: %08x+%u stride %u copied for draw %llu with other %s "
                "than for draw %llu, %.3f ms before (swap %llu; GET/PUT then %08x/%08x, now %08x/%08x)",
                from, len, stride,
                (unsigned long long)g_pd.draws, t[i].hp != hp ? "positions" : "bytes (positions same)",
                (unsigned long long)t[i].draw, (double)(now - t[i].ns) / 1e6,
                (unsigned long long)g_pd.swaps, t[i].get, t[i].put, get, put);
    }
    t[i].ns = now;
    t[i].get = get;
    t[i].put = put;
    t[i].from = from;
    t[i].len = len;
    t[i].swap = g_pd.swaps;
    t[i].draw = g_pd.draws;
    t[i].h = h;
    t[i].hp = hp;
}

/* Vertex ranges copied again in one frame: a second pass over the same
 * vertices, which the guest may rewrite for its next frame before the
 * decoder reaches the second. From then on each copy of them arms the
 * catch-up first (barrier.h hle_barrier_arm_copied): a store after it waits
 * until the decoder has read the draws pushed before the store. */
static bool recopied(uint32_t from, uint32_t len)
{
    static struct {
        uint32_t from, len;
        uint64_t swap;
        bool again;
    } t[1024];
    const unsigned i = (from ^ (from >> 12) ^ len * 31u) & 1023u;
    if (t[i].from != from || t[i].len != len) {
        t[i].from = from;
        t[i].len = len;
        t[i].again = false;
    } else if (t[i].swap == g_pd.swaps) {
        t[i].again = true;
    }
    t[i].swap = g_pd.swaps;
    return t[i].again;
}

/* The vertex arrays the indices reach, read in place or copied to the
 * arena, the indices converted for the primitive and rebased. */
static void draw_arrays(void)
{
    uint32_t n = g_pd.nidx;
    uint32_t lo = UINT32_MAX, hi = 0;
    for (uint32_t i = 0; i < n; i++) {
        lo = MIN(lo, g_pd.idx[i]);
        hi = MAX(hi, g_pd.idx[i]);
    }
    if (hi - lo >= 0xFFFF) {
        skip(SK_DRAW_ARRAYS_SPAN);
        return;
    }
    HleCmdDraw d;
    memset(&d, 0, sizeof(d));
    /* bindings: attributes of one stride whose data lie within one stride
     * of a binding's start share it (interleaved vertices) */
    uint32_t base[HLE_DRAW_MAX_BIND], end[HLE_DRAW_MAX_BIND];
    uint32_t order[HLE_DRAW_ATTRS], nord = 0;
    for (unsigned a = 0; a < HLE_DRAW_ATTRS; a++) {
        if ((R(NV097_SET_VERTEX_DATA_ARRAY_FORMAT + 4 * a) >> 4) & 0xF) {
            uint32_t pa = R(NV097_SET_VERTEX_DATA_ARRAY_OFFSET + 4 * a) & 0x7FFFFFFFu;
            unsigned k = nord++;
            while (k && (R(NV097_SET_VERTEX_DATA_ARRAY_OFFSET + 4 * order[k - 1]) & 0x7FFFFFFFu) > pa) {
                order[k] = order[k - 1];
                k--;
            }
            order[k] = a;
        }
    }
    for (unsigned j = 0; j < nord; j++) {
        unsigned a = order[j];
        uint32_t fmt = R(NV097_SET_VERTEX_DATA_ARRAY_FORMAT + 4 * a), stride = fmt >> 8;
        uint32_t pa = R(NV097_SET_VERTEX_DATA_ARRAY_OFFSET + 4 * a) & 0x7FFFFFFFu;
        unsigned b = 0;
        while (b < d.nbind && !(stride && d.bind_stride[b] == stride && pa - base[b] < stride)) {
            b++;
        }
        if (b == d.nbind) {
            if (d.nbind == HLE_DRAW_MAX_BIND) {
                continue;
            }
            d.nbind++;
            base[b] = pa;
            end[b] = 0;
            d.bind_stride[b] = stride;
        }
        end[b] = MAX(end[b], pa - base[b] + attr_bytes(fmt));
        d.attr[a] = (fmt & 0xFF) | b << 8 | (pa - base[b]) << 16;
    }
    for (unsigned b = 0; b < d.nbind; b++) {
        uint32_t st = d.bind_stride[b];
        uint32_t from = base[b] + (st ? lo * st : 0);
        uint32_t len = st ? (hi - lo) * st + MAX(end[b], 1u) : end[b];
        const uint8_t *src = hle_pa_ptr(from, len);
        HleVertexPack pack;
        const bool repack = hle_vertex_pack_plan(d.attr, b, st, from, &pack);
        if (src && !repack && vb_in_place() && !hle_barrier_contended(from, len)) {
            hle_barrier_arm(from, len, hle_fe_last_value() + 1);
            d.guest_vb |= 1u << b;
            d.bind_off[b] = from;
            g_pd.vb_place++;
            continue;
        }
        uint8_t *dst;
        const uint32_t vertices = st ? hi - lo + 1 : 1;
        const uint32_t out_len = repack ? pack.stride * vertices : len;
        /* Only reuse an immutable upload from this submission, and compare
         * every byte. Never alias packed layouts or reuse a retired arena block. */
        if (src && !repack && len && len <= 4096 && g_pd.previous.len == len &&
            g_pd.previous.from == from && g_pd.previous.value == hle_fe_last_value() &&
            !memcmp(src, g_pd.previous.bytes, len)) {
            d.bind_off[b] = g_pd.previous.off;
            g_pd.reused_bytes += len;
            const bool pos = ((R(NV097_SET_VERTEX_DATA_ARRAY_FORMAT) >> 4) & 0xF) && ((d.attr[0] >> 8) & 0xFF) == b;
            vbrace(from, len, st, pos ? (int)(d.attr[0] >> 16) : -1, g_pd.previous.bytes);
            continue;
        }
        uint32_t off = src ? arena(out_len, &dst) : HLE_ARENA_FULL;
        if (off == HLE_ARENA_FULL) {
            skip(SK_DRAW_ARRAYS_ARENA);
            return;
        }
        if (recopied(from, len)) {
            hle_barrier_arm_copied(from, len);
        }
        if (repack) {
            if (!hle_vertex_pack_copy(&pack, src, len, st, dst, out_len, vertices)) {
                skip(SK_DRAW_ARRAYS_ARENA);
                return;
            }
            for (unsigned a = 0; a < HLE_DRAW_ATTRS; ++a) {
                if ((pack.mask >> a) & 1) d.attr[a] = (d.attr[a] & 0xFFFFu) | (uint32_t)pack.dst[a] << 16;
            }
            d.bind_stride[b] = st ? pack.stride : 0;
            static unsigned logged;
            if (logged++ < 4) {
                hle_log("hakuX-hle-pb", "vertex arrays: repacked unaligned binding %u stride %u -> %u (%u vertices)",
                        b, st, d.bind_stride[b], vertices);
            }
        } else {
            memcpy(dst, src, len);
            g_pd.previous.value = hle_fe_last_value();
            g_pd.previous.from = from;
            g_pd.previous.len = len;
            g_pd.previous.off = off;
            g_pd.previous.bytes = dst;
        }
        if (repack) g_pd.packed_bytes += out_len;
        else g_pd.copied_bytes += len;
        d.bind_off[b] = off;
        g_pd.vb_copied++;
        bool pos = ((R(NV097_SET_VERTEX_DATA_ARRAY_FORMAT) >> 4) & 0xF) && ((d.attr[0] >> 8) & 0xFF) == b;
        vbrace(from, len, st, pos ? (int)(d.attr[0] >> 16) : -1, repack ? src : dst);
    }
    uint32_t pt = g_pd.prim;
    /* One run of vertices in order, of a primitive Vulkan draws as it is
     * (quads and line loops are converted): a draw without indices. The
     * back end joins such strips into one draw (vk/batch.c): Blinx draws its
     * snowy town as ~17k short strips a frame, which as indexed draws went to
     * the GPU one by one at ~1.7 us each, and the frame took the GPU 30 ms
     * at 2x (26 fps; 30 at 3x in D3D mode, whose strips were joined). */
    if (hi - lo + 1 == n && pt != NV2A_PRIM_QUADS && pt != NV2A_PRIM_LINE_LOOP) {
        bool seq = true;
        for (uint32_t i = 0; i < n && seq; i++) {
            seq = g_pd.idx[i] == lo + i;
        }
        if (seq) {
            d.prim = hle_draw_prim_topology(pt);
            d.count = n;
            d.ib_off = UINT32_MAX;
            g_pd.seq_draws++;
            emit(&d);
            return;
        }
    }
    /* indices, rebased (and quads and line loops converted) */
    uint32_t cnt = hle_draw_prim_count(pt, n);
    uint8_t *ib;
    uint32_t ib_off = cnt ? arena_idx(2 * cnt + 4, &ib) : HLE_ARENA_FULL;
    if (ib_off == HLE_ARENA_FULL) {
        skip(SK_DRAW_ARRAYS_ARENA2);
        return;
    }
    if (pt == NV2A_PRIM_QUADS || pt == NV2A_PRIM_LINE_LOOP) {
        for (uint32_t i = 0; i < n; i++) {
            g_pd.idx16[i] = (uint16_t)(g_pd.idx[i] - lo);
        }
        hle_draw_prim_indices(pt, g_pd.idx16, n, 0, (uint16_t *)ib);
    } else {
        uint16_t *o = (uint16_t *)ib;
        for (uint32_t i = 0; i < n; i++) {
            o[i] = (uint16_t)(g_pd.idx[i] - lo);
        }
    }
    d.prim = hle_draw_prim_topology(pt);
    d.count = cnt;
    d.ib_off = ib_off;
    emit(&d);
}

/* The draw gathered since SET_BEGIN_END. */
static void draw(void)
{
    /* An empty linear surface clip covers no pixels. sync_rt() can leave
     * the previous target and viewport bound when the new clip is empty.
     * Psychonauts temporarily sets a zero-height clip when compositing its
     * scene. Rasterizing that draw overwrites the texture it is sampling. */
    if (empty_linear_clip()) {
        static unsigned logged;
        if (logged < 4) {
            logged++;
            hle_log("hakuX-hle-pb", "draw clipped by an empty linear surface (clip %08x %08x)",
                    R(NV097_SET_SURFACE_CLIP_HORIZONTAL), R(NV097_SET_SURFACE_CLIP_VERTICAL));
        }
        return;
    }
    sync_rt();
    if (!g_pd.rt && !g_pd.ds) {
        skip(SK_DRAW_NO_TARGET);
        if (g_dlog_left > 0) {
            hle_log("hakuX-hle-pb", "skipped draw: no target (surface format %08x colour %08x zeta "
                    "%08x pitch %08x clip %08x %08x)", R(NV097_SET_SURFACE_FORMAT),
                    R(NV097_SET_SURFACE_COLOR_OFFSET), R(NV097_SET_SURFACE_ZETA_OFFSET),
                    R(NV097_SET_SURFACE_PITCH), R(NV097_SET_SURFACE_CLIP_HORIZONTAL),
                    R(NV097_SET_SURFACE_CLIP_VERTICAL));
        }
        return;
    }
    if (!g_pd.nidx && !g_pd.nimm && !g_pd.ninl) {
        skip(SK_DRAW_EMPTY);
        if (g_dlog_left > 0) {
            char t[160];
            int o = 0;
            for (unsigned i = 0; i < g_pd.ndm && o < (int)sizeof(t) - 12; i++) {
                o += snprintf(t + o, sizeof(t) - (size_t)o, " %04x:%04x", g_pd.dm[i] >> 16,
                              g_pd.dm[i] & 0xFFFF);
            }
            hle_log("hakuX-hle-pb", "skipped draw: no vertices (prim %u, methods%s)", g_pd.prim, t);
        }
        return;
    }
    if (g_pd.nimm) {
        draw_imm();
    } else if (g_pd.ninl) {
        draw_inline();
    } else {
        draw_arrays();
    }
}

/* An attribute's current value (immediate data); the position's last word
 * emits a vertex in a draw. */
static void attr_set(unsigned a, const float x[4], bool emit_vertex)
{
    memcpy(g_pd.cur[a], x, 16);
    g_pd.cgen++;
    if (emit_vertex && g_pd.in_draw && g_pd.nimm < MAX_IMM) {
        memcpy(g_pd.imm + (size_t)g_pd.nimm * ATTRS * 4, g_pd.cur, sizeof(g_pd.cur));
        g_pd.nimm++;
    }
}

/* SET_VERTEX3F / 4F and SET_VERTEX_DATA*: true if m was one. */
static bool vertex_data(uint32_t m, uint32_t v)
{
    float x[4];
    unsigned a, comp, last;
    if (m >= NV097_SET_VERTEX3F && m < NV097_SET_VERTEX4F + 16) {
        bool four = m >= NV097_SET_VERTEX4F;
        a = 0;
        comp = (m - (four ? NV097_SET_VERTEX4F : NV097_SET_VERTEX3F)) / 4;
        last = four ? 3 : 2;
        memcpy(x, g_pd.cur[0], 16);
        memcpy(&x[comp], &v, 4);
        if (!four) {
            x[3] = 1.0f;
        }
    } else if (m >= NV097_SET_VERTEX_DATA2F_M && m < NV097_SET_VERTEX_DATA2S) {
        a = (m - NV097_SET_VERTEX_DATA2F_M) / 8;
        comp = ((m - NV097_SET_VERTEX_DATA2F_M) / 4) & 1;
        last = 1;
        memcpy(x, g_pd.cur[a], 16);
        memcpy(&x[comp], &v, 4);
        x[2] = 0.0f;
        x[3] = 1.0f;
    } else if (m >= NV097_SET_VERTEX_DATA2S && m < NV097_SET_VERTEX_DATA4UB) {
        a = (m - NV097_SET_VERTEX_DATA2S) / 4;
        comp = last = 0;
        x[0] = (float)(int16_t)(v & 0xFFFF);
        x[1] = (float)(int16_t)(v >> 16);
        x[2] = 0.0f;
        x[3] = 1.0f;
    } else if (m >= NV097_SET_VERTEX_DATA4UB && m < NV097_SET_VERTEX_DATA4S_M) {
        a = (m - NV097_SET_VERTEX_DATA4UB) / 4;
        comp = last = 0;
        for (unsigned c = 0; c < 4; c++) {
            x[c] = ((v >> (8 * c)) & 0xFF) / 255.0f;
        }
    } else if (m >= NV097_SET_VERTEX_DATA4S_M && m < NV097_SET_VERTEX_DATA4F_M) {
        a = (m - NV097_SET_VERTEX_DATA4S_M) / 8;
        comp = ((m - NV097_SET_VERTEX_DATA4S_M) / 4) & 1;
        last = 1;
        memcpy(x, g_pd.cur[a], 16);
        x[2 * comp] = (float)(int16_t)(v & 0xFFFF);
        x[2 * comp + 1] = (float)(int16_t)(v >> 16);
    } else if (m >= NV097_SET_VERTEX_DATA4F_M && m < NV097_SET_VERTEX_DATA4F_M + 16 * ATTRS) {
        a = (m - NV097_SET_VERTEX_DATA4F_M) / 16;
        comp = ((m - NV097_SET_VERTEX_DATA4F_M) / 4) & 3;
        last = 3;
        memcpy(x, g_pd.cur[a], 16);
        memcpy(&x[comp], &v, 4);
    } else {
        return false;
    }
    attr_set(a, x, a == 0 && comp == last);
    return true;
}

static void push_index(uint32_t i)
{
    if (g_pd.in_draw && g_pd.nidx < g_pd.cap) {
        g_pd.idx[g_pd.nidx++] = i;
    }
}

void hle_pbd_run(uint32_t m, bool noninc, const uint32_t *w, uint32_t n)
{
    if (!g_pd.on) {
        return;
    }
    if (noninc && m == NV097_ARRAY_ELEMENT16) {
        /* as push_index word by word, the bounds checked once for the run
         * (one call and two tests an index were ~4% of the decoder) */
        if (g_pd.in_draw) {
            const uint32_t k = MIN(n, (g_pd.cap - g_pd.nidx) / 2);
            uint32_t *d = g_pd.idx + g_pd.nidx;
            for (uint32_t i = 0; i < k; i++) {
                d[2 * i] = w[i] & 0xFFFF;
                d[2 * i + 1] = w[i] >> 16;
            }
            g_pd.nidx += 2 * k;
            if (k < n && g_pd.nidx < g_pd.cap) {
                g_pd.idx[g_pd.nidx++] = w[k] & 0xFFFF;  /* the one that still fits */
            }
        }
        g_pd.r[m >> 2] = w[n - 1];
        return;
    }
    if (noninc && m == NV097_INLINE_ARRAY) {
        if (g_pd.in_draw) {
            uint32_t k = MIN(n, MAX_INLINE - g_pd.ninl);
            memcpy(g_pd.inl + g_pd.ninl, w, 4 * k);
            g_pd.ninl += k;
        }
        return;
    }
    for (uint32_t i = 0; i < n; i++) {
        hle_pbd_method(noninc ? m : m + 4 * i, w[i]);
    }
}

/* The fixed-function transform state the NV2A keeps in the programs' constant
 * memory (xemu's NV_IGRAPH_XF_XFCTX rows): composite matrix 0-3, projection
 * 4-7, model-view n 8 + 8n, its inverse 12 + 8n, texgen planes 0x40 + 8t,
 * texture matrix 0x44 + 8t, eye position 0x38, fog plane 0x39. A program
 * reads them there: Wreckless's world draws take their transform from the
 * model-view slots its SetTransform loads, and with them zero (only the
 * fixed-function state had them) the world was not drawn. The constant slot
 * of method m, or -1. */
static int xf_slot(uint32_t m, unsigned *comp)
{
    uint32_t base, row0;
    if (m >= 0x0440 && m < 0x0480) {            /* SET_PROJECTION_MATRIX */
        base = 0x0440, row0 = 0x04;
    } else if (m >= 0x0480 && m < 0x0680) {     /* SET_(INVERSE_)MODEL_VIEW_MATRIX */
        const uint32_t i = (m - 0x0480) >> 2, mat = (i >> 4) & 3, inv = i >> 6;
        *comp = i & 3;
        return (int)(0x08 + 4 * inv + 8 * mat + ((i >> 2) & 3));
    } else if (m >= 0x0680 && m < 0x06C0) {     /* SET_COMPOSITE_MATRIX */
        base = 0x0680, row0 = 0x00;
    } else if (m >= 0x06C0 && m < 0x07C0) {     /* SET_TEXTURE_MATRIX */
        const uint32_t i = (m - 0x06C0) >> 2;
        *comp = i & 3;
        return (int)(0x44 + 8 * (i >> 4) + ((i >> 2) & 3));
    } else if (m >= 0x0840 && m < 0x0940) {     /* SET_TEXGEN_PLANE_S/T/R/Q */
        const uint32_t i = (m - 0x0840) >> 2;
        *comp = i & 3;
        return (int)(0x40 + 8 * (i >> 4) + ((i >> 2) & 3));
    } else if (m >= 0x09D0 && m < 0x09E0) {     /* SET_FOG_PLANE */
        base = 0x09D0, row0 = 0x39;
    } else if (m >= 0x0A50 && m < 0x0A60) {     /* SET_EYE_POSITION */
        base = 0x0A50, row0 = 0x38;
    } else {
        return -1;
    }
    const uint32_t i = (m - base) >> 2;
    *comp = i & 3;
    return (int)(row0 + (i >> 2));
}

/* LAUNCH_TRANSFORM_PROGRAM: one run of the program at slot start, v0 the
 * last SET_TRANSFORM_DATA, its writes going to the constants (D3D's vertex
 * state shaders, RunVertexStateShader), on the CPU as xemu does. Wreckless
 * builds each object's transform so; ignored, its world drew nothing. */
static void launch_state_program(uint32_t start)
{
    static struct {
        Nv2aVshProgram prog;
        uint64_t hash;                  /* its slots' (the program memory changes as the title
                                           switches programs, the state programs stay) */
        bool parsed, ok;
    } cache[HLE_VSH_MAX_SLOTS];
    if (start >= HLE_VSH_MAX_SLOTS) {
        return;
    }
    uint32_t n = 0;
    while (start + n < HLE_VSH_MAX_SLOTS && !(g_pd.pmem[start + n++][3] & 1)) {
    }
    const uint64_t h = XXH3_64bits(g_pd.pmem[start], 16 * n);
    typeof(cache[0]) *c = &cache[start];
    if (!c->parsed || c->hash != h) {
        if (c->ok) {
            nv2a_vsh_program_destroy(&c->prog);
        }
        c->ok = nv2a_vsh_parse_program(&c->prog, g_pd.pmem[start], n) == NV2AVPR_SUCCESS;
        c->parsed = true;
        c->hash = h;
        if (!c->ok) {
            static unsigned logged;
            if (logged++ < 4) {
                hle_log("hakuX-hle-pb", "state program at %u: not a program it can run", start);
            }
            return;
        }
    }
    static float k[HLE_VSH_CONSTANTS * 4];
    memcpy(k, g_pd.consts, sizeof(k));
    Nv2aVshCPUXVSSExecutionState xs;
    Nv2aVshExecutionState st = nv2a_vsh_emu_initialize_xss_execution_state(&xs, k);
    memcpy(xs.input_regs, g_pd.xdata, sizeof(xs.input_regs));
    bool wrote[HLE_VSH_CONSTANTS] = { false };
    nv2a_vsh_emu_execute_track_context_writes(&st, &c->prog, wrote);
    for (unsigned i = 0; i < HLE_VSH_CONSTANTS; i++) {
        if (wrote[i] && memcmp(g_pd.consts[i], &k[4 * i], 16)) {
            memcpy(g_pd.consts[i], &k[4 * i], 16);
            g_pd.cgen++;
        }
    }
}

/* The methods hle_pbd_method does more for than keep (by method / 4): vertex
 * data, program and constants and their load points, the viewport, the
 * fixed-function transform state (xf_slot), state programs, the draws, the
 * targets and clears, the swap. The rest (most of a frame's state) is stored and done
 * with, past none of the ranges and switches below. */
static const bool k_pbd_acts[2048] = {
    [0x0440 / 4 ... 0x07BC / 4] = true,         /* xf_slot's matrices */
    [0x0840 / 4 ... 0x093C / 4] = true,
    [0x09D0 / 4 ... 0x09DC / 4] = true,
    [0x0A50 / 4 ... 0x0A5C / 4] = true,
    [NV097_SET_VERTEX3F / 4 ... (NV097_SET_VERTEX4F + 12) / 4] = true,
    [NV097_SET_VERTEX_DATA2F_M / 4 ... (NV097_SET_VERTEX_DATA4F_M + 16 * ATTRS - 4) / 4] = true,
    [NV097_SET_TRANSFORM_PROGRAM / 4 ... (NV097_SET_TRANSFORM_PROGRAM + 0x7C) / 4] = true,
    [NV097_SET_TRANSFORM_CONSTANT / 4 ... (NV097_SET_TRANSFORM_CONSTANT + 0x7C) / 4] = true,
    [NV097_SET_VIEWPORT_OFFSET / 4 ... (NV097_SET_VIEWPORT_OFFSET + 12) / 4] = true,
    [NV097_SET_VIEWPORT_SCALE / 4 ... (NV097_SET_VIEWPORT_SCALE + 12) / 4] = true,
    [NV097_SET_TRANSFORM_PROGRAM_LOAD / 4] = true,
    [NV097_SET_TRANSFORM_CONSTANT_LOAD / 4] = true,
    [NV097_SET_TRANSFORM_DATA / 4 ... NV097_LAUNCH_TRANSFORM_PROGRAM / 4] = true,
    [NV097_SET_ZPASS_PIXEL_COUNT_ENABLE / 4] = true,
    [NV097_SET_BEGIN_END / 4] = true,
    [NV097_ARRAY_ELEMENT16 / 4] = true,
    [NV097_ARRAY_ELEMENT32 / 4] = true,
    [NV097_DRAW_ARRAYS / 4] = true,
    [NV097_INLINE_ARRAY / 4] = true,
    [NV097_SET_WINDOW_CLIP_HORIZONTAL / 4 ... (NV097_SET_WINDOW_CLIP_HORIZONTAL + 0x3C) / 4] = true,
    [NV097_SET_SURFACE_CLIP_HORIZONTAL / 4 ... NV097_SET_SURFACE_ZETA_OFFSET / 4] = true,
    [NV097_SET_CONTROL0 / 4] = true,
    [NV097_SET_WINDOW_CLIP_TYPE / 4] = true,
    [NV097_CLEAR_SURFACE / 4] = true,
    [NV097_FLIP_INCREMENT_WRITE / 4] = true,
};

void hle_pbd_method(uint32_t m, uint32_t v)
{
    if (!g_pd.on || m >= 0x2000) {
        return;
    }
    if (g_pd.in_draw && g_pd.ndm < 12) {     /* debug: what an empty draw held */
        g_pd.dm[g_pd.ndm++] = m << 16 | (v & 0xFFFF);
    }
    if (g_pd.r[m >> 2] != v && (g_ff_regs[m >> 8] >> ((m >> 2) & 63) & 1)) {
        g_pd.ffgen++;                       /* (D3D sends matrices again unchanged) */
    }
    g_pd.r[m >> 2] = v;
    if (!k_pbd_acts[m >> 2]) {
        return;
    }
    if (vertex_data(m, v)) {
        return;
    }
    if (m >= NV097_SET_TRANSFORM_PROGRAM && m < NV097_SET_TRANSFORM_PROGRAM + 0x80) {
        unsigned comp = (m >> 2) & 3;
        if (g_pd.pload < HLE_VSH_MAX_SLOTS) {
            g_pd.pmem[g_pd.pload][comp] = v;
            g_pd.pgen++;
        }
        g_pd.pload += comp == 3;
        return;
    }
    if (m >= NV097_SET_TRANSFORM_CONSTANT && m < NV097_SET_TRANSFORM_CONSTANT + 0x80) {
        unsigned comp = (m >> 2) & 3;
        if (g_pd.cload < HLE_VSH_CONSTANTS) {
            g_pd.consts[g_pd.cload][comp] = v;
            g_pd.cgen++;
        }
        g_pd.cload += comp == 3;
        return;
    }
    if (m >= NV097_SET_VIEWPORT_OFFSET && m < NV097_SET_VIEWPORT_OFFSET + 16) {
        g_pd.consts[VPOFF][(m >> 2) & 3] = v;
        g_pd.cgen++;
        return;
    }
    if (m < 0x0A60) {
        unsigned comp;
        const int slot = xf_slot(m, &comp);
        if (slot >= 0) {
            if (g_pd.consts[slot][comp] != v) {
                g_pd.consts[slot][comp] = v;
                g_pd.cgen++;
            }
            return;
        }
    }
    if (m >= NV097_SET_VIEWPORT_SCALE && m < NV097_SET_VIEWPORT_SCALE + 16) {
        g_pd.consts[VPSCL][(m >> 2) & 3] = v;
        g_pd.cgen++;
        return;
    }
    switch (m) {
    case NV097_SET_TRANSFORM_PROGRAM_LOAD:
        g_pd.pload = v;
        break;
    case NV097_SET_TRANSFORM_CONSTANT_LOAD:
        g_pd.cload = v;
        break;
    case NV097_SET_TRANSFORM_DATA:
    case NV097_SET_TRANSFORM_DATA + 4:
    case NV097_SET_TRANSFORM_DATA + 8:
    case NV097_SET_TRANSFORM_DATA + 12:
        g_pd.xdata[(m >> 2) & 3] = v;
        break;
    case NV097_LAUNCH_TRANSFORM_PROGRAM:
        launch_state_program(v);
        break;
    case NV097_SET_ZPASS_PIXEL_COUNT_ENABLE:
        if (v & 1) {
            vis_begin();
        }
        break;
    case NV097_SET_BEGIN_END:
        if (v) {
            g_pd.in_draw = true;
            g_pd.prim = v;
            g_pd.nidx = g_pd.nimm = g_pd.ninl = 0;
            g_pd.ndm = 0;
        } else if (g_pd.in_draw) {
            g_pd.in_draw = false;
            draw();
        }
        break;
    case NV097_ARRAY_ELEMENT16:
        push_index(v & 0xFFFF);
        push_index(v >> 16);
        break;
    case NV097_ARRAY_ELEMENT32:
        push_index(v);
        break;
    case NV097_DRAW_ARRAYS: {
        uint32_t first = v & 0x00FFFFFFu, count = (v >> 24) + 1;
        for (uint32_t i = 0; i < count; i++) {
            push_index(first + i);
        }
        break;
    }
    case NV097_INLINE_ARRAY:
        if (g_pd.in_draw && g_pd.ninl < MAX_INLINE) {
            g_pd.inl[g_pd.ninl++] = v;
        }
        break;
    default:
        break;
    }
    if (m - NV097_SET_WINDOW_CLIP_HORIZONTAL < 0x40) {
        g_pd.rt_dirty = true;               /* the window clip's rectangles */
    }
    switch (m) {
    case NV097_SET_SURFACE_CLIP_HORIZONTAL:
    case NV097_SET_SURFACE_CLIP_VERTICAL:
    case NV097_SET_SURFACE_FORMAT:
    case NV097_SET_SURFACE_PITCH:
    case NV097_SET_SURFACE_COLOR_OFFSET:
    case NV097_SET_SURFACE_ZETA_OFFSET:
    case NV097_SET_CONTROL0:
        g_pd.rt_dirty = true;
        break;
    case NV097_SET_WINDOW_CLIP_TYPE:
        g_pd.rt_dirty = true;
        break;
    case NV097_CLEAR_SURFACE:
        clear(v);
        break;
    case NV097_FLIP_INCREMENT_WRITE:
        swap();
        break;
    default:
        break;
    }
}

/* ---- savestates (pbstate.h) ---- */

/* A savestate's swizzled colour targets (render-to-texture, pitch 0): their
 * images read back packed into the arena, then swizzled into guest memory
 * as the NV2A's memory holds them; writeback_range copies linear rows only.
 * A load defines the textures over them from memory: Conker renders its
 * save screen's 32 x 32 lighting map once, as the screen opens, and after a
 * load the frame and pages sampled what the memory held before (rainbow). */
#define SWZ_PENDING 16
static struct {
    uint32_t id, pa, len, w, h, bpp;
    uint8_t *p;
} g_swz[SWZ_PENDING];
static unsigned g_nswz;
static const uint8_t k_swz_sentinel[16] = { 0x5A, 0xC3, 0x96, 0x0F, 0xE1, 0x78, 0x3C, 0xA5,
                                            0x5A, 0xC3, 0x96, 0x0F, 0xE1, 0x78, 0x3C, 0xA5 };

static unsigned swz_land(void)
{
    unsigned n = 0;
    if (!g_nswz) {
        return 0;
    }
    kick();
    hle_tl_wait(hle_fe_last_value());
    for (unsigned i = 0; i < g_nswz; i++) {
        uint8_t *dst = hle_pa_ptr(g_swz[i].pa, g_swz[i].len);
        /* the back end leaves the arena alone for an image never rendered */
        if (!dst || !memcmp(g_swz[i].p, k_swz_sentinel, MIN(g_swz[i].len, (uint32_t)sizeof(k_swz_sentinel)))) {
            continue;
        }
        const HleXgRect r = { 0, 0, g_swz[i].w, g_swz[i].h };
        hle_xg_swizzle_rect(g_swz[i].p, g_swz[i].w * g_swz[i].bpp, &r, dst, g_swz[i].w, g_swz[i].h, 0, 0,
                            g_swz[i].bpp);
        hle_mem_mark_written(g_swz[i].pa, g_swz[i].len);    /* its cache lines, before the GPU reads it */
        PbObj *o = obj_of(g_swz[i].id);
        if (o) {
            o->bind_hash = mem_sample_hash(g_swz[i].pa, g_swz[i].len);  /* the memory is its image now */
        }
        n++;
    }
    g_nswz = 0;
    return n;
}

/* Another target over o's memory drawn after it (the memory's last writer). */
static bool newer_over(const PbObj *o, uint32_t len)
{
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        const PbObj *x = &g_pd.objs[i];
        const HleFmtInfo *xi = x != o && x->id && !x->cube ? hle_fmt_info(x->d.xfmt) : NULL;
        const uint32_t xl = !xi ? 0 : x->d.pitch ? x->d.pitch * x->d.h : x->d.w * x->d.h * (xi->bpp / 8);
        if (xl && x->written > o->written && x->d.pa < o->d.pa + len && x->d.pa + xl > o->d.pa) {
            return true;
        }
    }
    return false;
}

static void park_swizzled(void)
{
    unsigned n = 0, skipped = 0, reused = 0;
    for (unsigned i = 0; i < g_pd.nobjs; i++) {
        const PbObj *o = &g_pd.objs[i];
        const HleFmtInfo *fi = o->id && !o->cube && !o->d.pitch ? hle_fmt_info(o->d.xfmt) : NULL;
        if (!fi || !(fi->flags & HLE_FI_SWZ) || (fi->flags & (HLE_FI_DEPTH | HLE_FI_DXT)) || fi->bpp < 8 ||
            !o->written) {
            continue;
        }
        const uint32_t bpp = fi->bpp / 8, len = o->d.w * o->d.h * bpp;
        /* the title's data there now: a texture took the memory, another
         * target was drawn over it, or the title wrote it since the bind */
        if (obj_superseded(o) || newer_over(o, len) || mem_sample_hash(o->d.pa, len) != o->bind_hash) {
            reused++;
            continue;
        }
        uint8_t *p = NULL;
        uint32_t off = g_nswz < SWZ_PENDING ? arena(len, &p) : HLE_ARENA_FULL;
        if (off == HLE_ARENA_FULL) {
            n += swz_land();                /* room for the rest */
            off = arena(len, &p);
            if (off == HLE_ARENA_FULL) {
                skipped++;
                continue;
            }
        }
        memcpy(p, k_swz_sentinel, MIN(len, (uint32_t)sizeof(k_swz_sentinel)));
        HleCmdReadback *rb = begin(HLE_OP_READBACK, sizeof(*rb));
        memset(rb, 0, sizeof(*rb));
        rb->value = hle_fe_next_value();    /* an arena readback submits: a value of its own */
        rb->surf = o->id;
        rb->arena_off = off;
        rb->w = o->d.w;
        rb->h = o->d.h;
        hle_fe_commit();
        g_swz[g_nswz++] = (typeof(g_swz[0])){ o->id, o->d.pa, len, o->d.w, o->d.h, bpp, p };
    }
    n += swz_land();
    hle_log("hakuX-hle-pb", "savestate: %u swizzled surfaces written back, %u whose memory the title reused kept%s",
            n, reused, skipped ? " (some skipped: arena full)" : "");
}

void hle_pbd_park(void)
{
    if (!g_pd.on) {
        return;
    }
    if (g_pd.device) {
        /* the colour targets the GPU drew since the CPU last wrote their memory */
        writeback_range(0, (uint32_t)hle_ram_size(), hle_fe_last_value() + 1, true, "savestate");
        park_swizzled();
    }
    kick();                                 /* with everything else gathered */
    hle_tl_wait(hle_fe_last_value());
}

void hle_pbd_restored(void)
{
    g_restored_until = g_pd.swaps + 120;
    g_restored_display = true;
}

_Static_assert(sizeof(((HlePbdState *)0)->pmem) == sizeof(g_pd.pmem), "pmem");
_Static_assert(sizeof(((HlePbdState *)0)->consts) == sizeof(g_pd.consts), "consts");
_Static_assert(sizeof(((HlePbdState *)0)->cur) == sizeof(g_pd.cur), "cur");
_Static_assert(sizeof(((HlePbdState *)0)->r) == sizeof(g_pd.r), "r");

void hle_pbd_state_get(HlePbdState *s, const float **imm, const uint32_t **inl, const uint32_t **idx)
{
    memset(s, 0, sizeof(*s));
    memcpy(s->r, g_pd.r, sizeof(s->r));
    memcpy(s->pmem, g_pd.pmem, sizeof(s->pmem));
    s->pload = g_pd.pload;
    s->cload = g_pd.cload;
    memcpy(s->consts, g_pd.consts, sizeof(s->consts));
    memcpy(s->cur, g_pd.cur, sizeof(s->cur));
    s->in_draw = g_pd.in_draw;
    s->prim = g_pd.prim;
    s->nimm = g_pd.nimm;
    s->ninl = g_pd.ninl;
    s->nidx = g_pd.nidx;
    s->vis_open = g_pd.vis_open;
    s->clears = g_pd.clears;
    s->swaps = g_pd.swaps;
    s->draws = g_pd.draws;
    /* the display once settled: not while a load's first swap is still to
     * size it (0, as a v1 state), and a loaded one no device took yet */
    const bool settled = g_pd.device && !g_restored_display;
    s->disp_w = settled ? g_pd.disp_w : g_pd.device ? 0 : g_saved_disp.w;
    s->disp_h = settled ? g_pd.disp_h : g_pd.device ? 0 : g_saved_disp.h;
    s->disp_moded = settled ? g_disp_moded : !g_pd.device && g_saved_disp.moded;
    *imm = g_pd.imm;
    *inl = g_pd.inl;
    *idx = g_pd.idx;
}

bool hle_pbd_state_set(const HlePbdState *s, const float *imm, const uint32_t *inl, const uint32_t *idx)
{
    if (s->nimm > MAX_IMM || s->ninl > MAX_INLINE || s->nidx > g_pd.cap) {
        return false;
    }
    memcpy(g_pd.r, s->r, sizeof(g_pd.r));
    memcpy(g_pd.pmem, s->pmem, sizeof(g_pd.pmem));
    g_pd.pgen++;
    g_pd.pload = s->pload;
    g_pd.cload = s->cload;
    memcpy(g_pd.consts, s->consts, sizeof(g_pd.consts));
    memcpy(g_pd.cur, s->cur, sizeof(g_pd.cur));
    g_pd.in_draw = s->in_draw;
    g_pd.prim = s->prim;
    g_pd.nimm = s->nimm;
    g_pd.ninl = s->ninl;
    g_pd.nidx = s->nidx;
    memcpy(g_pd.imm, imm, (size_t)s->nimm * ATTRS * 4 * sizeof(float));
    memcpy(g_pd.inl, inl, (size_t)s->ninl * sizeof(uint32_t));
    memcpy(g_pd.idx, idx, (size_t)s->nidx * sizeof(uint32_t));
    g_pd.clears = s->clears;
    g_pd.swaps = s->swaps;
    __atomic_store_n(&g_pd.last_swap_ns, hle_now_ns(), __ATOMIC_RELAXED);
    g_pd.draws = s->draws;
    if (s->vis_open) {
        /* the test's draws so far were counted by the run that saved */
        hle_log("hakuX-hle-pb", "savestate: a visibility test was open; it counts from here");
        vis_begin();
    }
    g_pd.rt_dirty = true;                   /* the targets bound again from the methods */
    g_pd.cgen++;
    g_pd.ffgen++;
    g_pd.st_sent = false;
    hle_pbd_restored();
    /* the display the state's device had (v2): the device made at the next
     * bind takes it, or the first swap (restored_display), not the target
     * bound then */
    const bool ok = s->disp_w && s->disp_h && s->disp_w <= 4096 && s->disp_h <= 4096;  /* as sync_rt */
    g_saved_disp.w = ok ? s->disp_w : 0;
    g_saved_disp.h = ok ? s->disp_h : 0;
    g_saved_disp.moded = ok && s->disp_moded;
    /* Older Arctic Thunder states can carry the inferred 720-pixel SD
     * width even when the game never sets the scanout mode again. */
    if (g_hle.title.xbe.title_id == ARCTIC_THUNDER_TITLE_ID && g_saved_disp.moded &&
        g_saved_disp.w == 720 && (g_saved_disp.h == 480 || g_saved_disp.h == 576)) {
        g_saved_disp.w = 640;
    }
    return true;
}
