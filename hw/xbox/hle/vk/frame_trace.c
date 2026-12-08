#include "hw/xbox/hle/base.h"
#include "hw/xbox/hle/hle.h"
#include "hw/xbox/hle/vk/frame_trace.h"

#include <android/trace.h>
#include <stdarg.h>

static uint64_t deadline;

void hle_frame_trace_arm(uint64_t deadline_ns)
{
    __atomic_store_n(&deadline, deadline_ns, __ATOMIC_RELAXED);
}

bool hle_frame_trace_active(void)
{
    const uint64_t until = __atomic_load_n(&deadline, __ATOMIC_RELAXED);
    return until && (uint64_t)hle_now_ns() < until;
}

void hle_frame_trace(const char *event, const char *format, ...)
{
    if (!hle_frame_trace_active()) return;
    char details[180];
    va_list ap;
    va_start(ap, format);
    vsnprintf(details, sizeof(details), format, ap);
    va_end(ap);
    hle_log("hakuX-frame-trace", "%lld %s %s", (long long)hle_now_ns(), event, details);
    if (ATrace_isEnabled()) {
        char label[240];
        snprintf(label, sizeof(label), "BoxForever %s %s", event, details);
        ATrace_beginSection(label);
        ATrace_endSection();
    }
}
