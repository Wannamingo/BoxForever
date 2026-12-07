#ifndef NATIVE_DEV_APU_VP_CENTER_MIX_H
#define NATIVE_DEV_APU_VP_CENTER_MIX_H

#include <stdbool.h>
#include <math.h>

/* A stereo source can carry centre and LFE, rather than front left and right.
 * Match explicit centre/LFE routing and leave regular stereo pairs alone. */
static inline bool vp_center_pair_gains(const int bins[8], const float gains[8],
                                        float source_gain[2])
{
    source_gain[0] = 0.0f;
    source_gain[1] = 0.0f;
    for (int slot = 0; slot < 8; slot++) {
        if (gains[slot] == 0.0f) {
            continue;
        }
        switch (bins[slot]) {
        case 0:
        case 1:
        case 4:
        case 5: /* front and rear stereo */
            return false;
        case 2:
        case 3: /* centre and LFE */
            source_gain[slot & 1] = fmaxf(source_gain[slot & 1], gains[slot]);
            break;
        }
    }
    return source_gain[0] > 0.0f || source_gain[1] > 0.0f;
}

static inline float vp_fold_center_sample(const float input[2], const float gains[2])
{
    /* Each output speaker receives centre/LFE with a 3 dB reduction. */
    return (input[0] * gains[0] + input[1] * gains[1]) * 0.70710678f;
}

#endif
