#include "hw/xbox/hle/pb/fable_fog.h"
#include "hle_test.h"

static void test_fable_fog_signature(void)
{
    const uint32_t title = 0x4D5300D1u;
    static uint8_t blocks[64 * 64 * 64 / 2];
    HleResDesc d = {.kind = HLE_RK_VOLUME, .fmt = HLE_XFMT_DXT1, .w = 64, .h = 64, .d = 64};
    HleResInfo ri = {.levels = 1, .bytes = sizeof(blocks)};
    HT_CHECK(!pb_fable_fog_dxt3(title, &d, &ri, blocks));
    memset(blocks, 255, sizeof(blocks));
    HT_CHECK(!pb_fable_fog_dxt3(title, &d, &ri, blocks));
    for (size_t off = 8; off < sizeof(blocks); off += 16) {
        blocks[off] = 0x3f;
    }
    HT_CHECK(pb_fable_fog_dxt3(title, &d, &ri, blocks));
    HT_CHECK(!pb_fable_fog_dxt3(title + 1, &d, &ri, blocks));
    --ri.bytes;
    HT_CHECK(!pb_fable_fog_dxt3(title, &d, &ri, blocks));
    ++ri.bytes;
    ++ri.levels;
    HT_CHECK(!pb_fable_fog_dxt3(title, &d, &ri, blocks));
    ri.levels = 1;
    d.fmt = HLE_XFMT_DXT3;
    HT_CHECK(!pb_fable_fog_dxt3(title, &d, &ri, blocks));
    d.fmt = HLE_XFMT_DXT1;
    blocks[0] = 127;
    HT_CHECK(!pb_fable_fog_dxt3(title, &d, &ri, blocks));
}

int main(void)
{
    HT_RUN(test_fable_fog_signature);
    HT_DONE();
}
