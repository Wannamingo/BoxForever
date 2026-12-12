#include "native/core/read_timing.h"

#include <stdio.h>
#include <stdlib.h>

int main(void)
{
    const struct {
        uint32_t title;
        NcReadTimingProfile expected[3];
    } cases[] = {
        {0x5553001d, {NC_READ_PROFILE_CONSOLE, NC_READ_PROFILE_CONSOLE, NC_READ_PROFILE_NONE}},
        {0x42530001, {NC_READ_PROFILE_CONSOLE, NC_READ_PROFILE_CONSOLE, NC_READ_PROFILE_NONE}},
        {0x42530005, {NC_READ_PROFILE_CONSOLE, NC_READ_PROFILE_CONSOLE, NC_READ_PROFILE_NONE}},
        {0x41560045, {NC_READ_PROFILE_DVD_STREAMING, NC_READ_PROFILE_DVD_STREAMING, NC_READ_PROFILE_NONE}},
        {0x55530058, {NC_READ_PROFILE_NONE, NC_READ_PROFILE_CONSOLE, NC_READ_PROFILE_NONE}},
        {0, {NC_READ_PROFILE_NONE, NC_READ_PROFILE_CONSOLE, NC_READ_PROFILE_NONE}},
    };
    const char *names[] = {"auto", "on", "off"};
    for (unsigned m = 0; m < sizeof(names) / sizeof(*names); ++m) {
        NcReadTimingMode mode;
        if (!nc_read_timing_parse(names[m], &mode)) return EXIT_FAILURE;
        for (unsigned i = 0; i < sizeof(cases) / sizeof(*cases); ++i) {
            if (nc_read_timing_resolve(cases[i].title, mode) != cases[i].expected[m]) {
                fprintf(stderr, "incorrect profile for title %08x in %s\n", (unsigned)cases[i].title, names[m]);
                return EXIT_FAILURE;
            }
        }
    }
    const char *invalid[] = {"", "OFF", "1", "off\n", "true"};
    for (unsigned i = 0; i < sizeof(invalid) / sizeof(*invalid); ++i) {
        NcReadTimingMode mode = NC_READ_TIMING_OFF;
        if (nc_read_timing_parse(invalid[i], &mode) || mode != NC_READ_TIMING_AUTO) return EXIT_FAILURE;
    }
    return EXIT_SUCCESS;
}
