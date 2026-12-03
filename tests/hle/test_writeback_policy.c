#include "hw/xbox/hle/pb/writeback_policy.h"
#include "hle_test.h"

static void test_exposure_and_large_surfaces(void)
{
    HT_CHECK(pb_writeback_eligible(80 * 30, false, false));
    HT_CHECK(pb_writeback_eligible(16384, false, false));
    HT_CHECK(!pb_writeback_eligible(16385, false, true));
    HT_CHECK(!pb_writeback_eligible(640 * 480 * 4, true, false));
    HT_CHECK(pb_writeback_eligible(640 * 480 * 4, true, true));
}

static void test_idle_limit_and_refreshed_cpu_frame(void)
{
    HT_CHECK(!pb_writeback_expired(160, 100));
    HT_CHECK(pb_writeback_expired(161, 100));
    HT_CHECK(!pb_writeback_expired(161, 160));
    HT_CHECK(!pb_writeback_expired(0, 100));
    HT_CHECK(pb_writeback_expired(UINT64_MAX, UINT64_MAX - 61));
}

int main(void)
{
    HT_RUN(test_exposure_and_large_surfaces);
    HT_RUN(test_idle_limit_and_refreshed_cpu_frame);
    HT_DONE();
}
