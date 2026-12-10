#ifndef HW_XBOX_HLE_VK_GPU_CAPTURE_H
#define HW_XBOX_HLE_VK_GPU_CAPTURE_H

#include "hw/xbox/hle/front/cmd.h"

bool hle_gpu_capture_start(const char *path, uint32_t frame);
void hle_gpu_capture_alloc(uint32_t offset, uint32_t length);
void hle_gpu_capture_cmd(const HleCmdHdr *cmd);
bool hle_gpu_replay(const char *path, uint32_t draw_limit, uint32_t skip_draw, const char *inspect);
uint32_t hle_gpu_replay_scale(void);
void hle_gpu_replay_rendered(void);

#endif
