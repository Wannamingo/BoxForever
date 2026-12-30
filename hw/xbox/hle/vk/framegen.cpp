/* BoxForever: reuse the renderer's device, queue and in-flight command buffers. */
#include "framegen.h"
#include "framegen_guard_shader.h"

extern "C" {
#include <glib.h>
#include "hw/xbox/hle/shader/glsl_compile.h"
}

#include <android/log.h>
#include <memory>
#include <new>
#include <utility>
#include <vector>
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
    // Quarter-size optical flow only. Keep both guard inputs and the presented
    // image at the original 640x480, including every non-interpolated frame.
    VkExtent3D flow_size;
    Picture flow_previous, flow_current, flow_output;
    bool reduced() const { return flow_size.width != size.width; }
    std::unique_ptr<zerofg::Interpolator> engine;
    bool history_layout_set = false;
    bool generated_layout_set = false;
    uint64_t history_sequence = 0;
    VkQueryPool timestamps{};
    uint64_t timestamp_mask{};
    double timestamp_period{};
    VkDescriptorSetLayout guard_descriptors{};
    VkPipelineLayout guard_layout{};
    VkPipeline guard_pipeline{};
    VkSampler guard_sampler{};
    VkBuffer guard_flags{};
    VkDeviceMemory guard_memory{};
    VkDescriptorPool guard_pool{};
    const uint32_t *guard_results = nullptr;
    std::vector<VkDescriptorSet> guard_sets;
    std::vector<uint8_t> guard_pending;

    HleFrameGen(const VolkDeviceTable *table, VkDevice logical, uint32_t width, uint32_t height, bool reduce)
        : vk(table), device(logical), size{width, height, 1},
          flow_size(reduce ? VkExtent3D{160, 120, 1} : size) {}

    ~HleFrameGen()
    {
        engine.reset();
        if (timestamps) vk->vkDestroyQueryPool(device, timestamps, nullptr);
        if (guard_results) vk->vkUnmapMemory(device, guard_memory);
        if (guard_pool) vk->vkDestroyDescriptorPool(device, guard_pool, nullptr);
        if (guard_flags) vk->vkDestroyBuffer(device, guard_flags, nullptr);
        if (guard_memory) vk->vkFreeMemory(device, guard_memory, nullptr);
        if (guard_sampler) vk->vkDestroySampler(device, guard_sampler, nullptr);
        if (guard_pipeline) vk->vkDestroyPipeline(device, guard_pipeline, nullptr);
        if (guard_layout) vk->vkDestroyPipelineLayout(device, guard_layout, nullptr);
        if (guard_descriptors) vk->vkDestroyDescriptorSetLayout(device, guard_descriptors, nullptr);
        destroy(flow_output);
        destroy(flow_current);
        destroy(flow_previous);
        destroy(history);
        destroy(generated);
    }

    void destroy(const Picture &picture) const
    {
        if (picture.view) vk->vkDestroyImageView(device, picture.view, nullptr);
        if (picture.image) vk->vkDestroyImage(device, picture.image, nullptr);
        if (picture.memory) vk->vkFreeMemory(device, picture.memory, nullptr);
    }

    bool allocate(Picture &picture, VkFormat format, VkImageUsageFlags usage, VkExtent3D extent) const
    {
        const VkImageCreateInfo image{
            .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
            .imageType = VK_IMAGE_TYPE_2D, .format = format, .extent = extent,
            .mipLevels = 1, .arrayLayers = 1, .samples = VK_SAMPLE_COUNT_1_BIT,
            .tiling = VK_IMAGE_TILING_OPTIMAL, .usage = usage,
            .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
            .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
        };
        if (vk->vkCreateImage(device, &image, nullptr, &picture.image) != VK_SUCCESS) return false;
        VkMemoryRequirements requirements{};
        vk->vkGetImageMemoryRequirements(device, picture.image, &requirements);
        const int type = memoryType(requirements.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        if (type < 0) return false;
        const VkMemoryAllocateInfo allocation{
            .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
            .allocationSize = requirements.size, .memoryTypeIndex = static_cast<uint32_t>(type),
        };
        if (vk->vkAllocateMemory(device, &allocation, nullptr, &picture.memory) != VK_SUCCESS ||
            vk->vkBindImageMemory(device, picture.image, picture.memory, 0) != VK_SUCCESS) return false;
        const VkImageViewCreateInfo view{
            .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = picture.image,
            .viewType = VK_IMAGE_VIEW_TYPE_2D, .format = format, .subresourceRange = ColorRange,
        };
        return vk->vkCreateImageView(device, &view, nullptr, &picture.view) == VK_SUCCESS;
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


    int memoryType(uint32_t bits, VkMemoryPropertyFlags flags) const
    {
        for (uint32_t i = 0; i < memory.memoryTypeCount; ++i) {
            if ((bits & (1u << i)) && (memory.memoryTypes[i].propertyFlags & flags) == flags)
                return static_cast<int>(i);
        }
        return -1;
    }

    bool initTiming(VkPhysicalDevice physical, uint32_t family, unsigned contexts)
    {
        uint32_t count = 0;
        vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, nullptr);
        if (family >= count) return false;
        std::vector<VkQueueFamilyProperties> families(count);
        vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, families.data());
        const unsigned bits = families[family].timestampValidBits;
        if (!bits || bits > 64) return false;
        VkPhysicalDeviceProperties properties{};
        vkGetPhysicalDeviceProperties(physical, &properties);
        timestamp_period = properties.limits.timestampPeriod;
        if (!(timestamp_period > 0)) return false;
        timestamp_mask = bits == 64 ? UINT64_MAX : (1ull << bits) - 1;
        const VkQueryPoolCreateInfo info{
            .sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO,
            .queryType = VK_QUERY_TYPE_TIMESTAMP, .queryCount = contexts * 2,
        };
        return vk->vkCreateQueryPool(device, &info, nullptr, &timestamps) == VK_SUCCESS;
    }

    bool initGuard(unsigned contexts)
    {
        const VkDescriptorSetLayoutBinding bindings[] = {
            {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
            {1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
            {2, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
            {3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
            {4, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        };
        const VkDescriptorSetLayoutCreateInfo descriptors{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,
            .bindingCount = 5, .pBindings = bindings,
        };
        if (vk->vkCreateDescriptorSetLayout(device, &descriptors, nullptr, &guard_descriptors) != VK_SUCCESS)
            return false;
        const VkPushConstantRange constants{VK_SHADER_STAGE_COMPUTE_BIT, 0, 3 * sizeof(uint32_t)};
        const VkPipelineLayoutCreateInfo layout{
            .sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
            .setLayoutCount = 1, .pSetLayouts = &guard_descriptors,
            .pushConstantRangeCount = 1, .pPushConstantRanges = &constants,
        };
        if (vk->vkCreatePipelineLayout(device, &layout, nullptr, &guard_layout) != VK_SUCCESS)
            return false;

        size_t words = 0;
        std::unique_ptr<uint32_t, decltype(&g_free)> code(
            hle_glsl_compile(HLE_SHADER_COMPUTE, HleFrameGenGuardSource, &words), g_free);
        if (!code) return false;
        const VkShaderModuleCreateInfo shader_info{
            .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
            .codeSize = words * sizeof(uint32_t), .pCode = code.get(),
        };
        VkShaderModule shader = VK_NULL_HANDLE;
        if (vk->vkCreateShaderModule(device, &shader_info, nullptr, &shader) != VK_SUCCESS)
            return false;
        const VkComputePipelineCreateInfo pipeline{
            .sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO,
            .stage = {.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
                      .stage = VK_SHADER_STAGE_COMPUTE_BIT, .module = shader, .pName = "main"},
            .layout = guard_layout,
        };
        const VkResult built = vk->vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &pipeline, nullptr, &guard_pipeline);
        vk->vkDestroyShaderModule(device, shader, nullptr);
        if (built != VK_SUCCESS) return false;

        const VkSamplerCreateInfo sampler{
            .sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
            .magFilter = VK_FILTER_LINEAR, .minFilter = VK_FILTER_LINEAR,
            .mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST,
            .addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
            .addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
            .addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        };
        if (vk->vkCreateSampler(device, &sampler, nullptr, &guard_sampler) != VK_SUCCESS)
            return false;

        const VkBufferCreateInfo buffer{
            .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO,
            .size = contexts * sizeof(uint32_t), .usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,
            .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
        };
        if (vk->vkCreateBuffer(device, &buffer, nullptr, &guard_flags) != VK_SUCCESS)
            return false;
        VkMemoryRequirements requirements{};
        vk->vkGetBufferMemoryRequirements(device, guard_flags, &requirements);
        const int type = memoryType(requirements.memoryTypeBits,
                                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        if (type < 0) return false;
        const VkMemoryAllocateInfo allocation{
            .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
            .allocationSize = requirements.size, .memoryTypeIndex = static_cast<uint32_t>(type),
        };
        void *mapped = nullptr;
        if (vk->vkAllocateMemory(device, &allocation, nullptr, &guard_memory) != VK_SUCCESS ||
            vk->vkBindBufferMemory(device, guard_flags, guard_memory, 0) != VK_SUCCESS ||
            vk->vkMapMemory(device, guard_memory, 0, VK_WHOLE_SIZE, 0, &mapped) != VK_SUCCESS)
            return false;
        guard_results = static_cast<const uint32_t *>(mapped);

        const VkDescriptorPoolSize sizes[] = {
            {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 3 * contexts},
            {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, contexts},
            {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, contexts},
        };
        const VkDescriptorPoolCreateInfo pool{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
            .maxSets = contexts, .poolSizeCount = 3, .pPoolSizes = sizes,
        };
        if (vk->vkCreateDescriptorPool(device, &pool, nullptr, &guard_pool) != VK_SUCCESS)
            return false;
        std::vector<VkDescriptorSetLayout> layouts(contexts, guard_descriptors);
        guard_sets.resize(contexts);
        guard_pending.resize(contexts);
        const VkDescriptorSetAllocateInfo sets{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
            .descriptorPool = guard_pool, .descriptorSetCount = contexts, .pSetLayouts = layouts.data(),
        };
        return vk->vkAllocateDescriptorSets(device, &sets, guard_sets.data()) == VK_SUCCESS;
    }

    bool takeResult(unsigned slot, bool *fallback, bool *relit, uint64_t *gpu_ns)
    {
        if (!guard_pending[slot]) return false;
        guard_pending[slot] = false;
        // The guard writes 1 for a cut, 2 for a recoverable exposure change.
        *fallback = guard_results[slot] == 1;
        *relit = guard_results[slot] == 2;
        *gpu_ns = 0;
        uint64_t times[2]{};
        if (vk->vkGetQueryPoolResults(device, timestamps, slot * 2, 2, sizeof(times),
                                      times, sizeof(times[0]), VK_QUERY_RESULT_64_BIT) == VK_SUCCESS) {
            const uint64_t ticks = (times[1] - times[0]) & timestamp_mask;
            const double ns = ticks * timestamp_period;
            if (ns > 0 && ns < 1000000000.0) *gpu_ns = static_cast<uint64_t>(ns);
        }
        return true;
    }

    void guard(VkCommandBuffer cmd, unsigned slot, VkImageView current)
    {
        constexpr auto compute = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        constexpr auto read = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        constexpr auto write = VK_IMAGE_LAYOUT_GENERAL;
        const VkDescriptorSet set = guard_sets[slot];
        const VkDescriptorImageInfo pictures[] = {
            {guard_sampler, history.view, read}, {guard_sampler, current, read},
            {VK_NULL_HANDLE, generated.view, write},
            {guard_sampler, reduced() ? flow_output.view : current, read},
        };
        const VkDescriptorBufferInfo flags{guard_flags, 0, VK_WHOLE_SIZE};
        const VkWriteDescriptorSet writes[] = {
            {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = set, .dstBinding = 0,
             .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .pImageInfo = &pictures[0]},
            {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = set, .dstBinding = 1,
             .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .pImageInfo = &pictures[1]},
            {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = set, .dstBinding = 2,
             .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, .pImageInfo = &pictures[2]},
            {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = set, .dstBinding = 3,
             .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, .pBufferInfo = &flags},
            {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = set, .dstBinding = 4,
             .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, .pImageInfo = &pictures[3]},
        };
        vk->vkUpdateDescriptorSets(device, 5, writes, 0, nullptr);
        if (reduced()) {
            barrier(cmd, flow_output.image, read, read, compute, VK_ACCESS_SHADER_WRITE_BIT,
                    compute, VK_ACCESS_SHADER_READ_BIT);
            barrier(cmd, generated.image, VK_IMAGE_LAYOUT_UNDEFINED, write,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                    compute, VK_ACCESS_SHADER_WRITE_BIT);
        } else {
            barrier(cmd, generated.image, read, write,
                    compute, VK_ACCESS_SHADER_WRITE_BIT, compute, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
        }
        vk->vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, guard_pipeline);
        vk->vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, guard_layout, 0, 1, &set, 0, nullptr);

        uint32_t work[] = {slot, 1, reduced() ? 1u : 0u};
        vk->vkCmdPushConstants(cmd, guard_layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(work), work);
        vk->vkCmdDispatch(cmd, 1, 1, 1);
        const VkBufferMemoryBarrier classified{
            .sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER,
            .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
            .dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_HOST_READ_BIT,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .buffer = guard_flags, .offset = slot * sizeof(uint32_t), .size = sizeof(uint32_t),
        };
        vk->vkCmdPipelineBarrier(cmd, compute, compute | VK_PIPELINE_STAGE_HOST_BIT,
                                 0, 0, nullptr, 1, &classified, 0, nullptr);
        work[1] = 0;
        vk->vkCmdPushConstants(cmd, guard_layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(work), work);
        vk->vkCmdDispatch(cmd, (size.width + 7) / 8, (size.height + 7) / 8, 1);
        barrier(cmd, generated.image, write, read,
                compute, VK_ACCESS_SHADER_WRITE_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
        guard_pending[slot] = true;
    }

    zerofg::Image describe(VkImage image, VkImageView view, VkFormat format, VkImageUsageFlags usage) const
    {
        zerofg::Image result;
        result.image = image;
        result.view = view;
        result.format = format;
        result.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        result.width = flow_size.width;
        result.height = flow_size.height;
        result.usage = usage;
        return result;
    }

    // Downsample exactly once per real frame, then exchange the two inputs.
    // The full-size copy below remains available to the scene and HUD guard.
    void prepareFlow(VkCommandBuffer cmd, VkImage current)
    {
        constexpr auto read = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        constexpr auto src = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        constexpr auto dst = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        constexpr auto transfer = VK_PIPELINE_STAGE_TRANSFER_BIT;
        constexpr auto compute = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        barrier(cmd, current, read, src, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT, transfer, VK_ACCESS_TRANSFER_READ_BIT);
        barrier(cmd, flow_current.image, VK_IMAGE_LAYOUT_UNDEFINED, dst, compute | transfer,
                VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT, transfer, VK_ACCESS_TRANSFER_WRITE_BIT);
        const VkImageBlit blit{
            .srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
            .srcOffsets = {{}, {int32_t(size.width), int32_t(size.height), 1}},
            .dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
            .dstOffsets = {{}, {int32_t(flow_size.width), int32_t(flow_size.height), 1}},
        };
        vk->vkCmdBlitImage(cmd, current, src, flow_current.image, dst, 1, &blit, VK_FILTER_LINEAR);
        barrier(cmd, flow_current.image, dst, read, transfer, VK_ACCESS_TRANSFER_WRITE_BIT,
                compute, VK_ACCESS_SHADER_READ_BIT);
        barrier(cmd, current, src, read, transfer, VK_ACCESS_TRANSFER_READ_BIT,
                compute | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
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
                          VkDevice device, uint32_t api, uint32_t queue_family, bool sync2, bool fp16,
                          uint32_t width, uint32_t height, unsigned contexts, bool reduced)
{
    VkFormatProperties format{};
    vkGetPhysicalDeviceFormatProperties(physical, GeneratedFormat, &format);
    constexpr VkFormatFeatureFlags needed = VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT |
        VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
    if ((format.optimalTilingFeatures & needed) != needed) {
        __android_log_print(ANDROID_LOG_WARN, Tag, "Output format cannot be sampled and written on this driver");
        return nullptr;
    }
    if (reduced) {
        vkGetPhysicalDeviceFormatProperties(physical, SourceFormat, &format);
        constexpr auto blit = VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT |
                              VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
        if ((format.optimalTilingFeatures & blit) != blit) {
            __android_log_print(ANDROID_LOG_WARN, Tag, "No linear blit for reduced flow");
            return nullptr;
        }
    }
    std::unique_ptr<HleFrameGen> fg(new (std::nothrow) HleFrameGen(vk, device, width, height, reduced));
    if (!fg) return nullptr;
    if (!fg->initTiming(physical, queue_family, contexts)) {
        __android_log_print(ANDROID_LOG_WARN, Tag, "GPU timestamps unavailable, using guest frames");
        return nullptr;
    }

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
        (status = fg->engine->Resize(fg->flow_size.width, fg->flow_size.height, SourceFormat, GeneratedFormat)) != zerofg::Status::kSuccess) {
        __android_log_print(ANDROID_LOG_WARN, Tag, "Initialization failed at %ux%u: ZeroFG status %d",
                            width, height, static_cast<int>(status));
        return nullptr;
    }
    vkGetPhysicalDeviceMemoryProperties(physical, &fg->memory);
    if (!fg->allocate(fg->history, SourceFormat, HistoryUsage, fg->size) ||
        !fg->allocate(fg->generated, GeneratedFormat, GeneratedUsage, fg->size) ||
        (reduced && (!fg->allocate(fg->flow_current, SourceFormat, HistoryUsage, fg->flow_size) ||
                     !fg->allocate(fg->flow_previous, SourceFormat, HistoryUsage, fg->flow_size) ||
                     !fg->allocate(fg->flow_output, GeneratedFormat, GeneratedUsage, fg->flow_size)))) {
        __android_log_print(ANDROID_LOG_WARN, Tag, "Could not allocate output/history at %ux%u", width, height);
        return nullptr;
    }
    if (!fg->initGuard(contexts)) {
        __android_log_print(ANDROID_LOG_WARN, Tag, "Motion protection unavailable, using guest frames");
        return nullptr;
    }
    __android_log_print(ANDROID_LOG_INFO, Tag, "Ready: %ux%u, flow=%ux%u, Fast with motion protection, half=%d",
                        width, height, fg->flow_size.width, fg->flow_size.height,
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
    const bool record = interpolate && fg->history_layout_set;
    if (record) {
        fg->vk->vkCmdResetQueryPool(cmd, fg->timestamps, slot * 2, 2);
        fg->vk->vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, fg->timestamps, slot * 2);
    }
    if (fg->reduced()) fg->prepareFlow(cmd, current);
    if (record) {
        const Picture &target = fg->reduced() ? fg->flow_output : fg->generated;
        if (!fg->generated_layout_set) {
            fg->barrier(cmd, target.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            fg->generated_layout_set = true;
        }

        const Picture &prior = fg->reduced() ? fg->flow_previous : fg->history;
        auto previous = fg->describe(prior.image, prior.view, SourceFormat, HistoryUsage);
        auto next = fg->reduced() ? fg->describe(fg->flow_current.image, fg->flow_current.view, SourceFormat, HistoryUsage)
                                  : fg->describe(current, current_view, SourceFormat, VK_IMAGE_USAGE_SAMPLED_BIT);
        previous.sequence = fg->history_sequence;
        next.sequence = previous.sequence + 1;
        const auto output = fg->describe(target.image, target.view, GeneratedFormat, GeneratedUsage);
        const auto status = fg->engine->Interpolate(cmd, slot, previous, next, 0.5f, output);
        if (status == zerofg::Status::kSuccess) {
            fg->guard(cmd, slot, current_view);
            fg->vk->vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, fg->timestamps, slot * 2 + 1);
            result = fg->generated.view;
        } else {
            __android_log_print(ANDROID_LOG_WARN, Tag, "Interpolation failed: ZeroFG status %d", static_cast<int>(status));
        }
    }
    // A non-interpolated copy starts a fresh sequence after a gap, pause or format change.
    fg->history_sequence += result ? 1 : 2;
    if (fg->reduced()) std::swap(fg->flow_previous, fg->flow_current);
    fg->remember(cmd, current);
    return result;
}

bool hle_fg_result(HleFrameGen *fg, unsigned slot, bool *scene_fallback, bool *relit, uint64_t *gpu_ns)
{
    return fg->takeResult(slot, scene_fallback, relit, gpu_ns);
}
