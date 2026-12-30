#ifndef HLE_FRAME_METRICS_H
#define HLE_FRAME_METRICS_H

#include <stdbool.h>
#include <stdint.h>

typedef struct HleFrameId { uint32_t epoch, swap; } HleFrameId;
typedef enum { HLE_FRAME_GUEST, HLE_FRAME_SCANOUT, HLE_FRAME_FORCED } HleFrameSource;
typedef enum { HLE_FRAME_ACQUIRE, HLE_FRAME_SUBMIT, HLE_FRAME_PRESENT } HleFrameFailure;
enum { HLE_FRAMES_GUEST, HLE_FRAMES_QUEUED, HLE_FRAMES_DISPLAYED, HLE_FRAMES_SERIES };

typedef struct HleFrameIntervals {
    uint64_t count, p95_us, p99_us, max_us, long_gaps, age_us, fps_milli;
    bool valid;
    uint32_t low_milli;
} HleFrameIntervals;

typedef struct HleFrameSnapshot {
    uint64_t sampled_ns;
    uint64_t producer, guest, queued, accepted, displayed, repeated, shader, no_front, fallback;
    uint64_t planned, coalesced, failures[3], failed_frames[3], compositor_loss, untimed, overflow;
    HleFrameIntervals series[HLE_FRAMES_SERIES];
} HleFrameSnapshot;

uint32_t hle_frames_epoch(void);
void hle_frames_new_epoch(void);
void hle_frames_pause(bool paused, uint64_t now);
void hle_frames_surface(bool available);
void hle_frames_producer(uint32_t swap, HleFrameSource source);
void hle_frames_front(HleFrameId id, uint64_t now);
HleFrameId hle_frames_acquire_start(void);
void hle_frames_acquire_end(HleFrameId id, bool success);
void hle_frames_limit(void);
void hle_frames_acquired(HleFrameId id);
void hle_frames_failure(HleFrameId id, HleFrameFailure stage);
void hle_frames_swapchain(uint32_t epoch);
void hle_frames_queued(HleFrameId id, bool shader, uint32_t vk_epoch, uint32_t present_id, uint64_t now);
void hle_frames_displayed(uint32_t vk_epoch, uint32_t present_id, uint64_t actual_ns);
/* Explicit drop evidence only. An absent Vulkan timestamp stays unresolved. */
void hle_frames_compositor_drop(uint32_t vk_epoch, uint32_t present_id);
HleFrameSnapshot hle_frames_rates(uint64_t now);
HleFrameSnapshot hle_frames_snapshot(uint64_t now);
/* Report intervals are measured at the pause boundary until emulation resumes. */
HleFrameSnapshot hle_frames_report_snapshot(uint64_t now);

enum { HLE_FRAME_GRAPH_BUCKETS = 100, HLE_FRAME_GRAPH_BUCKET_US = 80000 };

typedef struct HleFrameGraph {
    uint64_t end_ns, first_ns;
    uint32_t peak_us[HLE_FRAMES_SERIES][HLE_FRAME_GRAPH_BUCKETS];
} HleFrameGraph;

/* Recent per-bucket maxima on a shared time axis; zero means no sample. */
void hle_frames_graph(uint64_t now, HleFrameGraph *out);

typedef enum HleFgState {
    HLE_FG_OFF, HLE_FG_WARMING_UP, HLE_FG_BUDGET, HLE_FG_TURNING, HLE_FG_ACTIVE, HLE_FG_UNAVAILABLE
} HleFgState;

enum { HLE_FG_GENERATED, HLE_FG_FALLBACK, HLE_FG_UNRESOLVED, HLE_FG_KINDS };

typedef struct HleFgWindow {
    HleFgState state;
    bool timing_supported;
    uint32_t guest_queued, guest_shown;
    uint32_t queued[HLE_FG_KINDS], shown[HLE_FG_KINDS];
    uint32_t gpu_samples, gpu_mean_us, gpu_max_us;
} HleFgWindow;

void hle_frames_fg_state(HleFgState state);
void hle_frames_fg_timing(bool supported);
void hle_frames_fg_queued(uint64_t token, uint32_t vk_epoch, uint32_t present_id, uint64_t now);
void hle_frames_fg_result(uint64_t token, bool fallback, uint64_t gpu_ns);
HleFgWindow hle_frames_fg_window(uint64_t now);

#endif
