/* The destination of a single, non-GENERAL NV2A graphics surface transition.
 * Keep dependencies on previous writes. Only the first consumer stages
 * need to wait. Never apply this to uploads, swapchain or compute images. */
#ifndef HW_XBOX_HLE_VK_SURFACE_SYNC_H
#define HW_XBOX_HLE_VK_SURFACE_SYNC_H

#include <stdbool.h>
#include <vulkan/vulkan_core.h>

static inline VkPipelineStageFlags2 hle_surface_dst_stage(VkImageLayout layout, bool overlap)
{
    if (!overlap) {
        return VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT;
    }
    switch (layout) {
    case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL:
        return VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT;
    case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL:
        return VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT;
    case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL:
        /* NV2A texture bindings, gamma and Z conversion sample in fragment shaders. */
        return VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
    case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL:
    case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL:
        return VK_PIPELINE_STAGE_2_TRANSFER_BIT;
    default:
        return VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT;
    }
}

#endif
