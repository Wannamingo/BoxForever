/* QA capture of the native HLE command stream. The prefix establishes all
 * surfaces and feedback dependencies, including those from previous frames.
 * Uploads are copied before dispatch; replay relocates them into its own arena. */
#include "hw/xbox/hle/base.h"
#include "hw/xbox/hle/hle.h"
#include "hw/xbox/hle/front/fe.h"
#include "hw/xbox/hle/host.h"
#include "hw/xbox/hle/pb/pbres.h"
#include "hw/xbox/hle/vk/back.h"
#include "hw/xbox/hle/vk/gpu_capture.h"
#include "hw/xbox/hle/vk/guest_ram.h"
#include "hw/xbox/hle/vk/render_scale.h"

#include <stddef.h>
#include <stdio.h>

enum { CAP_BYTES = 512 << 20, ARENA_BYTES = 64 << 20, CMD_BYTES = 8192, REFS = 24 };
static const char k_magic[8] = {'B','F','N','V','2','A','0','1'};
typedef struct CaptureHeader { char magic[8]; uint32_t swap, scale; } CaptureHeader;
typedef struct Record { uint32_t op, len, refs; } Record;
typedef struct Ref { uint32_t field, bias; } Ref;

static FILE *g_capture;
static uint32_t *g_sizes;
static uint32_t g_target, g_swaps, g_scale;
static uint32_t g_replay_swaps;
static size_t g_bytes;

uint32_t hle_gpu_replay_scale(void) { return g_scale; }

void hle_gpu_replay_rendered(void)
{
    if (g_scale) __atomic_add_fetch(&g_replay_swaps, 1, __ATOMIC_RELEASE);
}

bool hle_gpu_capture_start(const char *path, uint32_t frame)
{
    if (!frame || g_sizes) return false;
    g_sizes = calloc(ARENA_BYTES / 16, sizeof(*g_sizes));
    if (!g_sizes) return false;
    g_capture = fopen(path, "wbx");
    if (g_capture) {
        g_target = frame;
        CaptureHeader header = {.swap = frame, .scale = hle_host_render_scale()};
        memcpy(header.magic, k_magic, sizeof(k_magic));
        if (fwrite(&header, sizeof(header), 1, g_capture) == 1) return true;
        fclose(g_capture);
        g_capture = NULL;
    }
    free(g_sizes);
    g_sizes = NULL;
    return false;
}

void hle_gpu_capture_alloc(uint32_t offset, uint32_t length)
{
    if (g_sizes && offset < ARENA_BYTES)
        __atomic_store_n(&g_sizes[offset / 16], length, __ATOMIC_RELAXED);
}

static bool write_part(const void *src, size_t size)
{
    if (size > CAP_BYTES - g_bytes || fwrite(src, 1, size, g_capture) != size) return false;
    g_bytes += size;
    return true;
}

/* Command bytes contain object IDs and scalar state. Arena references are
 * enumerated separately so the replayer can use a different arena size. */
static int references(uint32_t op, uint32_t len, const void *payload, Ref refs[REFS])
{
#define EXACT(type) do { if (len != sizeof(type)) return -1; } while (0)
#define REF(type, member, plus) refs[n++] = (Ref){offsetof(type, member), plus}
    int n = 0;
    switch (op) {
    case HLE_OP_DEVICE_CREATE: case HLE_OP_DEVICE_RESET: EXACT(HleCmdDevice); break;
    case HLE_OP_OBJ_CREATE: EXACT(HleCmdObj); break;
    case HLE_OP_OBJ_DESTROY: EXACT(HleCmdObjDestroy); break;
    case HLE_OP_SET_RT: EXACT(HleCmdSetRt); break;
    case HLE_OP_VIEWPORT: EXACT(HleCmdViewport); break;
    case HLE_OP_CLEAR: EXACT(HleCmdClear); break;
    case HLE_OP_SWAP: EXACT(HleCmdSwap); break;
    case HLE_OP_KICK: EXACT(HleCmdFence); break;
    case HLE_OP_STATE: EXACT(HleCmdState); break;
    case HLE_OP_GAMMA: EXACT(HleCmdGamma); break;
    case HLE_OP_COPY: EXACT(HleCmdCopy); break;
    case HLE_OP_ZREAD: EXACT(HleCmdZRead); break;
    case HLE_OP_ZWRITE: EXACT(HleCmdZWrite); break;
    case HLE_OP_STATE_PART: {
        const HleCmdStatePart *p = payload;
        if (len < sizeof(*p) || p->off > sizeof(HleCmdState) || p->len > sizeof(HleCmdState) - p->off ||
            len - sizeof(*p) != p->len) return -1;
        break;
    }
    case HLE_OP_VSH: {
        const HleCmdVsh *p = payload;
        if (len < sizeof(*p) || (len - sizeof(*p)) % 16 || (len - sizeof(*p)) / 16 != p->nslots) return -1;
        break;
    }
    case HLE_OP_OVERLAY:
        EXACT(HleCmdOverlay);
        if (((const HleCmdOverlay *)payload)->on) REF(HleCmdOverlay, arena_off, 0);
        break;
    case HLE_OP_TEX:
        EXACT(HleCmdTex);
        REF(HleCmdTex, arena_off, 0);
        break;
    case HLE_OP_UPLOAD:
        EXACT(HleCmdUpload);
        if (!((const HleCmdUpload *)payload)->arena) return -1;
        REF(HleCmdUpload, arena, 1);
        break;
    case HLE_OP_DRAW: {
        EXACT(HleCmdDraw);
        const HleCmdDraw *p = payload;
        if (p->guest_vb || p->nbind > HLE_DRAW_MAX_BIND) return -1;
        if (p->nbind) {
            for (unsigned i = 0; i < p->nbind; ++i)
                refs[n++] = (Ref){offsetof(HleCmdDraw, bind_off) + i * sizeof(uint32_t), 0};
        } else if (p->vb_len) REF(HleCmdDraw, vb_off, 0);
        if (p->ib_off != UINT32_MAX) REF(HleCmdDraw, ib_off, 0);
        if (p->vsh) REF(HleCmdDraw, consts_off, 0);
        if (p->ff_ubo != HLE_DRAW_NO_UBO) REF(HleCmdDraw, ff_ubo, 0);
        if (p->diffuse_cur) REF(HleCmdDraw, diffuse_cur, 1);
        break;
    }
    default: return -1;
    }
#undef REF
#undef EXACT
    return n;
}

static bool record(const HleCmdHdr *cmd)
{
    /* A readback's CPU-side effects are already represented by any later
     * upload. Preserve submit boundaries, and omit writes into a guest. */
    const void *payload = hle_cmd_payload(cmd);
    uint32_t op = cmd->op, len = cmd->len;
    HleCmdFence fence;
    if (op == HLE_OP_VIS_BEGIN || op == HLE_OP_VIS_END) return true;
    if (op == HLE_OP_READBACK) {
        fence.value = ((const HleCmdReadback *)payload)->value;
        if (!fence.value) return true;
        op = HLE_OP_KICK;
        len = sizeof(fence);
        payload = &fence;
    }
    Ref refs[REFS];
    int count = references(op, len, payload, refs);
    if (count < 0 || len > CMD_BYTES) return false;
    const Record r = {op, len, count};
    if (!write_part(&r, sizeof(r)) || !write_part(payload, len)) return false;
    for (int i = 0; i < count; ++i) {
        uint32_t offset;
        memcpy(&offset, (const uint8_t *)payload + refs[i].field, sizeof(offset));
        offset -= refs[i].bias;
        if (offset >= g_harena.alloc.size || offset % 16) return false;
        const uint32_t bytes = __atomic_load_n(&g_sizes[offset / 16], __ATOMIC_RELAXED);
        if (!bytes || bytes > g_harena.alloc.size - offset || !write_part(&bytes, sizeof(bytes)) ||
            !write_part(g_harena.map + offset, bytes)) return false;
    }
    return true;
}

void hle_gpu_capture_cmd(const HleCmdHdr *cmd)
{
    if (!g_capture) return;
    bool ok = record(cmd);
    if (ok && (cmd->op != HLE_OP_SWAP || ++g_swaps < g_target)) return;
    const Record end = {0};
    if (ok) ok = write_part(&end, sizeof(end));
    if (fclose(g_capture)) ok = false;
    g_capture = NULL;
    if (ok) hle_log("hakuX-gpu-capture", "capture finished at swap %u", g_swaps);
    else hle_log("hakuX-gpu-capture", "capture incomplete after swap %u, op %u: upload or file limit", g_swaps, cmd->op);
}

static bool replay_commands(FILE *file, uint32_t target, uint32_t limit, uint32_t skip)
{
    uint32_t swaps = 0, draws = 0;
    unsigned commands = 0;
    bool device = false, ok = false;
    for (;;) {
        Record r;
        _Alignas(8) uint8_t payload[CMD_BYTES];
        if (fread(&r, sizeof(r), 1, file) != 1) break;
        if (!r.op) {
            ok = device && swaps == target && fgetc(file) == EOF;
            break;
        }
        if (++commands > 4000000 || r.len > sizeof(payload) || r.refs > REFS ||
            fread(payload, 1, r.len, file) != r.len) break;
        Ref refs[REFS];
        const int count = references(r.op, r.len, payload, refs);
        if (count < 0 || (uint32_t)count != r.refs) break;
        const bool selected = swaps + 1 == target;
        bool omit = false;
        if (r.op == HLE_OP_DRAW && selected) {
            ++draws;
            omit = draws > limit || draws == skip;
            const HleCmdDraw *d = (const HleCmdDraw *)payload;
            if (limit != UINT32_MAX || skip)
                hle_log("hakuX-gpu-capture", "draw %u vertices/indices %u textures %u/%u/%u/%u%s",
                    draws, d->count, d->tex[0], d->tex[1], d->tex[2], d->tex[3], omit ? " omitted" : "");
        }
        for (int i = 0; i < count; ++i) {
            uint32_t bytes;
            if (fread(&bytes, sizeof(bytes), 1, file) != 1 || !bytes || bytes > g_harena.alloc.size)
                return false;
            if (omit) {
                if (fseek(file, (long)bytes, SEEK_CUR)) return false;
                continue;
            }
            uint8_t *dst;
            uint32_t offset = hle_draw_arena_alloc(bytes, &dst);
            if (offset == HLE_ARENA_FULL || fread(dst, 1, bytes, file) != bytes) return false;
            offset += refs[i].bias;
            memcpy(payload + refs[i].field, &offset, sizeof(offset));
        }
        if (omit) continue;
        if (r.op == HLE_OP_DEVICE_CREATE || r.op == HLE_OP_DEVICE_RESET) {
            const HleCmdDevice *d = (const HleCmdDevice *)payload;
            if (d->nsurf > HLE_CMD_MAX_SURF || !d->disp_w || !d->disp_h || d->disp_w > 8192 || d->disp_h > 8192)
                return false;
            device = true;
        } else if (r.op == HLE_OP_SWAP) {
            HleCmdSwap *c = (HleCmdSwap *)payload;
            if (!device || ++swaps > target) break;
            c->value = hle_fe_next_value();
            c->dump_off = HLE_SWAP_NO_DUMP;
        } else if (r.op == HLE_OP_KICK) {
            HleCmdFence *c = (HleCmdFence *)payload;
            if (c->value) c->value = hle_fe_next_value();
        } else if (r.op == HLE_OP_OBJ_DESTROY) {
            ((HleCmdObjDestroy *)payload)->after = hle_fe_last_value() + 1;
        }
        memcpy(hle_fe_begin_raw((uint16_t)r.op, r.len), payload, r.len);
        hle_fe_commit();
    }
    if (ok) {
        hle_back_urgent();
        ok = hle_tl_wait(hle_fe_last_value());
        while (ok && __atomic_load_n(&g_replay_swaps, __ATOMIC_ACQUIRE) < target) {
            if (hle_vk_lost()) return false;
            g_usleep(1000);
        }
    }
    return ok;
}

bool hle_gpu_replay(const char *path, uint32_t draw_limit, uint32_t skip_draw, const char *inspect)
{
    unsigned x = 0, y = 0, surface = 0;
    const bool pixel = inspect && *inspect;
    if (pixel && sscanf(inspect, "%u,%u,%u", &x, &y, &surface) < 2) return false;
    FILE *file = fopen(path, "rb");
    if (!file) return false;
    CaptureHeader header;
    Record footer;
    bool ok = fseek(file, 0, SEEK_END) == 0 && ftell(file) >= (long)(sizeof(header) + sizeof(footer)) &&
        ftell(file) <= CAP_BYTES + (long)sizeof(header) &&
        fseek(file, -(long)sizeof(footer), SEEK_END) == 0 && fread(&footer, sizeof(footer), 1, file) == 1 &&
        !footer.op && !footer.len && !footer.refs && fseek(file, 0, SEEK_SET) == 0 &&
        fread(&header, sizeof(header), 1, file) == 1 && !memcmp(header.magic, k_magic, sizeof(k_magic)) &&
        header.swap && header.scale >= HLE_SCALE_MIN && header.scale <= HLE_SCALE_MAX;
    if (ok) {
        g_scale = header.scale;
        if (inspect) hle_back_replay_inspect(header.swap, pixel, x, y, surface);
        ok = hle_back_start() == 0 && replay_commands(file, header.swap, draw_limit, skip_draw);
    }
    fclose(file);
    return ok;
}
