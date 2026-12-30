#pragma once
#include <string.h>

/* Never pass arbitrary property text to the FEX configuration parser.
 * An explicit request for the upstream setting takes priority. */
static inline const char *nc_jit_limit(const char *stock, const char *requested)
{
    if (stock && !strcmp(stock, "1")) return NULL;
    if (!strcmp(requested, "2048")) return "2048";
    if (!strcmp(requested, "5000")) return "5000";
    return "1024";
}
