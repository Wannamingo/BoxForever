/* BoxForever: reuse the renderer's device, queue and in-flight command buffers. */
#include "framegen.h"

#include <android/log.h>
#include <memory>
#include <new>
#include <zerofg/zerofg.h>

namespace {

constexpr char Tag[] = "BoxForever-ZeroFG";
constexpr VkFormat SourceFormat = VK_FORMAT_R8G8B8A8_UNORM;
constexpr VkFormat GeneratedFormat = VK_FORMAT_A2B10G10R10_UNORM_PACK32;
constexpr VkImageUsageFlags HistoryUsage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
constexpr VkImageUsageFlags GeneratedUsage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_STORAGE_BIT;
constexpr VkImageSubresourceRange ColorRange{VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

struct Picture {
    VkImage image{};
    VkImageView view{};
    VkDeviceMemory memory{};
};

} // namespace

struct HleFrameGen {
    const VolkDeviceTable *vk;
    VkDevice device;
    VkPhysicalDeviceMemoryProperties memory{};
    VkExtent3D size;
    Picture history, generated;
    std::unique_ptr<zerofg::Interpolator> engine;
    bool history_layout_set = false;
    bool generated_layout_set = false;
    uint64_t history_sequence = 0;

    HleFrameGen(const VolkDeviceTable *table, VkDevice logical, uint32_t width, uint32_t height)
        : vk(table), device(logical), size{width, height, 1} {}

    ~HleFrameGen()
    {
        engine.reset();
        destroy(history);
        destroy(generated);
    }

    void destroy(const Picture &picture) const
    {
        if (picture.view) vk->vkDestroyImageView(device, picture.view, nullptr);
        if (picture.image) vk->vkDestroyImage(device, picture.image, nullptr);
        if (picture.memory) vk->vkFreeMemory(device, picture.memory, nullptr);
    }

    bool allocate(Picture &picture, VkFormat format, VkImageUsageFlags usage) const
    {
        const VkImageCreateInfo image{
            .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
            .imageType = VK_IMAGE_TYPE_2D, .format = format, .extent = size,
            .mipLevels = 1, .arrayLayers = 1, .samples = VK_SAMPLE_COUNT_1_BIT,
            .tiling = VK_IMAGE_TILING_OPTIMAL, .usage = usage,
            .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
            .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
        };
        if (vk->vkCreateImage(device, &image, nullptr, &picture.image) != VK_SUCCESS) return false;
        VkMemoryRequirements requirements{};
        vk->vkGetImageMemoryRequirements(device, picture.image, &requirements);
        for (uint32_t i = 0; i < memory.memoryTypeCount; ++i) {
            if (!(requirements.memoryTypeBits & (1u << i)) ||
                !(memory.memoryTypes[i].propertyFlags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)) continue;
            const VkMemoryAllocateInfo allocation{
                .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
                .allocationSize = requirements.size, .memoryTypeIndex = i,
            };
            if (vk->vkAllocateMemory(device, &allocation, nullptr, &picture.memory) != VK_SUCCESS ||
                vk->vkBindImageMemory(device, picture.image, picture.memory, 0) != VK_SUCCESS) return false;
            const VkImageViewCreateInfo view{
                .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = picture.image,
                .viewType = VK_IMAGE_VIEW_TYPE_2D, .format = format, .subresourceRange = ColorRange,
            };
            return vk->vkCreateImageView(device, &view, nullptr, &picture.view) == VK_SUCCESS;
        }
        return false;
    }

    void barrier(VkCommandBuffer cmd, VkImage image, VkImageLayout old_layout, VkImageLayout new_layout,
                 VkPipelineStageFlags src, VkAccessFlags src_access,
                 VkPipelineStageFlags dst, VkAccessFlags dst_access) const
    {
        const VkImageMemoryBarrier change{
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .srcAccessMask = src_access, .dstAccessMask = dst_access,
            .oldLayout = old_layout, .newLayout = new_layout,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = image, .subresourceRange = ColorRange,
        };
        vk->vkCmdPipelineBarrier(cmd, src, dst, 0, 0, nullptr, 0, nullptr, 1, &change);
    }

    zerofg::Image describe(VkImage image, VkImageView view, VkFormat format, VkImageUsageFlags usage) const
    {
        zerofg::Image result;
        result.image = image;
        result.view = view;
        result.format = format;
        result.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        result.width = size.width;
        result.height = size.height;
        result.usage = usage;
        return result;
    }

    void remember(VkCommandBuffer cmd, VkImage current)
    {
        const auto read = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        const auto write = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        const auto compute = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        const auto transfer = VK_PIPELINE_STAGE_TRANSFER_BIT;
        barrier(cmd, current, read, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT,
                transfer, VK_ACCESS_TRANSFER_READ_BIT);
        barrier(cmd, history.image, history_layout_set ? read : VK_IMAGE_LAYOUT_UNDEFINED, write,
                history_layout_set ? compute : VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                history_layout_set ? VK_ACCESS_SHADER_READ_BIT : 0,
                transfer, VK_ACCESS_TRANSFER_WRITE_BIT);

        const VkImageCopy copy{
            .srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
            .dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1}, .extent = size,
        };
        vk->vkCmdCopyImage(cmd, current, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, history.image, write, 1, &copy);
        barrier(cmd, current, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, read, transfer, VK_ACCESS_TRANSFER_READ_BIT,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | compute, VK_ACCESS_SHADER_READ_BIT);
        barrier(cmd, history.image, write, read, transfer, VK_ACCESS_TRANSFER_WRITE_BIT,
                compute, VK_ACCESS_SHADER_READ_BIT);
        history_layout_set = true;
    }
};

HleFrameGen *hle_fg_create(const VolkDeviceTable *vk, VkInstance instance, VkPhysicalDevice physical,
                          VkDevice device, uint32_t api, bool sync2, bool fp16,
                          uint32_t width, uint32_t height, unsigned contexts)
{
    VkFormatProperties format{};
    vkGetPhysicalDeviceFormatProperties(physical, GeneratedFormat, &format);
    constexpr VkFormatFeatureFlags needed = VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
        VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
    if ((format.optimalTilingFeatures & needed) != needed) {
        __android_log_print(ANDROID_LOG_WARN, Tag, "Output format cannot be sampled and written on this driver");
        return nullptr;
    }
    std::unique_ptr<HleFrameGen> fg(new (std::nothrow) HleFrameGen(vk, device, width, height));
    if (!fg) return nullptr;

    zerofg::CreateInfo info;
    info.vulkan.instance = instance;
    info.vulkan.physical_device = physical;
    info.vulkan.device = device;
    info.vulkan.get_instance_proc_addr = vkGetInstanceProcAddr;
    info.frame_context_count = contexts;
    info.mode = zerofg::Mode::kReallyZero;
    info.backend = zerofg::Backend::kCompat;
    info.df_options = zerofg::kDfFast;
    info.capabilities.effective_api_version = api;
    info.capabilities.synchronization2_enabled = sync2;
    info.capabilities.shader_storage_image_extended_formats_enabled = true;
    info.capabilities.shader_float16_enabled = fp16;

    zerofg::Status status;
    fg->engine = zerofg::Interpolator::Create(info, &status);
    if (!fg->engine ||
        (status = fg->engine->Resize(width, height, SourceFormat, GeneratedFormat)) != zerofg::Status::kSuccess) {
        __android_log_print(ANDROID_LOG_WARN, Tag, "Initialization failed at %ux%u: ZeroFG status %d",
                            width, height, static_cast<int>(status));
        return nullptr;
    }
    vkGetPhysicalDeviceMemoryProperties(physical, &fg->memory);
    if (!fg->allocate(fg->history, SourceFormat, HistoryUsage) ||
        !fg->allocate(fg->generated, GeneratedFormat, GeneratedUsage)) {
        __android_log_print(ANDROID_LOG_WARN, Tag, "Could not allocate output/history at %ux%u", width, height);
        return nullptr;
    }
    __android_log_print(ANDROID_LOG_INFO, Tag, "Ready: %ux%u, Fast, half=%d", width, height,
                        fg->engine->HalfPrecision());
    return fg.release();
}

void hle_fg_destroy(HleFrameGen *fg)
{
    delete fg;
}

VkImageView hle_fg_record(HleFrameGen *fg, VkCommandBuffer cmd, unsigned slot,
                         VkImage current, VkImageView current_view, bool interpolate)
{
    VkImageView result = VK_NULL_HANDLE;
    if (interpolate && fg->history_layout_set) {
        if (!fg->generated_layout_set) {
            fg->barrier(cmd, fg->generated.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            fg->generated_layout_set = true;
        }

        auto previous = fg->describe(fg->history.image, fg->history.view, SourceFormat, HistoryUsage);
        auto next = fg->describe(current, current_view, SourceFormat, VK_IMAGE_USAGE_SAMPLED_BIT);
        previous.sequence = fg->history_sequence;
        next.sequence = previous.sequence + 1;
        const auto output = fg->describe(fg->generated.image, fg->generated.view, GeneratedFormat, GeneratedUsage);
        const auto status = fg->engine->Interpolate(cmd, slot, previous, next, 0.5f, output);
        if (status == zerofg::Status::kSuccess) result = output.view;
        else __android_log_print(ANDROID_LOG_WARN, Tag, "Interpolation failed: ZeroFG status %d", static_cast<int>(status));
    }
    // A non-interpolated copy starts a fresh sequence after a gap, pause or format change.
    fg->history_sequence += result ? 1 : 2;
    fg->remember(cmd, current);
    return result;
}
