/*
 * hakuX HLE GPU — the window's presenter (vk/swapchain.c): the front frame
 * drawn into an Android window through a Vulkan swapchain.
 */
#ifndef HW_XBOX_HLE_VK_SWAPCHAIN_H
#define HW_XBOX_HLE_VK_SWAPCHAIN_H

#include <stdbool.h>
#include <stdint.h>

struct ANativeWindow;

/* A frame smaller than its place in the window: scaled up bilinearly, or by
 * Snapdragon Game Super Resolution (a larger one is always averaged down). */
enum { HLE_UPSCALE_BILINEAR, HLE_UPSCALE_SGSR, HLE_UPSCALE_FSR };

/* Window thread only. Percentages: 100 is neutral/original SGSR strength; no extra pass. */
void hle_present_set_shader(int mode);
void hle_present_set_shader_controls(const int values[8]);
void hle_present_prepare_shader(void);
uint32_t hle_present_shader_generation(void);
int hle_present_shader_mode(void);
enum { HLE_SHADER_PENDING, HLE_SHADER_ACTIVE, HLE_SHADER_FALLBACK };
/* May be read by the Android UI. Reports the latest successful game presentation. */
int hle_present_shader_status(void);
/* Maps a point in the logical Android surface to the original source frame. */
bool hle_present_game_point(float x, float y, float *u, float *v);
void hle_present_set_picture(int brightness, int contrast, int saturation, int gamma, int sharpness);
void hle_present_set_framing(int left, int right, int top, int bottom, int zoom, int shift_x, int shift_y);

/* Retire a previously submitted frame before considering another one. */
typedef enum HlePresentFlush {
    HLE_PRESENT_READY,
    HLE_PRESENT_WAITING,
    HLE_PRESENT_FAILED
} HlePresentFlush;
HlePresentFlush hle_present_flush_pending(void);
uint64_t hle_presented_frames(uint64_t *interval_ns);
uint64_t hle_last_window_present_ns(void);

/* This refresh would put up what win already shows (the same front frame,
 * gamma ramp, window and swapchain, and key: the caller's placement and
 * filters, as at the last present that went through): the caller may skip
 * it, the panel keeping the image. A 30 fps title on a 120 Hz panel drew,
 * submitted and presented each frame four times. */
#ifdef HAKUX_FRAME_GENERATION_QA
#include "hw/xbox/hle/vk/frame_metrics.h"
bool hle_present_framegen_enable(bool enable, uint64_t slot_ns, HleFgState bypass);
#endif
bool hle_present_timing_available(void);
bool hle_present_unchanged(struct ANativeWindow *win, uint64_t key);
/* After an unchanged check, wake when the guest front moves or the deadline expires. */
bool hle_present_wait_for_front(uint64_t deadline_ns);

/* Each display refresh, on the window's thread, these three in order.
 * begin: an image of win's swapchain (made or remade as the window comes,
 * goes or changes size), waiting for one: the panel's pace. *w, *h: the
 * window's size. false: nothing to draw into (the HLE GPU not up yet, no
 * window): skip this refresh, no frame or end. */
bool hle_present_begin(struct ANativeWindow *win, uint32_t *w, uint32_t *h, bool *retry);
/* frame: the front frame, held until a newer one is taken; its size, false
 * when there is none yet. */
bool hle_present_frame(uint32_t *w, uint32_t *h, bool *horplus);
/* end: the frame drawn into the window's middle (sx, sy: its half size in
 * clip space, 1 the whole window), the rest black, through the display's
 * gamma ramp, and presented. fxaa: FXAA over each new frame first; average:
 * false samples a frame larger than its place bilinearly too (comparisons).
 * key: what hle_present_unchanged compares next. desired_ns: earliest
 * display time in CLOCK_MONOTONIC, or zero to let FIFO choose. */
void hle_present_end(float sx, float sy, bool fxaa, int upscale, bool average, uint64_t key,
                     bool loupe, float pan_x, float pan_y, uint64_t desired_ns);

#endif
