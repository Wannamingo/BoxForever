#ifndef HLE_RENDER_SCALE_H
#define HLE_RENDER_SCALE_H

#include <stdint.h>

/* Quarter steps. Round shared edges identically for scissors, clears and copies. */
enum { HLE_SCALE_MIN = 2, HLE_SCALE_NATIVE = 4, HLE_SCALE_DYNAMIC_MAX = 12, HLE_SCALE_MAX = 16 };

static inline int32_t hle_scale_edge(int32_t edge, uint32_t steps)
{
    const int64_t scaled = (int64_t)edge * steps;
    return (int32_t)(scaled / HLE_SCALE_NATIVE - (scaled < 0 && scaled % HLE_SCALE_NATIVE != 0));
}

static inline uint32_t hle_scale_extent(uint32_t extent, uint32_t steps)
{
    const uint32_t size = (uint32_t)((uint64_t)extent * steps / HLE_SCALE_NATIVE);
    return size ? size : 1;
}

static inline uint32_t hle_scale_guest_extent(uint32_t host_extent, uint32_t steps)
{
    return (uint32_t)(((uint64_t)host_extent * HLE_SCALE_NATIVE + HLE_SCALE_NATIVE - 1) / steps);
}

static inline unsigned hle_scale_parse(const char *text, const char **end)
{
    if (*text < '0' || *text > '4') return 0;
    unsigned steps = (unsigned)(*text++ - '0') * HLE_SCALE_NATIVE;
    if (*text == '.') {
        unsigned hundredths = 0, digits = 0;
        for (++text; digits < 2 && *text >= '0' && *text <= '9'; ++text, ++digits)
            hundredths = hundredths * 10 + (unsigned)(*text - '0');
        if (!digits) return 0;
        if (digits == 1) hundredths *= 10;
        if (hundredths % 25) return 0;
        steps += hundredths / 25;
    }
    *end = text;
    return steps >= HLE_SCALE_MIN && steps <= HLE_SCALE_MAX ? steps : 0;
}

#endif
