#ifndef NATIVE_DEV_PAD_MOVIE_H
#define NATIVE_DEV_PAD_MOVIE_H

#include <stdbool.h>
#include <stdint.h>

/* QA, after the game or its initial savestate has loaded. */
bool nc_pad_movie_start(const char *slot_path);
void nc_pad_movie_report(unsigned player, uint8_t report[20]);

#endif
