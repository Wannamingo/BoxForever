#include "native/app/window_retry.h"
#include "hle_test.h"

static void test_bounded_retry(void)
{
    bool used = false;
    HT_CHECK(nc_window_retry(&used, true, false));
    HT_CHECK(!nc_window_retry(&used, true, false));
    HT_CHECK(nc_window_retry(&used, true, false));
    HT_CHECK(!nc_window_retry(&used, false, false));
    HT_CHECK(!used);
}

static void test_paced_and_unavailable(void)
{
    bool used = false;
    HT_CHECK(!nc_window_retry(&used, false, false));
    HT_CHECK(!nc_window_retry(&used, true, true));
    HT_CHECK(!nc_window_retry(&used, false, true));
    HT_CHECK(!used);
}

int main(void)
{
    HT_RUN(test_bounded_retry);
    HT_RUN(test_paced_and_unavailable);
    HT_DONE();
}
