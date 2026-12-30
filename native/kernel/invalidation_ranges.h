/* Only collect sites between exits from guest code. Invalidate before reentry. */
#pragma once
#include <stdint.h>

typedef struct NcCodeSpan {
    uint32_t first, last;
} NcCodeSpan;

/* Caller reserves one slot per pending instruction. Never bridge two pages. */
static inline unsigned nc_add_site(NcCodeSpan *spans, unsigned count, uint32_t ip)
{
    for (unsigned i = 0; i < count; ++i) {
        if ((spans[i].first >> 12) == (ip >> 12)) {
            if (ip < spans[i].first) spans[i].first = ip;
            if (ip > spans[i].last) spans[i].last = ip;
            return count;
        }
    }
    spans[count].first = spans[count].last = ip;
    return count + 1;
}

/* Return the exclusive end of a run of old, present PTEs. */
static inline unsigned nc_present_run(const uint32_t *entries, unsigned start)
{
    while (start < 1024 && (entries[start] & 1u)) ++start;
    return start;
}
