#ifndef HAKUX_HLE_VK_SLANG_H
#define HAKUX_HLE_VK_SLANG_H

#include "hw/xbox/hle/vk/vkdev.h"

/* The activity publishes a private preset path. Vulkan resources belong to
 * the presenter and are changed between submits. */
void hle_slang_set_preset(const char *path);
bool hle_slang_available(void);
int hle_slang_status(void);
uint32_t hle_slang_generation(void);
bool hle_slang_prepare(const struct VolkDeviceTable *table);
VkImageView hle_slang_frame(const struct VolkDeviceTable *table, VkCommandBuffer cmd,
                            VkImage source, uint32_t source_w, uint32_t source_h,
                            uint32_t width, uint32_t height, uint64_t serial);

#endif
