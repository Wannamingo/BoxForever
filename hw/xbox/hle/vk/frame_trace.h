#ifndef HLE_FRAME_TRACE_H
#define HLE_FRAME_TRACE_H

#include <stdbool.h>
#include <stdint.h>

void hle_frame_trace_arm(uint64_t deadline_ns);
bool hle_frame_trace_active(void);
void hle_frame_trace(const char *event, const char *format, ...) __attribute__((format(printf, 2, 3)));

#endif
