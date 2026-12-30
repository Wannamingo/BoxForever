/*
 * hakuX HLE GPU — Vulkan driver quirks (see quirks.h).
 */
#include "hw/xbox/hle/base.h"
#include "hw/xbox/hle/vk/quirks.h"

#include "hw/xbox/hle/hle.h"

#ifdef __ANDROID__
#include <sys/system_properties.h>
#include "hw/xbox/hle/prop.h"
#endif

uint32_t g_hle_quirks;

typedef struct HleDriver {
    VkPhysicalDeviceProperties props;
    VkPhysicalDeviceDriverProperties drv;
} HleDriver;

typedef struct HleQuirk {
    uint32_t bit;
    const char *name;
    bool (*on)(const HleDriver *d);     /* the drivers it is on for; NULL: none */
} HleQuirk;

static bool qualcomm_proprietary(const HleDriver *d)
{
    return d->drv.driverID == VK_DRIVER_ID_QUALCOMM_PROPRIETARY;
}

static bool adreno_730_0615_60(const HleDriver *d)
{
    return qualcomm_proprietary(d) && d->props.driverVersion == 0x80267000u &&
           !strcmp(d->props.deviceName, "Adreno (TM) 730");
}

static bool needs_state_after_pipeline(const HleDriver *d)
{
    return adreno_730_0615_60(d) ||
           (g_hle.title.xbe.title_id == 0x4D530064u && qualcomm_proprietary(d) &&
            d->props.driverVersion == 0x802fa01cu &&
            !strcmp(d->props.deviceName, "Adreno (TM) 750"));
}

static bool mesa_turnip(const HleDriver *d)
{
    return d->drv.driverID == VK_DRIVER_ID_MESA_TURNIP;
}

static bool not_turnip(const HleDriver *d)
{
    return !mesa_turnip(d);
}

static bool arm_proprietary(const HleDriver *d)
{
    return d->drv.driverID == VK_DRIVER_ID_ARM_PROPRIETARY;
}

/* Mali hardware, any driver (vendor 0x13B5: Arm's, PanVK) */
static bool mali(const HleDriver *d)
{
    return d->props.vendorID == 0x13B5;
}

static bool not_adreno(const HleDriver *d)
{
    return !qualcomm_proprietary(d) && !mesa_turnip(d);
}

/* PowerVR (vendor 0x1010) before driver 0x00582558 (ARMSX2's and PPSSPP's bound) */
static bool powervr_old(const HleDriver *d)
{
    return d->props.vendorID == 0x1010 && d->props.driverVersion < 0x00582558u;
}

static bool mali_g615(const HleDriver *d)
{
    return mali(d) && strstr(d->props.deviceName, "Mali-G615") != NULL;
}

static bool malisx2_023(const HleDriver *d)
{
    return mali(d) && strstr(d->drv.driverInfo, "malisx2.0.2.3") != NULL;
}

static bool unified(const HleDriver *d)
{
    return mali(d) && (strstr(d->drv.driverInfo, "-Unified.") ||
                      strstr(d->drv.driverInfo, "-unified.") ||
                      strstr(d->drv.driverInfo, ".unified-"));
}

static bool malisx2(const HleDriver *d)
{
    return mali(d) && strstr(d->drv.driverInfo, "malisx2");
}

bool hle_vk_is_malisx2(const VkPhysicalDeviceProperties *props,
                       const VkPhysicalDeviceDriverProperties *drv)
{
    HleDriver d = { .props = *props, .drv = *drv };
    return malisx2(&d) || unified(&d);
}

static bool arm_blob(const HleDriver *d)
{
    return mali(d) && arm_proprietary(d) && !malisx2(d) && !unified(d);
}

static unsigned arm_release(const HleDriver *d)
{
    const char *p = d->drv.driverInfo;
    if (!arm_blob(d) || strncmp(p, "v1.r", 4)) {
        return 0;
    }
    p += 4;
    unsigned release = 0;
    while (*p >= '0' && *p <= '9' && release < 1000) {
        release = release * 10 + (unsigned)(*p++ - '0');
    }
    return *p == 'p' && release < 1000 ? release : 0;
}

static bool g57_arm_r40(const HleDriver *d)
{
    return arm_release(d) == 40 && strstr(d->props.deviceName, "Mali-G57") != NULL;
}

static bool g57_stock_r40p0(const HleDriver *d)
{
    return g57_arm_r40(d) && !strncmp(d->drv.driverInfo, "v1.r40p0-", 9);
}

static bool psychonauts_g57_stock_r40p0(const HleDriver *d)
{
    return g_hle.title.xbe.title_id == 0x4D4A0012u && g57_stock_r40p0(d);
}

static bool arm_g57_needs_no_wbuf(const HleDriver *d)
{
    /* Forza's billboards alternate between their front and back faces when
     * Z depth is substituted for W on the stock RG476H driver. Splinter
     * Cell also needs W depth to match its scenery and lighting passes.
     * Both use static EDS1 state on this driver. */
    const uint32_t title = g_hle.title.xbe.title_id;
    return g57_arm_r40(d) &&
           !((title == 0x4D53006Eu || title == 0x5553000Cu) && g57_stock_r40p0(d));
}

const char *hle_vk_static_eds1_title(VkPhysicalDevice phys,
                                    const VkPhysicalDeviceProperties *props)
{
    if (props->apiVersion < VK_API_VERSION_1_2) {
        return NULL;
    }
    const char *name;
    switch (g_hle.title.xbe.title_id) {
    case 0x4D4A0012u: name = "Psychonauts"; break;
    case 0x4D53006Eu: name = "Forza Motorsport"; break;
    case 0x5553000Cu: name = "Splinter Cell"; break;
    /* A blue strip flashes over the coast-stage waterfront with dynamic EDS1. */
    case 0x53450088u: name = "OutRun 2006"; break;
    /* Dynamic state intermittently distorts the Create-a-Sim mirror. */
    case 0x4541002Fu: name = "The Sims"; break;
    default: return NULL;
    }
    HleDriver d = {
        .props = *props,
        .drv = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES } };
    VkPhysicalDeviceProperties2 p2 = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2, .pNext = &d.drv };
    vkGetPhysicalDeviceProperties2(phys, &p2);
    return g57_stock_r40p0(&d) ? name : NULL;
}

static bool arm_needs_counter_wait(const HleDriver *d)
{
    const unsigned release = arm_release(d);
    return (release > 0 && release < 40) || g57_stock_r40p0(d);
}

/* Seen on (driver, version, what showed it). */
static const HleQuirk k_quirks[] = {
    /* Adreno 840 stock driver 0x8034a02c: Forza's menu text picks its glyph
     * layer with a per-vertex mask (v4); after a pipeline change the draw
     * read v4 from offset 144 of the vertex instead of 64 (wrong letters). */
    { HLE_QUIRK_VI_AFTER_PIPELINE, "vi_after_pipeline", qualcomm_proprietary },
    /* Re-recording draw state after a pipeline bind restores the distant
     * road and sky in Crazy Taxi 3 on Huawei Adreno 730 (0615.60), and the
     * missing Ivory Tower walls in Halo 2 on Lenovo's stock Adreno 750. */
    { HLE_QUIRK_STATE_AFTER_PIPELINE, "state_after_pipeline", needs_state_after_pipeline },
    /* The same driver misdraws Crazy Taxi 3's building strips with dynamic
     * topology even with state_after_pipeline. Baking topology alone matches
     * Turnip with the other extended states still dynamic. */
    { HLE_QUIRK_STATIC_PRIMITIVE_TOPOLOGY, "static_primitive_topology", adreno_730_0615_60 },
    /* Turnip: Halo's floors flashed unlit in single frames, its lighting
     * passes over the base pass split by a mid-frame kick; the stock Adreno
     * driver drew them right (A/B, 2026-10-14). */
    { HLE_QUIRK_EQ_DEPTH_STEP, "eq_depth_step", mesa_turnip },
    /* Turnip 26.3 (Adreno 650): Blood Wake's boat select and Crazy Taxi 3's
     * driver select showed the model in blocks only; both clear, draw a
     * backdrop with the depth test off, then the model. TU_DEBUG=nolrzfc
     * (LRZ cleared by a blit) drew them right (2026-10-22). */
    { HLE_QUIRK_LRZ_CLEAR, "lrz_clear", mesa_turnip },
    /* Turnip (tu_pipeline.cc: no colour attachments, a static dummy blend
     * group): Fatal Frame's afterimage (CONSTANT_ALPHA over the last frame)
     * dropped out on the frames whose post pass shared a command buffer with
     * its depth-only shadow pass, and the scene flickered (2026-10-23). */
    { HLE_QUIRK_BLEND_CONST_RESET, "blend_const_reset", mesa_turnip },
    /* ARMSX2 (GSDeviceVK.cpp): "Arm's Mali blob crashes in
     * vkCmdPushDescriptorSetKHR even where it advertises the extension" */
    { HLE_QUIRK_NO_PUSH_DESC, "no_push_desc", arm_proprietary },
    /* ARMSX2 after PPSSPP: depth vs stencil load ops that differ corrupt on Mali */
    { HLE_QUIRK_DS_SAME_LOAD, "ds_same_load", mali },
    /* ARMSX2 (tfx.glsl GPU_PROFILE_MALI) after PPSSPP's EQUAL_WZ_CORRUPTS_DEPTH */
    { HLE_QUIRK_Z_EQ_W, "z_eq_w", mali },
    { HLE_QUIRK_FRESH_CLEAR, "fresh_clear", not_adreno },
    /* ARMSX2 (VKSwapChain.cpp) after PPSSPP: older PowerVR swapchain widths */
    { HLE_QUIRK_SWAP_W32, "swap_w32", powervr_old },
    /* ARMSX2: "Mali-G615's timestamp queries never resolve" */
    { HLE_QUIRK_NO_TIMESTAMPS, "no_timestamps", mali_g615 },
    /* Qualcomm's driver: a present waiting on the pass's semaphore waited
     * 3-6 ms a refresh in the driver, the queue's lock held (Halo 2).
     * Turnip's makes a sync file and returns (Mesa vk_android.c); the other
     * drivers are untested, so they keep the wait. */
    { HLE_QUIRK_PRESENT_CPU_WAIT, "present_cpu_wait", not_turnip },
    /* RG477M, MaliSX2 0.2.3: Sands of Time's sky and dust drew black blocks.
     * A/B: keeping blend-enable and write-mask uniform per pass removes them. */
    { HLE_QUIRK_ROP_PASS_SPLIT, "rop_pass_split", malisx2_023 },
    /* The reported W-buffer hang was on G57 under the Arm r40 driver. */
    { HLE_QUIRK_NO_WBUF, "no_wbuf", arm_g57_needs_no_wbuf },
    { HLE_QUIRK_STATIC_VERTEX_STRIDE, "static_vertex_stride", psychonauts_g57_stock_r40p0 },
    { HLE_QUIRK_OMIT_UNUSED_DEPTH, "omit_unused_depth", psychonauts_g57_stock_r40p0 },
    /* Older Arm host waits can lose the device while the counter still works.
     * Also observed at Kung Fu Chaos startup on the stock RG476H Mali-G57 r40p0. */
    { HLE_QUIRK_NO_SEM_WAIT, "no_sem_wait", arm_needs_counter_wait },
    { HLE_QUIRK_FULL_SURFACE_BARRIER, "full_surface_barrier", NULL },
};

static uint32_t g_defaults;

static void names(uint32_t mask, char *out, size_t len)
{
    size_t n = 0;
    out[0] = 0;
    for (size_t i = 0; i < ARRAY_SIZE(k_quirks); i++) {
        if (mask & k_quirks[i].bit) {
            n += (size_t)snprintf(out + n, n < len ? len - n : 0, "%s%s", n ? "," : "",
                                  k_quirks[i].name);
        }
    }
    if (!n) {
        snprintf(out, len, "-");
    }
}

/* The defaults with an override's "+name" / "-name" applied. */
static uint32_t apply(uint32_t mask, const char *spec)
{
    char buf[256];
    snprintf(buf, sizeof(buf), "%s", spec ? spec : "");
    for (char *save = NULL, *t = strtok_r(buf, ", ", &save); t; t = strtok_r(NULL, ", ", &save)) {
        bool off = *t == '-';
        const char *name = *t == '-' || *t == '+' ? t + 1 : t;
        uint32_t bits = 0;
        if (!strcmp(name, "all")) {
            for (size_t i = 0; i < ARRAY_SIZE(k_quirks); i++) {
                bits |= k_quirks[i].bit;
            }
        }
        for (size_t i = 0; i < ARRAY_SIZE(k_quirks); i++) {
            if (!strcmp(name, k_quirks[i].name)) {
                bits = k_quirks[i].bit;
            }
        }
        if (!bits) {
            hle_log("hakuX-hle-back", "quirks: \"%s\" is not a quirk (ignored)", name);
        }
        mask = off ? mask & ~bits : mask | bits;
    }
    return mask;
}

static void set(uint32_t mask, const char *why)
{
    char on[256], def[256];
    hle_atomic_set(&g_hle_quirks, mask);
    names(mask, on, sizeof(on));
    names(g_defaults, def, sizeof(def));
    hle_log("hakuX-hle-back", "quirks: %s (driver defaults %s%s%s)", on, def, why ? "; " : "",
            why ? why : "");
}

void hle_quirks_init(VkPhysicalDevice phys)
{
    HleDriver d = { .drv = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES } };
    VkPhysicalDeviceProperties2 p2 = { .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2,
                                       .pNext = &d.drv };
    vkGetPhysicalDeviceProperties2(phys, &p2);
    d.props = p2.properties;
    g_defaults = 0;
    for (size_t i = 0; i < ARRAY_SIZE(k_quirks); i++) {
        if (k_quirks[i].on && k_quirks[i].on(&d)) {
            g_defaults |= k_quirks[i].bit;
        }
    }
    hle_log("hakuX-hle-back", "vk: driver \"%s\" (id %u) %s", d.drv.driverName, d.drv.driverID,
            d.drv.driverInfo);
    hle_log("hakuX-hle-back", "vk: driver family %s",
            unified(&d) ? "Unified" : malisx2(&d) ? "MaliSX2" : arm_blob(&d) ? "Arm system" : "other");
    const char *e = getenv("HAKUX_HLE_QUIRKS");
    set(apply(g_defaults, e), e ? "HAKUX_HLE_QUIRKS" : NULL);
}

void hle_quirks_poll(void)
{
#ifdef __ANDROID__
    static char last[PROP_VALUE_MAX];
    static uint32_t polls;
    if (polls++ % 30) {
        return;
    }
    char v[PROP_VALUE_MAX] = "";
    hle_prop_get("debug.hakux.quirks", v);
    if (strcmp(v, last)) {
        strcpy(last, v);
        set(apply(g_defaults, v), v[0] ? "debug.hakux.quirks" : NULL);
    }
#endif
}

