#pragma once
#include <stdbool.h>

/* A timed-out acquire already waited up to 2 ms. Poll events and allow
 * one early refresh. Persistent stalls still take the normal idle delay. */
static inline bool nc_window_retry(bool *used, bool transient, bool paced)
{
    const bool retry = transient && !paced && !*used;
    *used = retry;
    return retry;
}
