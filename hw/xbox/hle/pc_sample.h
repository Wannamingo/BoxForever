/* A host PC is a 16-byte bucket in the core DSO. Reserve a payload for
 * other libraries that cannot collide with IDLE even during a sysop. */
#ifndef HW_XBOX_HLE_PC_SAMPLE_H
#define HW_XBOX_HLE_PC_SAMPLE_H

#include <stdbool.h>
#include <stdint.h>

#define HLE_PC_HOST     0xf0000000u
#define HLE_PC_SYSOP    0x08000000u
#define HLE_PC_EXTERNAL 0x07fffffeu
#define HLE_PC_IDLE     0xffffffffu

static inline uint32_t hle_pc_host(uintptr_t pc, uintptr_t base, uintptr_t span, bool sysop)
{
    uintptr_t off = pc - base;
    uint32_t bucket = pc >= base && off < span && (off >> 4) < HLE_PC_EXTERNAL
                    ? (uint32_t)(off >> 4) : HLE_PC_EXTERNAL;
    return HLE_PC_HOST | (sysop ? HLE_PC_SYSOP : 0u) | bucket;
}

static inline bool hle_pc_external(uint32_t pc)
{
    return (pc & ~HLE_PC_SYSOP) == (HLE_PC_HOST | HLE_PC_EXTERNAL);
}

#endif
