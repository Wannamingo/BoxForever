#include "native/state/cache_head.h"
#include <stdio.h>
#include <stdlib.h>

#define CHECK(expr) do { if (!(expr)) { fprintf(stderr, "line %d: %s\n", __LINE__, #expr); return 1; } } while (0)

int main(void)
{
    uint8_t live[9 * 512], saved[9 * 512], before[sizeof(live)];
    memset(live, 0xa5, sizeof(live));
    memset(saved, 0xb6, sizeof(saved));
    memcpy(before, live, sizeof(live));
    size_t n = sizeof(live);
    /* Madagascar: no drives. Neither an empty nor a foreign head owns this HDD. */
    CHECK(!nc_cache_merge_table(live, &n, NULL, 0, 1));
    CHECK(!nc_cache_merge_table(live, &n, saved, sizeof(saved), 3));
    CHECK(!nc_cache_merge_table(live, &n, saved, NC_CACHE_END - 1, 9));
    CHECK(n == sizeof(live) && !memcmp(live, before, n));
    /* Legacy full head: only cache ownership can follow X, Y or Z. */
    CHECK(nc_cache_merge_table(live, &n, saved, sizeof(saved), 33));
    CHECK(n == sizeof(live) && !memcmp(live, before, NC_CACHE_TABLE));
    CHECK(!memcmp(live + NC_CACHE_TABLE, saved + NC_CACHE_TABLE, NC_CACHE_SECTOR));
    CHECK(!memcmp(live + NC_CACHE_END, before + NC_CACHE_END, n - NC_CACHE_END));
    CHECK(nc_cache_export_table(saved, NC_CACHE_END - 1) == 0);
    CHECK(nc_cache_export_table(saved, sizeof(saved)) == NC_CACHE_END);
    for (unsigned i = 0; i < NC_CACHE_TABLE; ++i) CHECK(saved[i] == 0);
    CHECK(saved[NC_CACHE_TABLE] == 0xb6 && saved[NC_CACHE_END - 1] == 0xb6);
    /* Missing or short head: retain the prefix, zero only the gap. */
    n = 1;
    CHECK(nc_cache_merge_table(live, &n, saved, NC_CACHE_END, 17));
    CHECK(n == NC_CACHE_END && live[0] == 0xa5);
    for (unsigned i = 1; i < NC_CACHE_TABLE; ++i) CHECK(live[i] == 0);
    n = 0;
    CHECK(nc_cache_merge_table(live, &n, saved, NC_CACHE_END, 9));
    CHECK(n == NC_CACHE_END && !memcmp(saved, live, n));
    puts("PASS: empty, unrelated, short, legacy, export and new heads");
    return 0;
}
