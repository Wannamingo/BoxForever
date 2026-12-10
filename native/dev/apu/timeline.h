#ifndef NATIVE_DEV_APU_TIMELINE_H
#define NATIVE_DEV_APU_TIMELINE_H

#include <stdbool.h>
#include <stdint.h>

#define MCPX_APU_IRQ 5

void nc_apu_timeline_start(void);
extern bool nc_apu_timeline_enabled;
void nc_apu_timeline_write(const char *event, uint32_t a, uint32_t b, uint32_t c);

#define NC_APU_EVENT(event, a, b, c) do { \
    if (__atomic_load_n(&nc_apu_timeline_enabled, __ATOMIC_RELAXED)) \
        nc_apu_timeline_write(event, a, b, c); \
} while (0)

#endif
