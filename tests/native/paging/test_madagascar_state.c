/* Exercise the production restore quirk using a sparse guest page table.
 * No game binary, HDD image or captured RAM is required. */
#include <stdio.h>
#ifdef _MSC_VER
#define __attribute__(x)
#endif
#include "native/state/madagascar.h"

#define CHECK(expr) do { if (!(expr)) { fprintf(stderr, "line %d: %s\n", __LINE__, #expr); return 1; } } while (0)

static uint8_t ram[3 * NC_PAGE], before[sizeof(ram)];
static uint32_t pte[0x27d];
static NcVm vm;
static NcStateInfo info;

static void fixture(const char *version)
{
    memset(&info, 0, sizeof(info));
    info.title_id = 0x4156003b;
    nc_wr32(info.xbe_sha1, 0xb8282f90);
    nc_wr32(info.xbe_sha1 + 4, 0x295000);
    snprintf(info.core_version, sizeof(info.core_version), "%s", version);
    vm.phys = ram;
    vm.pte = pte;
    vm.ram_size = sizeof(ram);
    pte[0x262] = 2 * NC_PAGE | NC_PTE_VALID;
    pte[0x20b] = NC_PTE_VALID;
    pte[0x27c] = NC_PAGE | NC_PTE_VALID;
    memset(ram, 0xa5, sizeof(ram));
    memcpy(ram + 0x1a8, "MemCard", 8);
    memcpy(ram + 0xe78, "SaveGames", 10);
    uint8_t *card = ram + 2 * NC_PAGE;
    nc_wr32(card + 0x65c, 0x20b1a8);
    nc_wr32(card + 0x660, UINT32_MAX);
    nc_wr32(card + 0x664, 7);
    nc_wr32(card + 0x668, 0x20be78);
    uint8_t *io = ram + NC_PAGE;
    nc_wr32(io + 0xdf8, 8424);
    nc_wr32(io + 0xe14, 24);
    nc_wr32(io + 0xe18, 0);
    nc_wr32(io + 0xea8, 0x278dd8);
    nc_wr32(io + 0xeac, 8400);
    nc_wr32(io + 0xeb0, 3);
    nc_wr32(io + 0xeb4, 1);
    nc_wr32(io + 0xeb8, 24);
}

static bool unchanged(void)
{
    memcpy(before, ram, sizeof(ram));
    return !nc_madagascar_retry_save_read(&vm, &info) && !memcmp(before, ram, sizeof(ram));
}

int main(void)
{
    const char *legacy[] = {"3.2.6", "3.2.6-ZeroFG-QA"};
    for (unsigned i = 0; i < 2; i++) {
        fixture(legacy[i]);
        memcpy(before, ram, sizeof(ram));
        nc_wr32(before + 2 * NC_PAGE + 0x664, 0);
        CHECK(nc_madagascar_retry_save_read(&vm, &info));
        CHECK(!memcmp(before, ram, sizeof(ram)));
        CHECK(unchanged());
    }
    fixture(legacy[1]);
    nc_wr32(ram + 0x1ea8, 0);
    CHECK(unchanged());
    nc_wr32(ram + 0x1eac, 0);
    CHECK(nc_madagascar_retry_save_read(&vm, &info));
    CHECK(!nc_rd32(ram + 0x2664) && unchanged());
    fixture(legacy[1]);
    nc_wr32(ram + 0x1eac, 0);
    CHECK(unchanged());

    const char *other[] = {"", "3.2.5", "3.2.60", "3.2.6-custom", "3.3.0-FEX-P0-QA"};
    for (unsigned i = 0; i < sizeof(other) / sizeof(*other); i++) {
        fixture(other[i]);
        CHECK(unchanged());
    }
    fixture(legacy[0]);
    info.title_id = 0x4541005b;
    CHECK(unchanged());
    fixture(legacy[0]);
    info.xbe_sha1[0] ^= 1;
    CHECK(unchanged());
    fixture(legacy[0]);
    info.xbe_sha1[5] ^= 1;
    CHECK(unchanged());

    const unsigned pages[] = {0x262, 0x20b, 0x27c};
    for (unsigned i = 0; i < 3; i++) {
        fixture(legacy[0]);
        pte[pages[i]] = 0;
        CHECK(unchanged());
        pte[pages[i]] = sizeof(ram) | NC_PTE_VALID;
        CHECK(unchanged());
        pte[pages[i]] = pte[pages[(i + 1) % 3]];
        CHECK(unchanged());
    }
    /* Reject other card states and partial or completed payload reads. */
    const unsigned fields[] = {0x1a8, 0x1af, 0xe78, 0xe81, 0x265c, 0x2660, 0x2664, 0x2668,
                               0x1df8, 0x1e14, 0x1e18, 0x1ea8, 0x1eac, 0x1eb0, 0x1eb4, 0x1eb8};
    for (unsigned i = 0; i < sizeof(fields) / sizeof(*fields); i++) {
        fixture(legacy[0]);
        ram[fields[i]] ^= 1;
        CHECK(unchanged());
    }
    fixture(legacy[0]);
    nc_wr32(ram + 0x1e14, 8400);
    nc_wr32(ram + 0x1e18, 24);
    nc_wr32(ram + 0x1eb8, 8424);
    CHECK(unchanged());
    puts("PASS Madagascar HXS restore and negative controls");
    return 0;
}
