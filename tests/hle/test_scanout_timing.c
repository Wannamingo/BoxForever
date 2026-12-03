#include "hw/xbox/hle/pb/scanout_timing.h"
#include "hle_test.h"

static void test_flip_and_no_flip_cadence(void)
{
    const int64_t ms = 1000000;
    HT_CHECK(!pb_scanout_due(1000 * ms, 0, 0));
    HT_CHECK(!pb_scanout_due(1100 * ms, 0, 1000 * ms));
    HT_CHECK(pb_scanout_due(1101 * ms, 0, 1000 * ms));
    HT_CHECK(!pb_scanout_due(1500 * ms, 1484 * ms, 1000 * ms));
    HT_CHECK(pb_scanout_due(1501 * ms, 1484 * ms, 1000 * ms));
    HT_CHECK(!pb_scanout_due(1501 * ms, 1493 * ms, 1000 * ms));
    HT_CHECK(!pb_scanout_due(1518 * ms, 1501 * ms, 1502 * ms));
}

int main(void)
{
    HT_RUN(test_flip_and_no_flip_cadence);
    HT_DONE();
}
