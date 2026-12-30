#include "hw/xbox/hle/pc_sample.h"
#include "hw/xbox/hle/pb/surface_clip.h"
#include <stdio.h>

#define CHECK(expr) do { if (!(expr)) { fprintf(stderr, "%s:%d %s\n", __FILE__, __LINE__, #expr); return 1; } } while (0)

int main(void)
{
    CHECK(!hle_pc_external(HLE_PC_IDLE));
    CHECK(!hle_pc_external(0x80010000u));
    CHECK(hle_pc_host(0x120f, 0x1000, 0x210, false) == (HLE_PC_HOST | 0x20u));
    CHECK(hle_pc_host(0x120f, 0x1000, 0x210, true) == (HLE_PC_HOST | HLE_PC_SYSOP | 0x20u));
    for (int sys = 0; sys < 2; ++sys) {
        uint32_t pc = hle_pc_host(0x1210, 0x1000, 0x210, sys != 0);
        CHECK(pc != HLE_PC_IDLE && hle_pc_external(pc));
        CHECK(((pc & HLE_PC_SYSOP) != 0) == sys);
        CHECK(hle_pc_external(hle_pc_host(0xfff, 0x1000, 0x210, sys != 0)));
        CHECK(hle_pc_external(hle_pc_host(0x1000, 0x1000, 0, sys != 0)));
        CHECK(hle_pc_external(hle_pc_host(0x7ffffff0u, 0, UINTPTR_MAX, sys != 0)));
    }
    const uint32_t x = 640u << 16, y = 480u << 16;
    CHECK(hle_pb_empty_linear_clip(0x100u, 0, y));
    CHECK(hle_pb_empty_linear_clip(0x100u, x, 0));
    CHECK(hle_pb_empty_linear_clip(0x100u, 17u, y | 13u));
    CHECK(hle_pb_empty_linear_clip(0x100u, x | 3u, 42u));
    CHECK(!hle_pb_empty_linear_clip(0x100u, x | 3u, y | 42u));
    CHECK(!hle_pb_empty_linear_clip(0x200u, 0, 0));
    return 0;
}
