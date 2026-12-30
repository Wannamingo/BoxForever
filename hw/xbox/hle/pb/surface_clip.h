#ifndef HW_XBOX_HLE_PB_SURFACE_CLIP_H
#define HW_XBOX_HLE_PB_SURFACE_CLIP_H

#include <stdbool.h>
#include <stdint.h>

/* Linear clips encode origin in the low half and extent in the high
 * half. A nonzero origin cannot make a zero extent drawable. Swizzled
 * surfaces derive their dimensions from SET_SURFACE_FORMAT. */
static inline bool hle_pb_empty_linear_clip(uint32_t format, uint32_t x, uint32_t y)
{
    return ((format >> 8) & 15u) != 2u && (!(x >> 16) || !(y >> 16));
}

#endif
