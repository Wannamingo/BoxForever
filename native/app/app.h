/*
 * hakuX native core, app front end (libhakuxcore.so): SDL3 window and input,
 * the core on its own thread, and the HLE GPU's frames presented (through
 * its Vulkan swapchain).
 * Independent of xemu: it talks to native/core and the HLE GPU's display only.
 */
#ifndef NATIVE_APP_APP_H
#define NATIVE_APP_APP_H

#include "native/core/nc.h"

struct ANativeWindow;

/* present.c — on the window's thread. */
bool nc_present_init(void);
#ifdef HAKUX_FRAME_GENERATION_QA
void nc_present_request_framegen(bool enabled);
#endif
void nc_present_set_fps_limit(unsigned fps);
/* Once per display refresh: the newest frame (or the last one) letterboxed
 * into win, waiting for the panel; false when nothing could be presented
 * (the HLE GPU not up yet, no window). */
bool nc_present_frame(struct ANativeWindow *win);
/* The picture's shape on screen: the frame's own, a fixed ratio, or the window's. */
typedef enum NcAspect {
    NC_ASPECT_AUTO, NC_ASPECT_4_3, NC_ASPECT_3_2, NC_ASPECT_16_10,
    NC_ASPECT_16_9, NC_ASPECT_21_9, NC_ASPECT_STRETCH, NC_ASPECT_20_9, NC_ASPECT_FILL,
} NcAspect;
NcAspect nc_aspect_parse(const char *name);
float nc_aspect_ratio(NcAspect mode); /* zero for modes without a fixed aspect */
void nc_present_set_aspect(NcAspect mode);
void nc_present_set_horplus(bool on);
unsigned nc_present_movie_rate(void);
void nc_present_set_movie(int mode); /* 0 original,1 4:3,2 16:9,3 source aspect */
bool nc_present_toggle_movie(void);  /* manual override for unrecognized/in-engine scenes */
/* The console is set to widescreen: auto shows a 4:3-sized frame as 16:9
 * (a widescreen title renders anamorphic into it). */
void nc_present_set_widescreen(bool on);
/* FXAA over each frame before it's scaled to the window. */
void nc_present_set_fxaa(bool on);
void nc_present_set_shader(int mode);
void nc_present_set_shader_controls(const int values[8]);
/* A frame smaller than its place in the window: scaled up bilinearly, or by
 * Snapdragon Game Super Resolution (a larger one is always averaged down). */
enum { NC_UPSCALE_BILINEAR, NC_UPSCALE_SGSR, NC_UPSCALE_FSR };   /* swapchain.h HLE_UPSCALE_*'s */
void nc_present_set_upscale(int mode);
/* User picture controls in percent; 100 preserves the existing output. On the window thread. */
void nc_present_set_picture(int brightness, int contrast, int saturation, int gamma, int sharpness);
/* Thread-safe pending output framing, applied on the presenter thread. Crop percentages per edge. */
void nc_present_set_loupe(bool enabled, int x, int y);
void nc_present_set_framing(int left, int right, int top, int bottom, int zoom, int shift_x, int shift_y);
void nc_audio_set_volume(int percent, bool muted);
/* Cumulative short device callbacks and missing stereo frames. */
void nc_audio_report_gaps(uint64_t *callbacks, uint64_t *frames);
/* Frames the title presented per second over the last half second, their
 * average interval, and the last one's (ms). */
void nc_present_stats(float *fps, float *avg_ms, float *last_ms);
/* A title frame has been on screen (any thread). */
bool nc_present_shown(void);

/* vklayer.c — debug.hakux.vkvalidation=1: the Khronos validation layer in
 * front of the custom driver, its vkGetInstanceProcAddr returned in place of
 * the driver's (drv_gipa as it is otherwise, or without the layer). */
void *nc_vk_layers(void *drv_gipa);
/* vkdriver.c — "<driver dir>|<library>|<hook library dir>": the custom
 * Vulkan driver (Turnip or MaliSX2) loaded through adrenotools and handed
 * to the HLE GPU. A failed/invalid selection reports a boot error; MaliSX2
 * additionally verifies the enumerated driver's identity. */
bool nc_vk_driver_load(const char *spec);
/* The kgsl priority the loaded driver's draw contexts got (1 the highest,
 * 15 the lowest), 0 when none was set (no custom driver, not Turnip, or the
 * system driver after a failed load: the kernel's default, 8). */
int nc_vk_driver_kgsl_priority(void);

/* vsync.c — the panel's vsyncs to the emulated display's vblank clock. */
void nc_vsync_start(void);

#endif
