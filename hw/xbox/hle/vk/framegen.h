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
                          uint32_t api, uint32_t queue_family, bool sync2, bool fp16,
                          uint32_t width, uint32_t height, unsigned contexts, bool reduced);
void hle_fg_destroy(HleFrameGen *fg);

VkImageView hle_fg_record(HleFrameGen *fg, VkCommandBuffer cmd, unsigned slot,
                          VkImage current, VkImageView current_view, bool interpolate);
/* Read only after this presentation slot's Vulkan work has completed. */
bool hle_fg_result(HleFrameGen *fg, unsigned slot, bool *scene_fallback, bool *relit, uint64_t *gpu_ns);

#ifdef __cplusplus
}
#endif

#endif
