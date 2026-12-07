#include "hw/xbox/hle/base.h"
#include "hw/xbox/hle/hle.h"
#include "hw/xbox/hle/vk/slang.h"

#ifdef HAKUX_LIBRASHADER
#define LIBRA_RUNTIME_VULKAN
#include <librashader.h>
#include <dlfcn.h>
#include <limits.h>
#include <pthread.h>

enum { SLANG_NONE, SLANG_PENDING, SLANG_ACTIVE, SLANG_FAILED };

static pthread_mutex_t g_request_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_once_t g_load_once = PTHREAD_ONCE_INIT;
static char g_request[PATH_MAX];
static uint32_t g_requested;
static int g_status;

static struct {
    void *library;
    PFN_libra_preset_create preset_create;
    PFN_libra_preset_free preset_free;
    PFN_libra_vk_filter_chain_create_deferred create;
    PFN_libra_vk_filter_chain_frame frame;
    PFN_libra_vk_filter_chain_free free_chain;
    PFN_libra_error_write error_write;
    PFN_libra_error_free_string error_free_string;
    PFN_libra_error_free error_free;
} g_api;

static struct {
    uint32_t applied;
    libra_vk_filter_chain_t chain;
    VkImage image;
    VkImageView view;
    VkDeviceMemory memory;
    uint32_t width, height;
    uint64_t serial;
    size_t frame_count;
    bool drawn, failed;
} g_slang;

static void load_library(void)
{
    void *library = dlopen("liblibrashader_capi.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) {
        hle_log("hakuX-slang", "runtime unavailable: %s", dlerror());
        return;
    }
    PFN_libra_instance_abi_version abi = (PFN_libra_instance_abi_version)dlsym(library, "libra_instance_abi_version");
    PFN_libra_instance_api_version api = (PFN_libra_instance_api_version)dlsym(library, "libra_instance_api_version");
    if (!abi || !api || abi() != LIBRASHADER_CURRENT_ABI || api() < LIBRASHADER_CURRENT_VERSION) goto fail;
#define LOAD(field, name) do { \
    g_api.field = (PFN_##name)dlsym(library, #name); \
    if (!g_api.field) goto fail; \
} while (0)
    LOAD(preset_create, libra_preset_create);
    LOAD(preset_free, libra_preset_free);
    LOAD(create, libra_vk_filter_chain_create_deferred);
    LOAD(frame, libra_vk_filter_chain_frame);
    LOAD(free_chain, libra_vk_filter_chain_free);
    LOAD(error_write, libra_error_write);
    LOAD(error_free_string, libra_error_free_string);
    LOAD(error_free, libra_error_free);
#undef LOAD
    g_api.library = library;
    return;
fail:
    hle_log("hakuX-slang", "runtime ABI is incompatible");
    dlclose(library);
}

bool hle_slang_available(void)
{
    pthread_once(&g_load_once, load_library);
    return g_api.library != NULL;
}

void hle_slang_set_preset(const char *path)
{
    if (!path) path = "";
    if (strlen(path) >= sizeof(g_request)) return;
    pthread_mutex_lock(&g_request_lock);
    if (strcmp(path, g_request) || (*path && hle_slang_status() == SLANG_FAILED)) {
        strcpy(g_request, path);
        __atomic_store_n(&g_status, *path ? SLANG_PENDING : SLANG_NONE, __ATOMIC_RELEASE);
        __atomic_add_fetch(&g_requested, 1, __ATOMIC_RELEASE);
    }
    pthread_mutex_unlock(&g_request_lock);
}

uint32_t hle_slang_generation(void) { return __atomic_load_n(&g_requested, __ATOMIC_ACQUIRE); }
int hle_slang_status(void) { return __atomic_load_n(&g_status, __ATOMIC_ACQUIRE); }

static void set_status(int status)
{
    pthread_mutex_lock(&g_request_lock);
    if (g_slang.applied == hle_slang_generation()) __atomic_store_n(&g_status, status, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&g_request_lock);
}

static bool reported(libra_error_t error, const char *phase)
{
    if (!error) return true;
    char *message = NULL;
    g_api.error_write(error, &message);
    hle_log("hakuX-slang", "%s: %s", phase, message ? message : "unknown error");
    if (message) g_api.error_free_string(&message);
    g_api.error_free(&error);
    return false;
}

static bool wait_queue(const struct VolkDeviceTable *table)
{
    hle_vk_queue_lock();
    VkResult result = hle_vk_lost() ? VK_ERROR_DEVICE_LOST : table->vkQueueWaitIdle(g_hvk.queue);
    hle_vk_queue_unlock();
    return hle_vk_check(result, "vkQueueWaitIdle (Slang)");
}

static void drop_target(const struct VolkDeviceTable *table)
{
    if (g_slang.view) table->vkDestroyImageView(g_hvk.dev, g_slang.view, NULL);
    if (g_slang.image) table->vkDestroyImage(g_hvk.dev, g_slang.image, NULL);
    if (g_slang.memory) table->vkFreeMemory(g_hvk.dev, g_slang.memory, NULL);
    g_slang.image = VK_NULL_HANDLE;
    g_slang.view = VK_NULL_HANDLE;
    g_slang.memory = VK_NULL_HANDLE;
    g_slang.drawn = false;
}

static bool open_chain(const struct VolkDeviceTable *table, const char *path, libra_vk_filter_chain_t *chain)
{
    libra_shader_preset_t preset = NULL;
    if (!reported(g_api.preset_create(path, &preset), "preset")) return false;
    VkCommandPool pool = VK_NULL_HANDLE;
    VkCommandBuffer cmd;
    VkFence fence = VK_NULL_HANDLE;
    bool success = false;
    const VkCommandPoolCreateInfo pool_info = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex = g_hvk.qfam,
        .flags = VK_COMMAND_POOL_CREATE_TRANSIENT_BIT,
    };
    if (table->vkCreateCommandPool(g_hvk.dev, &pool_info, NULL, &pool) != VK_SUCCESS) goto done;
    const VkCommandBufferAllocateInfo alloc = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = pool,
        .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1,
    };
    if (table->vkAllocateCommandBuffers(g_hvk.dev, &alloc, &cmd) != VK_SUCCESS) goto done;
    const VkCommandBufferBeginInfo begin = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
    };
    if (table->vkBeginCommandBuffer(cmd, &begin) != VK_SUCCESS) goto done;

    const libra_device_vk_t device = {
        .physical_device = g_hvk.phys, .instance = g_hvk.inst, .device = g_hvk.dev,
        .queue = g_hvk.queue, .entry = vkGetInstanceProcAddr,
    };
    /* Render passes also work when a Vulkan 1.1 driver exposes only the KHR
     * entry points for dynamic rendering. */
    const filter_chain_vk_opt_t options = {
        .version = LIBRASHADER_CURRENT_VERSION, .frames_in_flight = 3,
        .use_dynamic_rendering = false, .disable_cache = true,
    };
    if (!reported(g_api.create(&preset, device, cmd, &options, chain), "filter chain")) goto done;
    if (table->vkEndCommandBuffer(cmd) != VK_SUCCESS) goto done;
    const VkFenceCreateInfo fence_info = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
    if (table->vkCreateFence(g_hvk.dev, &fence_info, NULL, &fence) != VK_SUCCESS) goto done;
    const VkSubmitInfo submit = {
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &cmd,
    };
    hle_vk_queue_lock();
    VkResult result = hle_vk_lost() ? VK_ERROR_DEVICE_LOST : table->vkQueueSubmit(g_hvk.queue, 1, &submit, fence);
    hle_vk_queue_unlock();
    if (result == VK_SUCCESS) result = table->vkWaitForFences(g_hvk.dev, 1, &fence, VK_TRUE, UINT64_MAX);
    success = hle_vk_check(result, "Slang initialization");

done:
    if (fence) table->vkDestroyFence(g_hvk.dev, fence, NULL);
    if (pool) table->vkDestroyCommandPool(g_hvk.dev, pool, NULL);
    if (preset) reported(g_api.preset_free(&preset), "release preset");
    if (!success && *chain) reported(g_api.free_chain(chain), "release incomplete chain");
    return success;
}

bool hle_slang_prepare(const struct VolkDeviceTable *table)
{
    if (g_slang.applied == hle_slang_generation()) return g_slang.chain && !g_slang.failed;
    char path[PATH_MAX];
    pthread_mutex_lock(&g_request_lock);
    memcpy(path, g_request, sizeof(path));
    g_slang.applied = hle_slang_generation();
    pthread_mutex_unlock(&g_request_lock);
    libra_vk_filter_chain_t candidate = NULL;
    const bool failed = *path && (!hle_slang_available() || !open_chain(table, path, &candidate));
    if (g_slang.chain) {
        if (!wait_queue(table)) {
            if (candidate) reported(g_api.free_chain(&candidate), "release unused chain");
            set_status(SLANG_FAILED);
            return false;
        }
        drop_target(table);
        reported(g_api.free_chain(&g_slang.chain), "release previous chain");
    }
    g_slang.chain = candidate;
    g_slang.failed = failed;
    g_slang.frame_count = 0;
    if (failed) set_status(SLANG_FAILED);
    const char *name = strrchr(path, '/');
    if (candidate) hle_log("hakuX-slang", "filter chain initialized: %s", name ? name + 1 : path);
    return candidate != NULL;
}

static bool target(const struct VolkDeviceTable *table, uint32_t width, uint32_t height)
{
    if (g_slang.view && g_slang.width == width && g_slang.height == height) return true;
    if (!width || !height || width > g_hvk.props.limits.maxImageDimension2D ||
        height > g_hvk.props.limits.maxImageDimension2D || (uint64_t)width * height > 16777216) return false;
    if (g_slang.image) {
        if (!wait_queue(table)) return false;
        drop_target(table);
    }
    const VkImageCreateInfo image = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .imageType = VK_IMAGE_TYPE_2D,
        .format = VK_FORMAT_R8G8B8A8_UNORM, .extent = {width, height, 1}, .mipLevels = 1,
        .arrayLayers = 1, .samples = VK_SAMPLE_COUNT_1_BIT, .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
    };
    if (table->vkCreateImage(g_hvk.dev, &image, NULL, &g_slang.image) != VK_SUCCESS) return false;
    VkMemoryRequirements requirements;
    table->vkGetImageMemoryRequirements(g_hvk.dev, g_slang.image, &requirements);
    const int type = hle_vk_memtype(requirements.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, 0);
    const VkMemoryAllocateInfo memory = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = requirements.size,
        .memoryTypeIndex = (uint32_t)type,
    };
    const VkImageViewCreateInfo view = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = g_slang.image, .viewType = VK_IMAGE_VIEW_TYPE_2D,
        .format = image.format, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    if (type < 0 || table->vkAllocateMemory(g_hvk.dev, &memory, NULL, &g_slang.memory) != VK_SUCCESS ||
        table->vkBindImageMemory(g_hvk.dev, g_slang.image, g_slang.memory, 0) != VK_SUCCESS ||
        table->vkCreateImageView(g_hvk.dev, &view, NULL, &g_slang.view) != VK_SUCCESS) {
        drop_target(table);
        return false;
    }
    g_slang.width = width;
    g_slang.height = height;
    return true;
}

static void transition(const struct VolkDeviceTable *table, VkCommandBuffer cmd, bool output)
{
    const VkImageMemoryBarrier barrier = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .image = g_slang.image,
        .oldLayout = output ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL :
                     g_slang.drawn ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_UNDEFINED,
        .newLayout = output ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
        .srcAccessMask = output ? VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT : g_slang.drawn ? VK_ACCESS_SHADER_READ_BIT : 0,
        .dstAccessMask = output ? VK_ACCESS_SHADER_READ_BIT : VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
        .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    table->vkCmdPipelineBarrier(cmd,
        output ? VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT : VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
        output ? VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT : VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
        0, 0, NULL, 0, NULL, 1, &barrier);
}

VkImageView hle_slang_frame(const struct VolkDeviceTable *table, VkCommandBuffer cmd,
                            VkImage source, uint32_t source_w, uint32_t source_h,
                            uint32_t width, uint32_t height, uint64_t serial)
{
    if (!target(table, width, height)) goto fail;
    if (g_slang.drawn && g_slang.serial == serial) return g_slang.view;
    transition(table, cmd, false);
    const libra_image_vk_t input = {source, VK_FORMAT_R8G8B8A8_UNORM, source_w, source_h};
    const libra_image_vk_t output = {g_slang.image, VK_FORMAT_R8G8B8A8_UNORM, width, height};
    const frame_vk_opt_t options = {
        .version = LIBRASHADER_CURRENT_VERSION, .clear_history = !g_slang.drawn, .frame_direction = 1,
        .total_subframes = 1, .current_subframe = 1, .brightness_nits = 200.0f,
    };
    if (!reported(g_api.frame(&g_slang.chain, cmd, g_slang.frame_count, input, output, NULL, NULL, &options),
                  "frame")) goto fail;
    transition(table, cmd, true);
    if (!g_slang.drawn) {
        hle_log("hakuX-slang", "rendered %ux%u → %ux%u", source_w, source_h, width, height);
        if (hle_slang_status() != SLANG_FAILED) set_status(SLANG_ACTIVE);
    }
    g_slang.drawn = true;
    g_slang.serial = serial;
    g_slang.frame_count++;
    return g_slang.view;
fail:
    g_slang.failed = true;
    set_status(SLANG_FAILED);
    return VK_NULL_HANDLE;
}

#else
void hle_slang_set_preset(const char *path) {}
bool hle_slang_available(void) { return false; }
int hle_slang_status(void) { return 0; }
uint32_t hle_slang_generation(void) { return 0; }
bool hle_slang_prepare(const struct VolkDeviceTable *table) { return false; }
VkImageView hle_slang_frame(const struct VolkDeviceTable *table, VkCommandBuffer cmd,
                            VkImage source, uint32_t source_w, uint32_t source_h,
                            uint32_t width, uint32_t height, uint64_t serial) { return VK_NULL_HANDLE; }
#endif
