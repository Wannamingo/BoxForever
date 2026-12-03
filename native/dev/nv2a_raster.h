#ifndef NATIVE_DEV_NV2A_RASTER_H
#define NATIVE_DEV_NV2A_RASTER_H

#include <stdint.h>

static inline uint32_t nc_nv2a_raster_line(uint32_t av_mode, uint64_t since,
                                           uint64_t frame_period)
{
    uint32_t lines = 525;
    switch ((av_mode >> 8) & 0xFFu) {
    case 0x0A: lines = 750; break;
    case 0x0C: lines = 1125; break;
    }
    return (uint32_t)((since % frame_period) * lines / frame_period);
}

#endif
