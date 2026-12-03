#include "native/dev/nv2a_raster.h"
#include "hle_test.h"

static void test_hd_blanking_and_legacy_video_modes(void)
{
    const uint64_t ntsc = 16683333, pal = 20000000;
    HT_EQ_U32(nc_nv2a_raster_line(0x88070A01u, ntsc - 1, ntsc), 749);
    HT_EQ_U32(nc_nv2a_raster_line(0x88070A01u, ntsc, ntsc), 0);
    HT_CHECK(nc_nv2a_raster_line(0x88070A01u, ntsc * 97 / 100, ntsc) >= 720);
    HT_EQ_U32(nc_nv2a_raster_line(0x88070C01u, ntsc - 1, ntsc), 1124);
    HT_EQ_U32(nc_nv2a_raster_line(0x88070801u, ntsc - 1, ntsc), 524);
    HT_EQ_U32(nc_nv2a_raster_line(0x58030314u, pal - 1, pal), 524);
    HT_EQ_U32(nc_nv2a_raster_line(0, pal - 1, pal), 524);
}

int main(void)
{
    HT_RUN(test_hd_blanking_and_legacy_video_modes);
    HT_DONE();
}
