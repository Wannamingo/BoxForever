#include "native/dev/apu/output_policy.h"
#include <stdio.h>
#include <stdbool.h>

#define CHECK(x) do { if (!(x)) { fprintf(stderr, "line %d: %s\n", __LINE__, #x); return 1; } } while (0)

/* Minimal dependencies of the production functions extracted by CMake. */
enum {
    MCPX_HW_MAX_VOICES = 8, NV_PAPU_FECTL = 3,
    NV_PAPU_FECTL_FEMETHMODE = 0xe0, NV_PAPU_FECTL_FEMETHMODE_FREE_RUNNING = 0,
    NV_PAVS_VOICE_PAR_STATE = 0, NV_PAVS_VOICE_TAR_PITCH_LINK = 1,
    SE2FE_IDLE_VOICE = 0x8000,
};
#define ARRAY_SIZE(x) (sizeof(x) / sizeof((x)[0]))
#define apu_ld(p) (*(p))
#define apu_ld_acq(p) (*(p))
#define apu_spin_trylock(p) (!*(p) && (*(p) = true))
#define apu_spin_unlock(p) (*(p) = false)
#define is_voice_locked(d, v) ((d)->locked[v])
#define voice_get_mask_nolock(d, cache, v, field, mask) ((void)(cache), (d)->table[v][field])
#define fe_method(d, method, v) ((d)->reported = (v))
#define off_notify_now(d, v) ((d)->notified = (v))

static const struct { unsigned top; } voice_list_regs[] = {{0}, {1}, {2}};
static uint16_t g_idle_last = UINT16_MAX;
typedef struct {
    uint32_t regs[4], table[MCPX_HW_MAX_VOICES][2];
    bool locked[MCPX_HW_MAX_VOICES];
    struct { bool fe_spin; uint8_t *voice_cache; } vp;
    unsigned reported, notified;
} MCPXAPUState;
#include "idle_report.h"

static int test_idle_report(void)
{
    MCPXAPUState d = {0};
    const uint16_t idle[] = {2, 4};
    d.regs[0] = d.regs[1] = UINT16_MAX;
    d.regs[2] = 1;
    d.table[1][1] = 1; /* stale walk, cycle without the candidate */
    idle_report(&d, idle, 2);
    CHECK(!d.reported && !d.notified && !d.vp.fe_spin);
    d.table[1][1] = 2;
    d.table[2][1] = 4;
    d.table[4][1] = UINT16_MAX;
    d.locked[2] = true;
    idle_report(&d, idle, 2);
    d.locked[2] = false;
    d.table[2][0] = 1; /* restarted */
    idle_report(&d, idle, 2);
    d.table[2][0] = 0;
    d.regs[NV_PAPU_FECTL] = 0xe0; /* trap still owned by guest */
    idle_report(&d, idle, 2);
    CHECK(!d.reported && !d.notified && !d.vp.fe_spin);
    d.regs[NV_PAPU_FECTL] = 0;
    idle_report(&d, idle, 2);
    CHECK(d.reported == 2 && d.notified == 2 && !d.vp.fe_spin);
    idle_report(&d, idle, 2);
    CHECK(d.reported == 4 && d.notified == 4 && !d.vp.fe_spin);
    return 0;
}

int main(void)
{
    CHECK(test_idle_report() == 0);
    const uint32_t burnout = 0x4541005bu;
    const int ep = 1024, step = 2048, cap = 48 * ep;
    CHECK(apu_prime_bytes(3848, 512, cap, ep) == 8 * step);
    CHECK(apu_prime_bytes(-1, 512, cap, ep) == 0);
    CHECK(apu_prime_bytes(3848, 512, 3 * ep, ep) == 2 * ep);
    CHECK(apu_prime_bytes(32768, 256, cap, ep) == 16 * ep);
    CHECK(apu_prime_bytes(256, 512, cap, ep) == step);
    ApuOutputLimits race = apu_output_limits(burnout, 100, step, cap, ep, 0, 0);
    CHECK(race.low == 6 * step && race.high == 8 * step);
    /* Five consecutive callbacks without producer progress, then refill. */
    int queued = race.low;
    for (int i = 0; i < 5; ++i) {
        CHECK(queued >= step);
        queued -= step;
    }
    CHECK(queued == step);
    ApuOutputLimits normal = apu_output_limits(0, 100, step, cap, ep, 0, 0);
    CHECK(normal.low == step && normal.high == 3 * step);
    /* A 960-frame mixer period may request two blocks back-to-back. */
    ApuOutputLimits shared = apu_output_limits(0, 100, step, cap, ep, 0, 960);
    CHECK(shared.low == 3 * step && shared.high == 5 * step);
    CHECK(shared.low - 2 * step >= step);
    CHECK(apu_output_limits(0, 100, step, cap, ep, 0, 512).low == step);
    CHECK(apu_output_limits(0, 100, step, cap, ep, 0, -1).low == step);
    CHECK(apu_output_limits(0, 100, step, cap, ep, 0, 1024).low == 3 * step);
    CHECK(apu_output_limits(0, 100, step, cap, ep, 0, 1025).low == 4 * step);
    CHECK(apu_output_limits(0, 100, step, cap, ep, 0, INT32_MAX).low == 4 * step);
    CHECK(apu_output_limits(burnout, 100, step, cap, ep, 0, 960).low == race.low);
    for (int n = 3; n <= 128; ++n) {
        const int room = (n - 1) * ep;
        for (int request = ep; request <= 16 * ep; request *= 2) {
            for (unsigned speed = 100; speed <= 200; speed += 50) {
                for (int rewind = 0; rewind <= 1; ++rewind) {
                    const int reserve = rewind ? (speed == 200 ? 112 : 96) * 192 * speed / 100 : 0;
                    ApuOutputLimits p = apu_output_limits(burnout, speed, request, n * ep, ep, reserve, 0);
                    ApuOutputLimits large = apu_output_limits(0, speed, request, n * ep, ep, reserve, 1920);
                    CHECK(large.low > 0 && large.low <= large.high && large.high <= room);
                    if (rewind || request != step || speed != 100) {
                        CHECK(large.low == p.low && large.high == p.high);
                    }
                    CHECK(p.low > 0 && p.low <= p.high && p.high <= room);
                    /* Startup can reach the target before the first drain. */
                    CHECK(((p.low + ep - 1) / ep) * ep <= room);
                    if (rewind || request != step || speed != 100) {
                        ApuOutputLimits other = apu_output_limits(0, speed, request, n * ep, ep, reserve, 0);
                        CHECK(p.low == other.low && p.high == other.high);
                        if (!rewind) {
                            CHECK(p.low == (request < room ? request : room));
                            CHECK(p.high == (3 * request < room ? 3 * request : room));
                        }
                    }
                }
            }
        }
    }
    ApuOutputLimits rewind = apu_output_limits(burnout, 200, step, cap, ep, 112 * 192 * 2, 0);
    CHECK(rewind.low == 43008 && rewind.high == 47104);
    puts("APU output limits passed");
    return 0;
}
