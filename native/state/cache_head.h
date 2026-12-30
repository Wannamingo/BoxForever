#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

/* Only sector 4 of partition 0 belongs to the XAPI cache. Other sectors
 * include live console data, e.g. refurb info at 3 and profiles from 8.
 * Old CACHE sections can have an empty head or a copy of the entire area.
 * Keep the original offsets on disk and in the HXS record. */
enum {
    NC_CACHE_SECTOR = 512,
    NC_CACHE_TABLE = 4 * NC_CACHE_SECTOR,
    NC_CACHE_END = NC_CACHE_TABLE + NC_CACHE_SECTOR,
    NC_CACHE_DRIVES = (1u << 3) | (1u << 4) | (1u << 5)
};

static inline size_t nc_cache_export_table(uint8_t *raw, size_t n)
{
    if (n < NC_CACHE_END) return 0;
    memset(raw, 0, NC_CACHE_TABLE);
    return NC_CACHE_END;
}

/* Return false if there is no complete drive table to restore. Never
 * truncate a longer live head to the size of the saved one. */
static inline bool nc_cache_merge_table(uint8_t *live, size_t *len, const uint8_t *raw,
                                        size_t n, unsigned parts)
{
    if (!(parts & NC_CACHE_DRIVES) || n < NC_CACHE_END) return false;
    if (*len < NC_CACHE_TABLE) memset(live + *len, 0, NC_CACHE_TABLE - *len);
    memcpy(live + NC_CACHE_TABLE, raw + NC_CACHE_TABLE, NC_CACHE_SECTOR);
    if (*len < NC_CACHE_END) *len = NC_CACHE_END;
    return true;
}
