/*
 * hakuX HLE GPU — strip batching.
 *
 * A title draws its meshes as many short triangle strips with nothing
 * changing between them (Blinx: ~500k strip draws a second, state every ~20
 * draws), and the GPU pays ~1.7 us per draw whatever it renders. A run of
 * strip (or fan) draws that records nothing in between becomes one indexed
 * draw: each strip's vertices as 32-bit indices in a per-frame-slot buffer,
 * the strips separated by primitive restart, so the GPU draws exactly the
 * same triangles. vertexOffset is the run's first vertex, so gl_VertexIndex
 * keeps the value each draw gave it.
 *
 * The held draws are recorded before anything else: every recording command
 * in the device table goes through a wrapper (batch_wrap.h) that records them
 * first. A run of one is recorded as the plain draw it was.
 */
#include "hw/xbox/hle/base.h"
#include "hw/xbox/hle/vk/batch.h"

#include "hw/xbox/hle/hle.h"
#include "hw/xbox/hle/vk/vkdev.h"

#ifdef __ANDROID__
#include <sys/system_properties.h>
#include "hw/xbox/hle/prop.h"
#endif

void hle_draw_ibuf_lost(void);

/* Indices per frame slot (4 MiB each, one slot per command buffer in
 * flight): a run that would not fit is recorded as it stands and a new one
 * starts. */
#define SLOT_INDICES (1u << 20)
#define SLOTS        HLE_FRAMES
#define RESTART      0xFFFFFFFFu

static struct VolkDeviceTable R;    /* the real entry points */

typedef struct BatchSlot {
    VkBuffer buf;
    VkDeviceMemory mem;
    uint32_t *map;
    uint32_t capacity, demand;
} BatchSlot;
static BatchSlot slots[SLOTS], *current;
static bool reserve_indices(BatchSlot *slot, uint32_t need);

static struct {
    bool on;
    uint32_t pos;        /* the current slot's first index, the next free */
    /* the run held */
    VkCommandBuffer cb;             /* NULL: none */
    VkPrimitiveTopology prim;
    uint32_t first, count;          /* its first draw, as it came */
    uint32_t base;                  /* vertexOffset of the merged draw */
    uint32_t istart, n;             /* its indices (absolute index, count); n = 0: not written */
    uint32_t draws;
    uint64_t batches, merged;
} g_b;

/* Records the run held on cb: the plain draw for a run of one. */
static void flush(void)
{
    VkCommandBuffer cb = g_b.cb;
    g_b.cb = VK_NULL_HANDLE;
    if (g_b.draws == 1) {
        R.vkCmdDraw(cb, g_b.count, 1, g_b.first, 0);
        return;
    }
    R.vkCmdBindIndexBuffer(cb, current->buf, (VkDeviceSize)g_b.istart * 4, VK_INDEX_TYPE_UINT32);
    R.vkCmdSetPrimitiveRestartEnable(cb, VK_TRUE);
    R.vkCmdDrawIndexed(cb, g_b.n, 1, 0, (int32_t)g_b.base, 0);
    R.vkCmdSetPrimitiveRestartEnable(cb, VK_FALSE);
    hle_draw_ibuf_lost();               /* the draw path's index buffer is no longer bound */
    g_b.batches++;
    g_b.merged += g_b.draws;
}

/* Anything recorded on cb comes after the held run. */
static inline void batch_before(VkCommandBuffer cb)
{
    if (g_b.cb == cb && cb) {
        flush();
    }
}

#include "hw/xbox/hle/vk/batch_wrap.h"

void hle_batch_install(struct VolkDeviceTable *t)
{
    R = *t;
    wrap_table(t);
}

/* Writes a strip's indices (relative to the run's base) at the slot's head. */
static bool put(uint32_t first, uint32_t count, bool restart)
{
    uint32_t need = count + (restart ? 1 : 0);
    if (first < g_b.base) return false;
    if (need > current->capacity - g_b.pos) {
        current->demand = SLOT_INDICES;
        return false;
    }
    uint32_t *p = current->map + g_b.pos;
    if (restart) {
        *p++ = RESTART;
    }
    for (uint32_t i = 0; i < count; i++) {
        p[i] = first - g_b.base + i;
    }
    g_b.pos += need;
    g_b.n += need;
    return true;
}

bool hle_batch_draw(VkCommandBuffer cb, VkPrimitiveTopology prim, uint32_t first, uint32_t count)
{
    if (!g_b.on || !count || !current) {
        return false;
    }
    if (g_b.cb == cb && g_b.prim == prim) {
        if (g_b.draws == 1) {           /* a second strip: the first goes in as indices too */
            if (first < g_b.base || (!current->map && (current->demand || !reserve_indices(current, 65536)))) {
                if (!current->map) current->demand = 1;
                flush();
                goto start;
            }
            if (g_b.count >= current->capacity - g_b.pos ||
                count > current->capacity - g_b.pos - g_b.count - 1) {
                current->demand = SLOT_INDICES;
                flush();
                goto start;
            }
            g_b.istart = g_b.pos;
            g_b.n = 0;
            if (!put(g_b.first, g_b.count, false)) {
                flush();
                goto start;
            }
        }
        uint32_t pos = g_b.pos, n = g_b.n;
        if (put(first, count, true)) {
            g_b.draws++;
            return true;
        }
        g_b.pos = pos;
        g_b.n = n;
        flush();
    } else if (g_b.cb) {
        flush();
    }
start:
    g_b.cb = cb;
    g_b.prim = prim;
    g_b.first = first;
    g_b.count = count;
    g_b.base = first;
    g_b.draws = 1;
    g_b.n = 0;
    return true;
}

void hle_batch_slot(unsigned slot)
{
    /* The old fence for this slot is complete. Never resize a buffer in use. */
    current = &slots[slot % SLOTS];
    if (current->demand && current->capacity < SLOT_INDICES)
        reserve_indices(current, MIN(current->capacity * 2, SLOT_INDICES));
    current->demand = 0;
    g_b.pos = 0;
}

void hle_batch_flush(VkCommandBuffer cb)
{
    batch_before(cb);
}

void hle_batch_stats(uint64_t *batches, uint64_t *merged)
{
    *batches = g_b.batches;
    *merged = g_b.merged;
}

static bool batch_wanted(void)
{
    const char *e = getenv("HAKUX_HLE_BATCH");
    if (e) {
        return atoi(e) != 0;
    }
#ifdef __ANDROID__
    char v[PROP_VALUE_MAX] = "";
    if (hle_prop_get("debug.hakux.batch", v) > 0 && v[0]) {
        return atoi(v) != 0;
    }
#endif
    return true;
}

void hle_batch_init(void)
{
    if (g_b.on || !batch_wanted()) {
        hle_log("hakuX-hle-back", "strip batching %s", g_b.on ? "on" : "off");
        return;
    }
    if (!g_hvk.caps.eds2) {             /* restart is the pipelines' then, off (vk/draw.c) */
        hle_log("hakuX-hle-back", "strip batching off: no dynamic primitive restart");
        return;
    }
    g_b.on = true;
    hle_log("hakuX-hle-back", "strip batching on (lazy index slots)");
}

static bool reserve_indices(BatchSlot *slot, uint32_t need)
{
    if (!need) return false;
    const VkDeviceSize size = (VkDeviceSize)need * 4;
    BatchSlot next = {.capacity = need};
    VkBufferCreateInfo bci = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = size,
        .usage = VK_BUFFER_USAGE_INDEX_BUFFER_BIT, .sharingMode = VK_SHARING_MODE_EXCLUSIVE };
    if (R.vkCreateBuffer(g_hvk.dev, &bci, NULL, &next.buf) != VK_SUCCESS) {
        next.buf = VK_NULL_HANDLE;
        return false;
    }
    VkMemoryRequirements req;
    R.vkGetBufferMemoryRequirements(g_hvk.dev, next.buf, &req);
    VkMemoryPropertyFlags hv = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    int mt = hle_vk_memtype(req.memoryTypeBits, hv | VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, 0);
    if (mt < 0) {
        mt = hle_vk_memtype(req.memoryTypeBits, hv, 0);
    }
    VkMemoryAllocateInfo mai = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .allocationSize = req.size, .memoryTypeIndex = (uint32_t)mt };
    if (mt < 0 || R.vkAllocateMemory(g_hvk.dev, &mai, NULL, &next.mem) != VK_SUCCESS) {
        R.vkDestroyBuffer(g_hvk.dev, next.buf, NULL);
        next.buf = VK_NULL_HANDLE;
        hle_log("hakuX-hle-back", "strip batching: index allocation deferred");
        return false;
    }
    if (R.vkBindBufferMemory(g_hvk.dev, next.buf, next.mem, 0) != VK_SUCCESS ||
        R.vkMapMemory(g_hvk.dev, next.mem, 0, size, 0, (void **)&next.map) != VK_SUCCESS) {
        R.vkDestroyBuffer(g_hvk.dev, next.buf, NULL);
        R.vkFreeMemory(g_hvk.dev, next.mem, NULL);
        return false;
    }
    if (slot->map) {
        R.vkUnmapMemory(g_hvk.dev, slot->mem);
        R.vkDestroyBuffer(g_hvk.dev, slot->buf, NULL);
        R.vkFreeMemory(g_hvk.dev, slot->mem, NULL);
    }
    *slot = next;
    hle_log("hakuX-hle-back", "strip slot indices %u KiB", need / 256);
    return true;
}
