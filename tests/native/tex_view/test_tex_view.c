#include "hw/xbox/hle/pb/tex_view.h"
#include <assert.h>
#include <stdio.h>

int main(void)
{
    const HleTexView movie = {2560, 640, 480, 32};
    const HleTexView half = {1280, 320, 240, 32};
    /* Warrior Within binds a half-resolution postprocess target after its
     * full-size buffer at the same address. A movie samples full-size rows;
     * target bind recency must not change their pitch or clamp at row 240. */
    assert(hle_tex_view_prefer(movie, movie, 1, half, 2));
    assert(!hle_tex_view_prefer(movie, half, 2, movie, 1));
    assert(hle_tex_view_prefer(half, half, 1, movie, 2));
    assert(hle_tex_view_prefer(movie, movie, 3, movie, 2));
    assert(!hle_tex_view_prefer(movie, movie, 1, movie, 2));
    assert(!hle_tex_view_fits(movie, (HleTexView){2560, 640, 240, 32}));
    assert(!hle_tex_view_fits(movie, (HleTexView){2560, 640, 480, 16}));
    assert(!hle_tex_view_fits(movie, (HleTexView){0, 640, 480, 32}));
    /* A subrectangle can use a larger target with the same row layout. */
    assert(hle_tex_view_fits((HleTexView){2560, 160, 120, 32}, movie));
    /* Sands of Time's small bloom views exclude pitch-padding columns.
     * Both width and height constrain border filtering independently. */
    assert(hle_tex_view_needs_crop((HleTexView){192, 40, 30, 32}, (HleTexView){192, 48, 30, 32}));
    assert(hle_tex_view_needs_crop((HleTexView){128, 20, 15, 32}, (HleTexView){128, 32, 15, 32}));
    assert(hle_tex_view_needs_crop((HleTexView){64, 10, 7, 32}, (HleTexView){64, 16, 7, 32}));
    assert(hle_tex_view_needs_crop((HleTexView){2560, 640, 240, 32}, movie));
    assert(!hle_tex_view_needs_crop(movie, movie));
    assert(!hle_tex_view_needs_crop(movie, half));
    assert(!hle_tex_view_needs_crop((HleTexView){1280, 40, 30, 32}, movie));
    assert(!hle_tex_view_needs_crop((HleTexView){2560, 40, 30, 16}, movie));
    assert(!hle_tex_view_needs_crop((HleTexView){2560, 0, 30, 32}, movie));
    /* Swizzled views (no linear pitch) and unmatched layouts retain the
     * existing most-recently-bound selection. */
    const HleTexView swizzled = {0, 256, 256, 32};
    assert(hle_tex_view_prefer(swizzled, movie, 3, half, 2));
    assert(!hle_tex_view_prefer(swizzled, movie, 1, half, 2));

    /* The Punisher puts a swizzled RGB565 target over its linear scene copy. */
    const HleTexView scene_blit = { .pitch = 2560, .bpp = 32 };
    const HleTexView rgb565_alias = {0, 256, 256, 16};
    assert(hle_tex_view_prefer(scene_blit, movie, 10, rgb565_alias, 20));
    assert(!hle_tex_view_prefer(scene_blit, rgb565_alias, 20, movie, 10));
    assert(hle_tex_view_prefer((HleTexView){0}, rgb565_alias, 20, movie, 10));

    const HleTexView photo = {0, 128, 128, 32};
    const HleTexView photo_linear = {512, 128, 128, 32};
    assert(hle_tex_view_use_linear_alias(photo, 0, photo_linear, 128));
    assert(!hle_tex_view_use_linear_alias(photo, 1, photo_linear, 128));
    assert(!hle_tex_view_use_linear_alias(photo, 0, photo_linear, 127));
    assert(!hle_tex_view_use_linear_alias(photo, 0, (HleTexView){576, 128, 128, 32}, 128));
    assert(!hle_tex_view_use_linear_alias(photo, 0, (HleTexView){512, 128, 256, 32}, 256));
    /* APEX's 256x512, 512x512 and 1024x1024 atlases must bypass the target
     * table. Other encodings and other titles keep their usual aliases. */
    assert(hle_tex_apex_ram_atlas(0x49470015u, 0x09810429u));
    assert(hle_tex_apex_ram_atlas(0x49470015u, 0x09910429u));
    assert(hle_tex_apex_ram_atlas(0x49470015u, 0x0aa10429u));
    assert(!hle_tex_apex_ram_atlas(0x49470015u, 0x09810629u));
    assert(!hle_tex_apex_ram_atlas(0x49470015u, 0x0981042du));
    assert(!hle_tex_apex_ram_atlas(0x49470015u, 0x09810439u));
    assert(!hle_tex_apex_ram_atlas(0x55530018u, 0x09810429u));
    puts("Texture view selection: full/half aliases, pitch, size, bpp, recency, subrect and swizzle passed");
    return 0;
}
