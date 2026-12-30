#pragma once
#include <stdbool.h>
#include <stdint.h>

/* Keep gzip, CRCs and the canonical hash. Store a poorly compressible
 * piece without deflation only with room for the file and a reserve. */
static inline bool nc_cache_allow_store(uint64_t bytes, uint64_t available)
{
    const uint64_t mib = 1u << 20;
    return bytes >= 16 * mib && bytes <= available &&
           available - bytes >= 544 * mib + bytes / 100;
}

static inline bool nc_cache_dense_piece(uint64_t input, uint64_t output)
{
    return input && output >= input - input / 4;
}

/* Only overlap a missing file with another sizeable restore. */
static inline bool nc_cache_parallel(uint64_t largest, uint64_t other)
{
    return largest >= (8u << 20) && other >= (4u << 20);
}
