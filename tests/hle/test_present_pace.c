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

static void test_fractional_caps(void)
{
    const uint64_t panel = 16666667, start = 1000000000;
    for (unsigned fps = 40; fps <= 55; fps += 5) {
        uint64_t last = start, interval = 1000000000ull / fps;
        for (unsigned i = 1; i <= fps * 5; i++) {
            uint64_t due = start + i * interval;
            uint64_t next = nc_present_deadline(due, last, interval, last + panel - 300000, panel);
            HT_CHECK(next >= last + panel && next <= last + 2 * panel);
            HT_CHECK(next + panel / 2 >= due && next <= due + panel / 2);
            last = next;
        }
    }
    HT_CHECK(nc_present_deadline(0, 0, 22222222, 0, 0) == 0);
    HT_CHECK(nc_present_deadline(start, start, 22222222, 0, 0) == start + 22222222 * 7 / 8);
}

int main(void)
{
    HT_RUN(test_fractional_caps);
    HT_RUN(test_high_refresh_divisors);
    HT_RUN(test_slots_keep_refresh_parity);
    HT_DONE();
}
