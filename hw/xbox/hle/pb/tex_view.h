/* Linear texture views must retain their row layout when several render
 * targets alias the same guest address. */
#ifndef HLE_PB_TEX_VIEW_H
#define HLE_PB_TEX_VIEW_H
#include <stdbool.h>
#include <stdint.h>
#include "hw/xbox/hle/tex/xdk.h"

typedef struct HleTexView {
    uint32_t pitch, w, h, bpp;
} HleTexView;

/* APEX loads swizzled 4444 UI atlases into addresses previously used by
 * render targets. Kelvin cannot render into 4444, so a target still known
 * at that address is not the atlas, regardless of either resource's size. */
static inline bool hle_tex_apex_ram_atlas(uint32_t title_id, uint32_t format)
{
    return title_id == 0x49470015u && HLE_FMT_CODE(format) == HLE_XFMT_A4R4G4B4 &&
           !(format & HLE_FMT_CUBEMAP) && HLE_FMT_GET(format, HLE_FMT_DIM_SHIFT) == 2;
}

static inline bool hle_tex_view_fits(HleTexView texture, HleTexView target)
{
    return texture.pitch && target.pitch == texture.pitch &&
           target.bpp == texture.bpp && target.w >= texture.w && target.h >= texture.h;
}

static inline bool hle_tex_view_prefer(HleTexView texture, HleTexView candidate, uint64_t bound,
                                      HleTexView best, uint64_t best_bound)
{
    const bool fits = hle_tex_view_fits(texture, candidate);
    const bool best_fits = hle_tex_view_fits(texture, best);
    return fits != best_fits ? fits : bound > best_bound;
}

static inline bool hle_tex_view_needs_crop(HleTexView texture, HleTexView target)
{
    return texture.w && texture.h && hle_tex_view_fits(texture, target) &&
           (texture.w != target.w || texture.h != target.h);
}

/* A normalized view can sample a fully drawn, tightly packed target at
 * the same address when its own render image has never been initialized. */
static inline bool hle_tex_view_use_linear_alias(HleTexView texture, uint64_t swizzled_written,
                                                HleTexView linear, uint32_t linear_written_rows)
{
    return !swizzled_written && !texture.pitch && texture.bpp && texture.w && texture.h &&
           linear.w == texture.w && linear.h == texture.h && linear.bpp == texture.bpp &&
           linear.pitch == texture.w * (texture.bpp / 8) && linear_written_rows >= texture.h;
}
#endif
