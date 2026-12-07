#include "hle_test.h"
#include "native/dev/apu/vp/center_mix.h"

static void folds_center_and_lfe(void)
{
    const int bins[8] = {2, 3};
    const float dry[8] = {0.5f, 0.8f};
    float gains[2];
    HT_CHECK(vp_center_pair_gains(bins, dry, gains));
    HT_CHECK(gains[0] == 0.5f && gains[1] == 0.8f);

    const float center_only[2] = {0.6f, 0.0f};
    const float lfe_only[2] = {0.0f, 0.5f};
    HT_CHECK(fabsf(vp_fold_center_sample(center_only, gains) - 0.21213203f) < 0.00001f);
    HT_CHECK(fabsf(vp_fold_center_sample(lfe_only, gains) - 0.28284272f) < 0.00001f);
}

static void ignores_sends_and_inactive_routes(void)
{
    const int bins[8] = {2, 3, 0, 11};
    const float dry[8] = {0.6f, 0.0f, 0.0f, 0.7f};
    const float send_only[8] = {0.0f, 0.0f, 0.0f, 0.7f};
    float gains[2];
    HT_CHECK(vp_center_pair_gains(bins, dry, gains));
    HT_CHECK(gains[0] == 0.6f && gains[1] == 0.0f);
    HT_CHECK(!vp_center_pair_gains(bins, send_only, gains));
}

static void leaves_stereo_speaker_routes_alone(void)
{
    const int front[8] = {2, 0, 1};
    const int rear[8] = {2, 4, 5};
    const float dry[8] = {0.5f, 0.4f, 0.7f};
    float gains[2];
    HT_CHECK(!vp_center_pair_gains(front, dry, gains));
    HT_CHECK(!vp_center_pair_gains(rear, dry, gains));
}

int main(void)
{
    HT_RUN(folds_center_and_lfe);
    HT_RUN(ignores_sends_and_inactive_routes);
    HT_RUN(leaves_stereo_speaker_routes_alone);
    HT_DONE();
}
