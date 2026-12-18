/* BoxForever's Android Vulkan transport for the ZeroFG compute library. */
#ifndef HLE_FRAMEGEN_H
#define HLE_FRAMEGEN_H

#include <stdbool.h>
#include <stdint.h>
#include <volk.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct HleFrameGen HleFrameGen;

HleFrameGen *hle_fg_create(const struct VolkDeviceTable *vk, VkInstance instance,
                          VkPhysicalDevice physical, VkDevice device,
                          uint32_t api, bool sync2, bool fp16,
                          uint32_t width, uint32_t height, unsigned contexts);
void hle_fg_destroy(HleFrameGen *fg);

VkImageView hle_fg_record(HleFrameGen *fg, VkCommandBuffer cmd, unsigned slot,
                          VkImage current, VkImageView current_view, bool interpolate,
                          bool *previous_scene_fallback);

#ifdef __cplusplus
}
#endif

#endif
