#include "native/app/present_pace.h"
#include "hle_test.h"

static void test_high_refresh_divisors(void)
{
    HT_CHECK(nc_present_panel_divisor(16666666, 8333333) == 2);
    HT_CHECK(nc_present_panel_divisor(8333333, 8333333) == 1);
    HT_CHECK(nc_present_panel_divisor(33333333, 8333333) == 4);
    HT_CHECK(nc_present_panel_divisor(16666666, 11111111) == 0);
    HT_CHECK(nc_present_panel_divisor(16666666, 16666666) == 0);
    HT_CHECK(nc_present_panel_divisor(16666666, 0) == 0);
    HT_CHECK(nc_present_panel_divisor(0, 8333333) == 0);
}

static void test_slots_keep_refresh_parity(void)
{
    const uint64_t panel = 8333333, tick = 1000000000;
    const uint64_t first = nc_present_panel_slot(tick - 10, tick, panel, 2, 0);
    HT_CHECK(first == tick + 300000);
    const uint64_t next = first + 2 * panel;
    HT_CHECK(nc_present_panel_slot(first + 2000000, tick + panel + 10000,
                                   panel, 2, next) == next + 10000);
    HT_CHECK(nc_present_panel_slot(next + panel / 2 + 1, tick + 3 * panel,
                                   panel, 2, next) == next + 2 * panel);
    HT_CHECK(nc_present_panel_slot(next + 9 * panel, tick + 12 * panel,
                                   panel, 2, next) == next + 10 * panel);
}

int main(void)
{
    HT_RUN(test_high_refresh_divisors);
    HT_RUN(test_slots_keep_refresh_parity);
    HT_DONE();
}
