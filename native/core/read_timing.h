#ifndef NATIVE_CORE_READ_TIMING_H
#define NATIVE_CORE_READ_TIMING_H

#include <stdbool.h>
#include <stdint.h>
#include <string.h>

typedef enum NcReadTimingMode {
    NC_READ_TIMING_AUTO,
    NC_READ_TIMING_ON,
    NC_READ_TIMING_OFF,
} NcReadTimingMode;

typedef enum NcReadTimingProfile {
    NC_READ_PROFILE_NONE,
    NC_READ_PROFILE_CONSOLE,
    NC_READ_PROFILE_DVD_STREAMING,
} NcReadTimingProfile;

static inline bool nc_read_timing_parse(const char *text, NcReadTimingMode *mode)
{
    if (!strcmp(text, "on")) {
        *mode = NC_READ_TIMING_ON;
    } else if (!strcmp(text, "off")) {
        *mode = NC_READ_TIMING_OFF;
    } else {
        *mode = NC_READ_TIMING_AUTO;
        return !strcmp(text, "auto");
    }
    return true;
}

static inline NcReadTimingProfile nc_read_timing_resolve(uint32_t title_id, NcReadTimingMode mode)
{
    if (mode == NC_READ_TIMING_OFF) {
        return NC_READ_PROFILE_NONE;
    }
    switch (title_id) {
    case 0x5553001d: /* The Sands of Time */
    case 0x42530001: /* Morrowind */
    case 0x42530005: /* Morrowind Game of the Year Edition */
        return NC_READ_PROFILE_CONSOLE;
    case 0x41560045: /* True Crime: New York City */
        return NC_READ_PROFILE_DVD_STREAMING;
    default:
        return mode == NC_READ_TIMING_ON ? NC_READ_PROFILE_CONSOLE : NC_READ_PROFILE_NONE;
    }
}

static inline const char *nc_read_profile_name(NcReadTimingProfile profile)
{
    switch (profile) {
    case NC_READ_PROFILE_CONSOLE: return "console";
    case NC_READ_PROFILE_DVD_STREAMING: return "dvd_streaming";
    default: return "none";
    }
}

#endif
