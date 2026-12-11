#ifndef NC_PRESENT_LAYOUT_H
#define NC_PRESENT_LAYOUT_H

#include <stdbool.h>
#include <stdint.h>

static inline float nc_present_source_aspect(uint32_t width, uint32_t height,
                                             bool widescreen, bool horplus_expanded)
{
    const float aspect = (float)width / (float)height;
    /* A standard-definition widescreen frame is anamorphic. */
    return horplus_expanded || (widescreen && aspect < 1.6f) ? 16.0f / 9.0f : aspect;
}

/* The swapchain clips the centered quad at the window's edges. */
static inline void nc_present_size(float window, float frame, bool fill, float *sx, float *sy)
{
    *sx = *sy = 1.0f;
    if ((window > frame) != fill) {
        *sx = frame / window;
    } else {
        *sy = window / frame;
    }
}

#endif
