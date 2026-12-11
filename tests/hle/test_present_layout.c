#include "native/app/present_layout.h"
#include "hle_test.h"

static void check_size(float window, float frame, bool fill, float width, float height)
{
    float sx, sy;
    nc_present_size(window, frame, fill, &sx, &sy);
    HT_CHECK(sx > width - 0.00001f && sx < width + 0.00001f);
    HT_CHECK(sy > height - 0.00001f && sy < height + 0.00001f);
}

static void test_widescreen_on_phone(void)
{
    const float frame = nc_present_source_aspect(640, 480, true, false);
    const float window = 20.0f / 9.0f;
    check_size(window, frame, false, 0.8f, 1.0f);
    check_size(window, frame, true, 1.0f, 1.25f);
}

static void test_widescreen_on_4_3_panel(void)
{
    const float frame = nc_present_source_aspect(1280, 720, true, false);
    const float window = 4.0f / 3.0f;
    check_size(window, frame, false, 1.0f, 0.75f);
    check_size(window, frame, true, 4.0f / 3.0f, 1.0f);
}

static void test_native_and_expanded_frames(void)
{
    const float frame = nc_present_source_aspect(640, 480, false, false);
    check_size(4.0f / 3.0f, frame, true, 1.0f, 1.0f);
    check_size(20.0f / 9.0f, frame, true, 1.0f, 5.0f / 3.0f);
    const float expanded = nc_present_source_aspect(640, 480, false, true);
    check_size(20.0f / 9.0f, expanded, true, 1.0f, 1.25f);
}

int main(void)
{
    HT_RUN(test_widescreen_on_phone);
    HT_RUN(test_widescreen_on_4_3_panel);
    HT_RUN(test_native_and_expanded_frames);
    HT_DONE();
}
