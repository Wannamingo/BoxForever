#include "hw/xbox/hle/front/swap_pace.h"
#include "hle_test.h"

static void test_conflict_profiles(void)
{
    const HleSwapPace mode = hle_swap_pace_select(60, true, -1);
    HT_CHECK(hle_swap_pace_matches(mode, 0x5343000A));  /* Vietnam */
    HT_CHECK(hle_swap_pace_matches(mode, 0x5343000C));  /* Global Terror */
    HT_CHECK(!hle_swap_pace_matches(mode, 0x4541005B)); /* Burnout 3 */
    HT_CHECK(!hle_swap_pace_matches(mode, 0));
}

static void test_output_settings(void)
{
    HT_CHECK(hle_swap_pace_select(0, true, -1) == HLE_SWAP_PACE_OFF);
    HT_CHECK(hle_swap_pace_select(30, true, -1) == HLE_SWAP_PACE_OFF);
    HT_CHECK(hle_swap_pace_select(120, true, -1) == HLE_SWAP_PACE_OFF);
    HT_CHECK(hle_swap_pace_select(60, false, -1) == HLE_SWAP_PACE_OFF);
    HT_CHECK(hle_swap_pace_select(60, true, 0) == HLE_SWAP_PACE_OFF);
    HT_CHECK(hle_swap_pace_matches(hle_swap_pace_select(60, false, 1), 0x4541005B));
    HT_CHECK(hle_swap_pace_select(120, true, 1) == HLE_SWAP_PACE_OFF);
}

int main(void)
{
    HT_RUN(test_conflict_profiles);
    HT_RUN(test_output_settings);
    HT_DONE();
}
