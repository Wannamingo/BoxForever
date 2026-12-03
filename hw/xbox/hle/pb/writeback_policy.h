#ifndef HAKUX_HLE_PB_WRITEBACK_POLICY_H
#define HAKUX_HLE_PB_WRITEBACK_POLICY_H

#include <stdbool.h>
#include <stdint.h>

#define WRITEBACK_MAX 16384u
#define CPU_WRITEBACK_FRAMES 60u

static inline bool pb_writeback_eligible(uint64_t bytes, bool cpu_writeback, bool cpu_used)
{
    return bytes <= WRITEBACK_MAX || (cpu_writeback && cpu_used);
}

static inline bool pb_writeback_expired(uint64_t frame, uint64_t cpu_frame)
{
    return frame > cpu_frame && frame - cpu_frame > CPU_WRITEBACK_FRAMES;
}

#endif
