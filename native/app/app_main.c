/*
 * hakuX native core, app front end — SDL_main for NativeCoreActivity.
 *
 *   argv[1]  the disc image: a path, or "fd:<n>" for a descriptor the activity opened
 *   argv[2]  the hard disk folder (Partition0-5 and the raw sector files)
 *   argv[3+] options: the core's (native/core/options.h: "uncap",
 *            "loadstate=", "scale=", "video=", "asyncpipe=", "mods=", ...),
 *            and the window's: "aspect=auto|4:3|3:2|16:10|16:9|21:9|stretch" the picture's
 *            shape, "fxaa=0|1" FXAA over each frame and
 *            "upscale=bilinear|sgsr" how a frame smaller than its place on
 *            screen is scaled up; "padinput=sdl" the legacy input (the first
 *            SDL gamepad as player 1); "vkdriver=" the custom Vulkan driver
 *            (vkdriver.c)
 *
 * The core boots and runs on its own thread (FEX keeps per-thread state, so
 * boot and run share it). This thread owns the window: it hands the
 * controllers' states (the activity's, by player; the on-screen controls
 * added to player 1) to the core, and presents the HLE GPU's frames once
 * per display refresh.
 */
#include "native/app/app.h"
#include "native/dev/dev.h"
#include "native/app/emulation_speed.h"
#include "native/core/cheats.h"
#include "native/core/xcheat.h"
#include "native/core/core.h"
#include "native/core/irq.h"
#include "native/core/mods.h"
#include "native/core/options.h"
#include "native/core/movie.h"
#include "native/dev/usb.h"
#include "native/kernel/kernel.h"
#include "native/net/net.h"
#include "native/state/save.h"
#include "native/hle/hle_native.h"

#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <signal.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include "hw/xbox/hle/prop.h"
#include "hw/xbox/hle/front/fe.h"
#include <sys/syscall.h>
#include <unistd.h>
#include <sys/resource.h>
#include <time.h>
#include "hw/xbox/hle/vk/display.h"
#include "hw/xbox/hle/vk/frame_metrics.h"
#include "hw/xbox/hle/hitch.h"
#include "hw/xbox/hle/util/thread.h"
#include "hw/xbox/hle/vk/slang.h"
#include "hw/xbox/hle/vk/back.h"
#include "hw/xbox/hle/vk/swapchain.h"
#include "hw/xbox/hle/vk/render_scale.h"

#define EXPORT __attribute__((visibility("default")))

static NcCore g_core;
static int g_disc_fd = -1;
static SDL_AtomicInt g_core_state; /* 0 booting, 1 running, -1 failed */
static SDL_AtomicInt g_compatibility_ready;

static double process_cpu_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1e6;
}
static double g_measure_cpu;

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetPostShaderControls(JNIEnv *env,jclass cls,jintArray input)
{
    if(!input || (*env)->GetArrayLength(env,input)!=8)return;
    jint values[8];(*env)->GetIntArrayRegion(env,input,0,8,values);
    if(!(*env)->ExceptionCheck(env))nc_present_set_shader_controls(values);
}
EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetPostShader(JNIEnv *env,jclass cls,jint mode)
{ nc_present_set_shader(mode); }

EXPORT JNIEXPORT jint JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativePostShaderStatus(JNIEnv *env, jclass cls)
{ return hle_present_shader_status(); }

EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSlangAvailable(JNIEnv *env, jclass cls)
{ return hle_slang_available() ? JNI_TRUE : JNI_FALSE; }

EXPORT JNIEXPORT jint JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSlangStatus(JNIEnv *env, jclass cls)
{ return hle_slang_status(); }

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetSlangPreset(
    JNIEnv *env, jclass cls, jstring file)
{
    const char *path = file ? (*env)->GetStringUTFChars(env, file, NULL) : NULL;
    if (!file || path) hle_slang_set_preset(path);
    if (path) (*env)->ReleaseStringUTFChars(env, file, path);
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetMoviePolicy(JNIEnv *env,jclass cls,jint mode)
{ nc_present_set_movie(mode); }
EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeToggleMovie(JNIEnv *env,jclass cls)
{ return nc_present_toggle_movie()?JNI_TRUE:JNI_FALSE; }
EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetDynamicResolution(JNIEnv *env,jclass cls,jint min,jint max,jint target)
{ hle_back_set_dynamic(min>0?min:0,max>0?max:1,target);nc_movie_enable(hle_back_movie_tracking_on()); }

EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeRendererCapabilities(JNIEnv *env, jclass cls)
{
    char json[256];
    return hle_back_capabilities(json, sizeof(json)) ? (*env)->NewStringUTF(env, json) : NULL;
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeMeasureStart(JNIEnv *env, jclass cls)
{
    g_measure_cpu = process_cpu_ms();
    hle_back_measure_start();
    hle_disp_measure_start();
}

EXPORT JNIEXPORT jdoubleArray JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeMeasureEnd(JNIEnv *env, jclass cls)
{
    double v[10] = {0};
    hle_disp_measure_end(v);
    v[6] = process_cpu_ms() - g_measure_cpu;
    struct rusage usage = {0};
    getrusage(RUSAGE_SELF, &usage);
    v[7] = usage.ru_maxrss / 1024.0; /* Linux/Android: KiB; whole fresh process's peak */
    uint64_t buffers;
    hle_back_measure_end(&v[8], &buffers);
    v[9] = (double)buffers;
    jdoubleArray a = (*env)->NewDoubleArray(env, 10);
    if (a) (*env)->SetDoubleArrayRegion(env, a, 0, 10, v);
    return a;
}

/* The on-screen controller's state (NativeCoreActivity.nativeSetOverlayPad). */
static pthread_mutex_t g_overlay_lock = PTHREAD_MUTEX_INITIALIZER;
static NcPadState g_overlay;

/* The physical controllers' states, by player (NativeCoreActivity's
 * controller router: each device's events through its mapping); the
 * overlay adds to player 1's. "padinput=sdl" (the app's legacy input) reads
 * the first SDL gamepad into player 1 instead, as before the router. */
static NcPadState g_phys[4];
static bool g_sdl_pads;

/* The overlay o over the controller state s: buttons and analog buttons
 * either, each stick the one pushed furthest. */
static void merge_pad(NcPadState *s, const NcPadState *o)
{
    s->buttons |= o->buttons;
    for (unsigned i = 0; i < 8; i++) {
        if (o->analog[i] > s->analog[i]) {
            s->analog[i] = o->analog[i];
        }
    }
    if (abs(o->lx) + abs(o->ly) > abs(s->lx) + abs(s->ly)) {
        s->lx = o->lx;
        s->ly = o->ly;
    }
    if (abs(o->rx) + abs(o->ry) > abs(s->rx) + abs(s->ry)) {
        s->rx = o->rx;
        s->ry = o->ry;
    }
}

/* Router input goes to the pad as it comes, not at the SDL loop's next pass
 * (a refresh later). Under g_overlay_lock: two setters publish in the order
 * they stored. */
#ifdef BF_TINYASR
#include "native/app/speech_jni.h"
#endif
extern void hle_pb_input_mode(unsigned mode);
extern void hle_pb_input_arrived(void);
extern void nc_audio_effects(int gain, int low, int mid, int high, int flags);

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetPlayControls(
    JNIEnv *env, jclass cls, jint gain, jint low, jint mid, jint high, jint flags, jint latency)
{
    nc_audio_effects(gain, low, mid, high, flags);
    hle_pb_input_mode((unsigned)latency);
}

static void publish_pad(unsigned player)
{
    NcPadState s = g_phys[player];
    if (player == 0) {
        merge_pad(&s, &g_overlay);
    }
    nc_pad_set(player, &s);
    if (!player) hle_pb_input_arrived();
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetOverlayPad(
    JNIEnv *env, jclass cls, jint buttons, jint analog_mask, jfloat lx, jfloat ly, jfloat rx, jfloat ry,
    jfloat lt, jfloat rt)
{
    NcPadState s = {0};
    s.buttons = (uint16_t)buttons;
    for (unsigned i = 0; i < 6; i++) {
        s.analog[i] = analog_mask & (1 << i) ? 0xFF : 0;
    }
    s.analog[6] = (uint8_t)(lt * 255.0f);
    s.analog[7] = (uint8_t)(rt * 255.0f);
    s.lx = (int16_t)(lx * 32767.0f);
    s.ly = (int16_t)(-ly * 32767.0f); /* screen down is stick down */
    s.rx = (int16_t)(rx * 32767.0f);
    s.ry = (int16_t)(-ry * 32767.0f);
    pthread_mutex_lock(&g_overlay_lock);
    g_overlay = s;
    if (!g_sdl_pads) {
        publish_pad(0);
    }
    pthread_mutex_unlock(&g_overlay_lock);
}

/* The players with a controller (bit n: player n + 1): plugged in and pulled
 * out as the activity's controllers come and go (native/dev/ohci.c). */
EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetPads(JNIEnv *env, jclass cls,
                                                                                       jint mask)
{
    nc_dev_ohci_set_pads((unsigned)mask & 0xF);
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetPad(
    JNIEnv *env, jclass cls, jint player, jint buttons, jlong analog, jint lx, jint ly, jint rx, jint ry)
{
    if (player < 0 || player >= 4) {
        return;
    }
    NcPadState s = {0};
    s.buttons = (uint16_t)buttons;
    for (unsigned i = 0; i < 8; i++) {
        s.analog[i] = (uint8_t)((uint64_t)analog >> (8 * i));
    }
    s.lx = (int16_t)lx;
    s.ly = (int16_t)ly;
    s.rx = (int16_t)rx;
    s.ry = (int16_t)ry;
    pthread_mutex_lock(&g_overlay_lock);
    g_phys[player] = s;
    if (!g_sdl_pads) {
        publish_pad((unsigned)player);
    }
    pthread_mutex_unlock(&g_overlay_lock);
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeLightGun(
    JNIEnv *env, jclass cls, jint command, jfloat x, jfloat y)
{
    float u = 0.5f, v = 0.5f;
    const bool visible = command == GUN_AIM && x >= 0.0f && x <= 1.0f &&
        y >= 0.0f && y <= 1.0f && hle_present_game_point(x, y, &u, &v);
    nc_light_gun_input(command, visible, (int)((2.0f * u - 1.0f) * 32767.0f),
                       (int)((1.0f - 2.0f * v) * 32767.0f));
}

/* native/dev/apu/out.c: the output stream paused with the emulation */
void nc_audio_set_paused(bool on);
void nc_audio_replay_enable(bool enabled);
int64_t nc_audio_replay_read(void *dst, int64_t capacity);

EXPORT JNIEXPORT jlong JNICALL Java_com_rfandango_haku_1x_GameVideoReplay_nativeWindowTimestamp(
    JNIEnv *env, jobject receiver)
{
    return (jlong)hle_last_window_present_ns();
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_GameVideoReplay_nativeAudioEnabled(
    JNIEnv *env, jobject receiver, jboolean enabled)
{
    nc_audio_replay_enable(enabled != JNI_FALSE);
}

EXPORT JNIEXPORT jlong JNICALL Java_com_rfandango_haku_1x_GameVideoReplay_nativeReadAudio(
    JNIEnv *env, jobject receiver, jobject buffer)
{
    return nc_audio_replay_read((*env)->GetDirectBufferAddress(env, buffer),
                                (*env)->GetDirectBufferCapacity(env, buffer));
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetOutputVolume(JNIEnv *env,
                                                                                  jclass cls, jint volume, jboolean muted)
{
    nc_audio_set_volume(volume, muted != JNI_FALSE);
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetFraming(JNIEnv *env,
                                                                                       jclass cls, jintArray values)
{
    if (!values || (*env)->GetArrayLength(env, values) != 7) return;
    jint v[7];
    (*env)->GetIntArrayRegion(env, values, 0, 7, v);
    if ((*env)->ExceptionCheck(env)) return;
    nc_present_set_framing(v[0], v[1], v[2], v[3], v[4], v[5], v[6]);
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetPicture(
    JNIEnv *env, jclass cls, jintArray values)
{
    if (!values || (*env)->GetArrayLength(env, values) != 5) return;
    jint v[5];
    (*env)->GetIntArrayRegion(env, values, 0, 5, v);
    if (!(*env)->ExceptionCheck(env)) nc_present_set_picture(v[0], v[1], v[2], v[3], v[4]);
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetLoupe(
    JNIEnv *env, jclass cls, jboolean enabled, jint x, jint y)
{
    nc_present_set_loupe(enabled != JNI_FALSE, x, y);
}

/* NativeCoreActivity: the emulation pauses while the activity is paused (the
 * device suspends, another app in front) or its menu is open, and resumes
 * where it stopped, its sound output with it. */
#ifdef HAKUX_FRAME_GENERATION_QA
EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetFrameGeneration(
    JNIEnv *env, jclass cls, jboolean enabled)
{
    (void)env; (void)cls;
    nc_present_request_framegen(enabled != JNI_FALSE);
}
#endif

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetPaused(JNIEnv *env,
                                                                                         jclass cls, jboolean on)
{
    nc_kernel_set_paused(&g_core.kernel, on != JNI_FALSE);
    nc_audio_set_paused(on != JNI_FALSE);
    hle_disp_report_pause(on != JNI_FALSE);
    hle_frames_pause(on != JNI_FALSE, hle_now_ns());
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetGameSpeed(
    JNIEnv *env, jclass cls, jint percent)
{
    nc_ke_request_speed((unsigned)percent);
}

EXPORT JNIEXPORT jlongArray JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetProblemStats(
    JNIEnv *env, jclass cls, jlong count, jlong p95, jlong p99)
{
    uint64_t callbacks, samples;
    nc_audio_report_gaps(&callbacks, &samples);
    jlong fields[] = { count, p95, p99,
                       (jlong)callbacks, (jlong)samples };
    jlongArray result = (*env)->NewLongArray(env, 5);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, 5, fields);
    return result;
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetFrameDiagnostics(
    JNIEnv *env, jclass cls, jboolean enabled)
{
    hle_hitch_capture(enabled != JNI_FALSE);
}

/* Version, bucket duration, bucket count, event count, three series, then event triples. */
EXPORT JNIEXPORT jintArray JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetFrameDiagnostics(
    JNIEnv *env, jclass cls)
{
    HleFrameGraph graph;
    hle_frames_graph(hle_now_ns(), &graph);
    HleHitchEvent events[HLE_DIAG_EVENTS];
    const uint64_t end_us = graph.end_ns / 1000;
    const unsigned count = hle_hitch_events(graph.first_ns / 1000, end_us, events);
#ifdef HAKUX_FRAME_GENERATION_QA
    const HleFgWindow fg = hle_frames_fg_window(graph.end_ns);
    enum { SCHEMA = 2, FG_FIELDS = 13 };
#else
    enum { SCHEMA = 1, FG_FIELDS = 0 };
#endif
    jint fields[4 + HLE_FRAMES_SERIES * HLE_FRAME_GRAPH_BUCKETS + 3 * HLE_DIAG_EVENTS + FG_FIELDS] = {
        SCHEMA, HLE_FRAME_GRAPH_BUCKET_US, HLE_FRAME_GRAPH_BUCKETS, (jint)count,
    };
    jsize i = 4;
    for (unsigned s = 0; s < HLE_FRAMES_SERIES; s++) {
        for (unsigned b = 0; b < HLE_FRAME_GRAPH_BUCKETS; b++) fields[i++] = (jint)graph.peak_us[s][b];
    }
    for (unsigned e = 0; e < count; e++) {
        fields[i++] = (jint)(end_us - events[e].end_us);
        fields[i++] = (jint)events[e].duration_us;
        fields[i++] = (jint)events[e].cause;
    }
#ifdef HAKUX_FRAME_GENERATION_QA
    fields[i++] = (jint)fg.state;
    fields[i++] = fg.timing_supported;
    fields[i++] = (jint)fg.guest_queued;
    fields[i++] = (jint)fg.guest_shown;
    for (unsigned k = 0; k < HLE_FG_KINDS; k++) fields[i++] = (jint)fg.queued[k];
    for (unsigned k = 0; k < HLE_FG_KINDS; k++) fields[i++] = (jint)fg.shown[k];
    fields[i++] = (jint)fg.gpu_samples;
    fields[i++] = (jint)fg.gpu_mean_us;
    fields[i++] = (jint)fg.gpu_max_us;
#endif
    jintArray result = (*env)->NewIntArray(env, i);
    if (result) (*env)->SetIntArrayRegion(env, result, 0, i, fields);
    return result;
}

/* v2 appends 1% lows after the v1 series to keep their offsets stable. */
EXPORT JNIEXPORT jlongArray JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetPresentationStats(
    JNIEnv *env, jclass cls, jboolean for_report, jboolean rates_only)
{
    const uint64_t now = hle_now_ns();
    const HleFrameSnapshot s = for_report ? hle_frames_report_snapshot(now) : rates_only ? hle_frames_rates(now) : hle_frames_snapshot(now);
    jlong values[22 + 9 * HLE_FRAMES_SERIES] = {
        2, (jlong)(s.sampled_ns / 1000), (jlong)s.producer, (jlong)s.guest, (jlong)s.queued,
        (jlong)s.accepted, (jlong)s.displayed, (jlong)s.repeated, (jlong)s.shader, (jlong)s.no_front,
        (jlong)s.fallback, (jlong)s.planned, (jlong)s.coalesced,
        (jlong)s.failures[HLE_FRAME_ACQUIRE], (jlong)s.failures[HLE_FRAME_SUBMIT], (jlong)s.failures[HLE_FRAME_PRESENT],
        (jlong)s.failed_frames[HLE_FRAME_ACQUIRE], (jlong)s.failed_frames[HLE_FRAME_SUBMIT],
        (jlong)s.failed_frames[HLE_FRAME_PRESENT], (jlong)s.compositor_loss, (jlong)s.untimed, (jlong)s.overflow,
    };
    for (unsigned i = 0; i < HLE_FRAMES_SERIES; i++) {
        const HleFrameIntervals *f = &s.series[i];
        jlong *v = values + 22 + i * 8;
        v[0] = f->valid;
        v[1] = (jlong)f->count;
        v[2] = (jlong)f->p95_us;
        v[3] = (jlong)f->p99_us;
        v[4] = (jlong)f->max_us;
        v[5] = (jlong)f->long_gaps;
        v[6] = (jlong)f->age_us;
        v[7] = (jlong)f->fps_milli;
        values[22 + 8 * HLE_FRAMES_SERIES + i] = f->low_milli;
    }
    const jsize length = sizeof(values) / sizeof(*values);
    jlongArray result = (*env)->NewLongArray(env, length);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, length, values);
    return result;
}

/* Savestates (native/state): the running game saved to path, on the
 * caller's thread (not the UI's: a frame and the write). Null: saved; else
 * why not. */
static jstring save_game_state(JNIEnv *env, jstring jpath, bool temporary)
{
    if (SDL_GetAtomicInt(&g_core_state) != 1) {
        return (*env)->NewStringUTF(env, "the game isn't running");
    }
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    if (!path) {
        return NULL;  /* JNI has raised an exception */
    }
    const char *err = temporary ? nc_state_save_rewind(path) : nc_state_save(path);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return err ? (*env)->NewStringUTF(env, err) : NULL;
}

EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSaveState(
    JNIEnv *env, jclass cls, jstring jpath)
{
    return save_game_state(env, jpath, false);
}

EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSaveRewindState(
    JNIEnv *env, jclass cls, jstring jpath)
{
    return save_game_state(env, jpath, true);
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetRewindAudioBuffer(
    JNIEnv *env, jclass cls, jboolean enabled)
{
    nc_audio_set_rewind_buffer(enabled != JNI_FALSE);
}

EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeRewindAudioReady(
    JNIEnv *env, jclass cls)
{
    return nc_audio_rewind_ready() ? JNI_TRUE : JNI_FALSE;
}

/* debug: a new value of debug.hakux.state ("save:<slot>", "load:<slot>")
 * for the activity to act on as its menu would (scripted savestate runs);
 * the value found at the first call, "none" and "" do nothing. Null: none. */
EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeTakeStateRequest(JNIEnv *env,
                                                                                                jclass cls)
{
    static char last[PROP_VALUE_MAX];
    static bool primed;
    char v[PROP_VALUE_MAX] = "";
    hle_prop_get("debug.hakux.state", v);
    if (!primed || !strcmp(v, last)) {
        primed = true;
        snprintf(last, sizeof(last), "%s", v);
        return NULL;
    }
    snprintf(last, sizeof(last), "%s", v);
    if (!v[0] || !strcmp(v, "none")) {
        return NULL;
    }
    nc_log("hakuX-app", "debug.hakux.state: %s", v);
    return (*env)->NewStringUTF(env, v);
}

/* hw/xbox/hle/pb/pbmode.h: the title runs in push-buffer mode */
bool hle_pb_active(void);

/* Savestates work for the running game: push-buffer mode only. */
EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeStatesAvailable(JNIEnv *env,
                                                                                                jclass cls)
{
    return SDL_GetAtomicInt(&g_core_state) == 1 && hle_pb_active();
}

/* Whether this core can load the state at path into the running game:
 * null, or why not (another game, another disc, a section this core can't
 * read: the state's own core named). */
EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeStateCheck(JNIEnv *env,
                                                                                          jclass cls, jstring jpath)
{
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    const char *err = nc_state_compat(path);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return err ? (*env)->NewStringUTF(env, err) : NULL;
}

EXPORT JNIEXPORT jstring JNICALL
Java_com_rfandango_haku_1x_NativeCoreActivity_nativeStateCheckForRam(JNIEnv *env, jclass cls,
                                                                    jstring jpath, jint ram_mb)
{
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    if (!path) return NULL; /* pending JVM exception */
    const char *err = nc_state_compat_for_ram(path, (unsigned)ram_mb);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return err ? (*env)->NewStringUTF(env, err) : NULL;
}

/* Trainer text comes from old Xbox files and may not be UTF-8. */
static jstring trainer_string(JNIEnv *env, const char *text)
{
    jchar value[88];
    size_t i = 0;
    while (i < sizeof(value) / sizeof(value[0]) && text[i]) {
        value[i] = (uint8_t)text[i];
        i++;
    }
    return (*env)->NewString(env, value, (jsize)i);
}

EXPORT JNIEXPORT jobjectArray JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeTrainerInfo(
    JNIEnv *env, jclass cls, jstring file)
{
    if (!file) return NULL;
    const char *path = (*env)->GetStringUTFChars(env, file, NULL);
    if (!path) return NULL;
    NcXCheat trainer;
    const bool loaded = nc_xcheat_load(path, &trainer);
    (*env)->ReleaseStringUTFChars(env, file, path);
    if (!loaded) return NULL;
    jclass string = (*env)->FindClass(env, "java/lang/String");
    jobjectArray result = string ? (*env)->NewObjectArray(env, trainer.nopts + 3, string, NULL) : NULL;
    char ids[27];
    snprintf(ids, sizeof(ids), "%08x,%08x,%08x", trainer.title_ids[0], trainer.title_ids[1], trainer.title_ids[2]);
    for (int i = 0; result && i < trainer.nopts + 3; i++) {
        const char *text = i == 0 ? trainer.name : i == 1 ? trainer.credits : i == 2 ? ids : trainer.labels[i - 3];
        jstring item = trainer_string(env, text);
        if (!item) break;
        (*env)->SetObjectArrayElement(env, result, i, item);
        (*env)->DeleteLocalRef(env, item);
        if ((*env)->ExceptionCheck(env)) break;
    }
    nc_xcheat_free(&trainer);
    return result;
}

/* A cheat of the run's manifest (its index there) turned on or off: from the
 * next vblank (native/core/cheats.h). */
EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeSetCheat(JNIEnv *env, jclass cls,
                                                                                        jint index, jboolean on)
{
    nc_cheat_set(index, on);
}

EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_data_CheatRuleValidator_validateInstruction(
    JNIEnv *env, jclass cls, jstring text, jint nesting)
{
    const char *line = (*env)->GetStringUTFChars(env, text, NULL);
    if (!line) {
        return NULL;
    }
    unsigned depth = nesting;
    char error[96];
    bool valid = nc_cheat_validate_line(line, &depth, error, sizeof(error));
    (*env)->ReleaseStringUTFChars(env, text, line);
    return valid ? NULL : (*env)->NewStringUTF(env, error);
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeTriggerCheat(
    JNIEnv *env, jclass cls, jint index)
{
    nc_cheat_trigger(index);
}

/* The rumble the title last sent to that player: left << 16 | right. */
EXPORT JNIEXPORT jint JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetRumble(JNIEnv *env,
                                                                                         jclass cls, jint player)
{
    uint16_t l = 0, r = 0;
    if (player >= 0 && player < 4) {
        nc_pad_rumble((unsigned)player, &l, &r);
    }
    return (jint)((uint32_t)l << 16 | r);
}

/* SIGSEGV/SIGBUS: the core's own faults first (MMIO, dirty tracking, the
 * call-ret stack, a title's pager), anything else to whoever handled them
 * before (ART's handlers, then the crash reporter).
 *
 * The handler goes to the kernel directly (rt_sigaction), in front of ART's
 * signal chain, which would take every guest device-register access first
 * and add two sigprocmask calls to each (a tenth of the guest thread with
 * DirectSound at work). Faults that aren't the core's go to the handler the
 * kernel had, ART's chain, as the kernel would have called it. */
struct k_sigaction {
    void (*handler)(int, siginfo_t *, void *);
    unsigned long flags;
    void (*restorer)(void);
    uint64_t mask;
};
static struct k_sigaction g_old_segv, g_old_bus;

static void on_fault(int sig, siginfo_t *info, void *ctx)
{
    if (nc_core_fault(&g_core, sig, info, ctx)) {
        return;
    }
    struct k_sigaction *old = sig == SIGBUS ? &g_old_bus : &g_old_segv;
    void (*h)(int, siginfo_t *, void *) = old->handler;
    if (h == (void *)SIG_DFL || h == (void *)SIG_IGN) {
        struct k_sigaction dfl = {0};
        syscall(__NR_rt_sigaction, sig, &dfl, NULL, sizeof(uint64_t)); /* the fault repeats: default action */
        return;
    }
    if (old->flags & SA_SIGINFO) {
        h(sig, info, ctx);
    } else {
        ((void (*)(int))(void *)h)(sig);
    }
}

static void install_fault_handler(void)
{
    struct k_sigaction sa = {0};
    sa.handler = on_fault;
    sa.flags = SA_SIGINFO | SA_ONSTACK;
    syscall(__NR_rt_sigaction, SIGSEGV, &sa, &g_old_segv, sizeof(uint64_t));
    syscall(__NR_rt_sigaction, SIGBUS, &sa, &g_old_bus, sizeof(uint64_t));
}

/* A title frame has been on screen: the relaunch's held frame can go (NativeCoreActivity). */
EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetFrameShown(JNIEnv *env,
                                                                                                jclass cls)
{
    return nc_present_shown() ? JNI_TRUE : JNI_FALSE;
}

EXPORT JNIEXPORT jint JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeMovieMilliFps(JNIEnv *env, jclass cls, jfloat change_hz)
{
    if (change_hz >= 45 && change_hz <= 180)
        nc_dev_nv2a_display_changed((uint64_t)(1000000000.0 / change_hz + 0.5));
    return (jint)nc_present_movie_rate();
}

/* FPS, pacing, push-buffer mode; appended virtual-clock percent and status.
 * The first four fields retain their original meanings for older clients. */
EXPORT JNIEXPORT jfloatArray JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetFrameStats(JNIEnv *env,
                                                                                                    jclass cls)
{
    static pthread_mutex_t speed_lock = PTHREAD_MUTEX_INITIALIZER;
    static NcSpeedMeter speed;
    float v[6];
    nc_present_stats(&v[0], &v[1], &v[2]);
    v[3] = nc_hle_pb_active() ? 1.0f : 0.0f;
    pthread_mutex_lock(&speed_lock);
    const bool running = SDL_GetAtomicInt(&g_core_state) == 1;
    const bool paused = nc_paused();
    uint64_t host = 0, guest = 0;
    uint32_t epoch = 0;
    if (running) nc_ke_clock_snapshot(&host, &guest, &epoch);
    const NcSpeedReading reading = nc_speed_sample(&speed, host, guest, epoch, running, paused);
    pthread_mutex_unlock(&speed_lock);
    v[4] = reading.percent;
    v[5] = (float)reading.status;
    jfloatArray a = (*env)->NewFloatArray(env, 6);
    if (a) {
        (*env)->SetFloatArrayRegion(env, a, 0, 6, v);
    }
    return a;
}

/* NativeCoreActivity: why the game can't run here (the GPU driver lacks
 * what the HLE GPU needs), or null. */
const char *nc_hle_fatal(void);

EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetFatal(JNIEnv *env,
                                                                                         jclass cls)
{
    const char *why = nc_hle_fatal();
    return why ? (*env)->NewStringUTF(env, why) : NULL;
}

/* Whose fault that is: 1 the GPU driver's, 2 the game's (the HLE GPU does
 * not support it), 3 a savestate's, 4 the GPU driver lost the device while
 * the game ran, 0 none (native/hle/hle_native.h NC_FATAL_*). */
int nc_hle_fatal_kind(void);

EXPORT JNIEXPORT jint JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetFatalKind(JNIEnv *env,
                                                                                          jclass cls)
{
    return nc_hle_fatal_kind();
}

/* The HLE GPU's stutter and hang monitor for the overlay, under the FPS line
 * (as the xemu-based app shows it): counts, the ongoing or last hang, the
 * last stutter; "" with nothing to show. */
EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetHleHitches(JNIEnv *env,
                                                                                              jclass cls)
{
    char buf[512] = "";
    if (!hle_hitch_overlay(buf, sizeof(buf))) {
        buf[0] = 0;
    }
    return (*env)->NewStringUTF(env, buf);
}

/* The window's overlays and the game's GPU work (NativeCoreActivity's
 * OverlayPacer): how long the GPU has been on the game's work without
 * running out of it, in ms (0: it's out now), and a moment of idle GPU for a
 * frame of the window waiting on the GPU queue below the game's. Only where
 * the game's queue is above the window's (the driver's kgsl contexts raised
 * above the default 8: Turnip, vkdriver.c); elsewhere the window's frames
 * take turns with the game's, never busy, never a gap. */
int64_t hle_tl_busy_ns(void);
void hle_tl_gap(void);

static bool above_window(void)
{
    const int prio = nc_vk_driver_kgsl_priority();
    return prio > 0 && prio < 8;
}

EXPORT JNIEXPORT jint JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGpuBusyMs(JNIEnv *env, jclass cls)
{
    if (!above_window()) {
        return 0;
    }
    const int64_t ms = hle_tl_busy_ns() / 1000000;
    return (jint)(ms > INT32_MAX ? INT32_MAX : ms);
}

EXPORT JNIEXPORT void JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGpuGap(JNIEnv *env, jclass cls)
{
    if (above_window()) {
        hle_tl_gap();
    }
}

/* The start screen's "Building shaders n / N" line: the pipeline prebuild's
 * progress, {built, to build} ({0, 0} when none runs). */
EXPORT JNIEXPORT jintArray JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetShaderBuild(JNIEnv *env,
                                                                                                jclass cls)
{
    uint32_t done, total;
    nc_hle_pipeline_progress(&done, &total);
    jint v[2] = { (jint)done, (jint)total };
    jintArray a = (*env)->NewIntArray(env, 2);
    if (a) {
        (*env)->SetIntArrayRegion(env, a, 0, 2, v);
    }
    return a;
}

/* NativeCoreActivity: the core stopped for a quick reboot into another XBE
 * (XLaunchNewImage); the activity starts it again with "relaunch". */
EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetRelaunch(JNIEnv *env,
                                                                                            jclass cls)
{
    return SDL_GetAtomicInt(&g_core_state) == -1 && g_core.kernel.relaunch;
}

/* NativeCoreActivity: a console on the network with this one's identity (the
 * hard disk copied from device to device), its address; once each, null when
 * no new one (native/net/net.h nc_net_take_twin). */
EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeTakeTwinConsole(JNIEnv *env,
                                                                                               jclass cls)
{
    char addr[64];
    return nc_net_take_twin(addr, sizeof(addr)) ? (*env)->NewStringUTF(env, addr) : NULL;
}

/* NativeCoreActivity: the core stopped as the title left (to the dashboard, a
 * reboot, a shutdown); the activity closes the game. */
EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeGetQuit(JNIEnv *env,
                                                                                        jclass cls)
{
    return SDL_GetAtomicInt(&g_core_state) == -1 && g_core.kernel.quit;
}

EXPORT JNIEXPORT jstring JNICALL Java_com_rfandango_haku_1x_NativeCoreActivity_nativeCompatibilityStatus(
    JNIEnv *env, jclass cls)
{
    if (!SDL_GetAtomicInt(&g_compatibility_ready)) {
        return NULL;
    }
    char status[32];
    snprintf(status, sizeof(status), "%u %s", g_core.vm.ram_size >> 20,
             nc_read_profile_name(g_core.read_timing_profile));
    return (*env)->NewStringUTF(env, status);
}

static void *core_thread(void *arg)
{
    if (!nc_core_boot(&g_core, g_disc_fd, arg)) {
        nc_log("hakuX-app", "core: boot failed");
        if (!nc_hle_fatal()) {
            nc_hle_set_fatal(NC_FATAL_BOOT, "The game stopped while starting.");
        }
        SDL_SetAtomicInt(&g_core_state, -1);
        return NULL;
    }
    SDL_SetAtomicInt(&g_compatibility_ready, 1);
    SDL_SetAtomicInt(&g_core_state, 1);
    nc_core_run(&g_core);
    nc_log("hakuX-app", "core: stopped");
    SDL_SetAtomicInt(&g_core_state, -1);
    return NULL;
}

static int16_t clamp16(int v)
{
    return (int16_t)(v > 32767 ? 32767 : v < -32767 ? -32767 : v);
}

/* The Duke from a modern gamepad: face buttons and black/white (the shoulder
 * buttons) are analog on the Xbox, fully pressed here; stick Y points up. */
static void read_gamepad(SDL_Gamepad *p, NcPadState *s)
{
    static const SDL_GamepadButton k_analog[6] = {
        SDL_GAMEPAD_BUTTON_SOUTH, SDL_GAMEPAD_BUTTON_EAST, SDL_GAMEPAD_BUTTON_WEST,
        SDL_GAMEPAD_BUTTON_NORTH, SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER, SDL_GAMEPAD_BUTTON_LEFT_SHOULDER,
    };
    static const struct {
        SDL_GamepadButton b;
        uint16_t bit;
    } k_digital[] = {
        {SDL_GAMEPAD_BUTTON_DPAD_UP, NC_PAD_DPAD_UP},     {SDL_GAMEPAD_BUTTON_DPAD_DOWN, NC_PAD_DPAD_DOWN},
        {SDL_GAMEPAD_BUTTON_DPAD_LEFT, NC_PAD_DPAD_LEFT}, {SDL_GAMEPAD_BUTTON_DPAD_RIGHT, NC_PAD_DPAD_RIGHT},
        {SDL_GAMEPAD_BUTTON_START, NC_PAD_START},         {SDL_GAMEPAD_BUTTON_BACK, NC_PAD_BACK},
        {SDL_GAMEPAD_BUTTON_LEFT_STICK, NC_PAD_LTHUMB},   {SDL_GAMEPAD_BUTTON_RIGHT_STICK, NC_PAD_RTHUMB},
    };
    for (unsigned i = 0; i < 6; i++) {
        if (SDL_GetGamepadButton(p, k_analog[i])) {
            s->analog[i] = 0xFF;
        }
    }
    for (unsigned i = 0; i < sizeof(k_digital) / sizeof(k_digital[0]); i++) {
        if (SDL_GetGamepadButton(p, k_digital[i].b)) {
            s->buttons |= k_digital[i].bit;
        }
    }
    const int lt = SDL_GetGamepadAxis(p, SDL_GAMEPAD_AXIS_LEFT_TRIGGER) >> 7;
    const int rt = SDL_GetGamepadAxis(p, SDL_GAMEPAD_AXIS_RIGHT_TRIGGER) >> 7;
    if (lt > s->analog[6]) {
        s->analog[6] = (uint8_t)lt;
    }
    if (rt > s->analog[7]) {
        s->analog[7] = (uint8_t)rt;
    }
    const int lx = SDL_GetGamepadAxis(p, SDL_GAMEPAD_AXIS_LEFTX), ly = -SDL_GetGamepadAxis(p, SDL_GAMEPAD_AXIS_LEFTY);
    const int rx = SDL_GetGamepadAxis(p, SDL_GAMEPAD_AXIS_RIGHTX), ry = -SDL_GetGamepadAxis(p, SDL_GAMEPAD_AXIS_RIGHTY);
    /* The stick pushed furthest wins between the pad and the overlay. */
    if (abs(lx) + abs(ly) > abs(s->lx) + abs(s->ly)) {
        s->lx = clamp16(lx);
        s->ly = clamp16(ly);
    }
    if (abs(rx) + abs(ry) > abs(s->rx) + abs(s->ry)) {
        s->rx = clamp16(rx);
        s->ry = clamp16(ry);
    }
}

static void make_hdd(const char *root)
{
    char p[512];
    mkdir(root, 0775);
    for (int i = 0; i <= 5; i++) {
        snprintf(p, sizeof(p), "%s/Partition%d", root, i);
        mkdir(p, 0775);
    }
}

EXPORT int SDL_main(int argc, char *argv[])
{
    if (argc < 3) {
        nc_log("hakuX-app", "usage: <disc path | fd:N> <hdd folder>");
        return 1;
    }
    const char *disc = argv[1];
    /* "none": no disc (the dashboard, option dash) */
    g_disc_fd = !strcmp(disc, "none")       ? -1
                : !strncmp(disc, "fd:", 3) ? atoi(disc + 3)
                                           : open(disc, O_RDONLY | O_CLOEXEC);
    if (g_disc_fd < 0 && strcmp(disc, "none")) {
        /* the boot says so (NC_FATAL_BOOT), and the activity goes back */
        nc_log("hakuX-app", "can't open the disc %s", disc);
    }
    /* debug: debug.hakux.hdd=NAME runs on the hard disk <hdd>-NAME instead,
     * made empty the first time: a title's first boot (its cache partition
     * formatted and filled) without touching the usual disk. Unset or
     * "none": the usual one. */
    char hdd[512];
    snprintf(hdd, sizeof(hdd), "%s", argv[2]);
    {
        char name[PROP_VALUE_MAX] = "";
        if (hle_prop_get("debug.hakux.hdd", name) > 0 && strcmp(name, "none") && !strchr(name, '/') &&
            name[0] != '.') {
            snprintf(hdd, sizeof(hdd), "%s-%s", argv[2], name);
            nc_log("hakuX-app", "debug.hakux.hdd: the hard disk is %s", hdd);
        }
    }
    make_hdd(hdd);
    nc_io_set_hdd_root(hdd);
    setenv("HAKUX_HLE_MODE", "replace", 0);
    /* The HLE GPU's shader and pipeline caches beside the hard disk, in the
     * app's own storage: the default (/data/local/tmp, xboxrun's) is the
     * shell's, where the app can't keep its SPIR-V cache, and every run
     * compiled every shader again (half-second hitches in new places). */
    {
        char base[512];
        snprintf(base, sizeof(base), "%s/../hle", argv[2]);
        setenv("HAKUX_NATIVE_BASE", base, 1);
    }
    /* debug: debug.hakux.env="NAME=value;NAME=value" sets the runner's
     * environment switches (NC_TRACE_*, HAKUX_HLE_*) for the next game, and
     * debug.hakux.env2 more of them (a property holds 91 characters) */
    for (unsigned p = 0; p < 2; p++) {
        char env[PROP_VALUE_MAX] = "";
        if (hle_prop_get(p ? "debug.hakux.env2" : "debug.hakux.env", env) > 0) {
            for (char *save = NULL, *t = strtok_r(env, ";", &save); t; t = strtok_r(NULL, ";", &save)) {
                char *eq = strchr(t, '=');
                if (eq && eq != t) {
                    *eq = 0;
                    setenv(t, eq + 1, 1);
                    nc_log("hakuX-app", "debug.hakux.env: %s=%s", t, eq + 1);
                }
            }
        }
    }
    static NcOptions opt; /* also read by the core thread during boot */
    nc_options_init(&opt);
    NcAspect aspect = NC_ASPECT_AUTO;
    for (int i = 3; i < argc; i++) {
        if (nc_option(&opt, argv[i])) {
            continue;                           /* the core's (native/core/options.h) */
        }
        if (!strcmp(argv[i], "padinput=sdl")) {
            g_sdl_pads = true;
        }
        if (!strncmp(argv[i], "audio=", 6)) {
            int volume, muted, preset, hrtf;
            char tail;
            if (sscanf(argv[i] + 6, "%d,%d,%d,%d%c", &volume, &muted, &preset, &hrtf, &tail) == 4 && preset >= 0 && preset <= 2) {
                nc_audio_set_volume(volume, muted != 0);
                const char *samples[] = { "256", "512", "1024" };
                const char *fifo[] = { "12", "48", "64" };
                setenv("NC_APU_SAMPLES", samples[preset], 1);
                setenv("NC_APU_FIFO_FRAMES", fifo[preset], 1);
                setenv("NC_APU_HRTF", hrtf ? "1" : "0", 1);
                nc_log("hakuX-app", "audio: volume %d%%, mute %d, buffer %s samples, HRTF %d", volume, !!muted, samples[preset], !!hrtf);
            }
        }
        if (!strncmp(argv[i], "framing=", 8)) {
            int l, r, t, b, z, x, y;
            char tail;
            if (sscanf(argv[i] + 8, "%d,%d,%d,%d,%d,%d,%d%c", &l, &r, &t, &b, &z, &x, &y, &tail) == 7)
                nc_present_set_framing(l, r, t, b, z, x, y);
        }
        if (!strncmp(argv[i], "aspect=", 7)) {
            const char *a = argv[i] + 7;
            aspect = nc_aspect_parse(a);
            nc_log("hakuX-app", "aspect ratio %s", a);
        }
        if(!strncmp(argv[i],"movie=",6))nc_present_set_movie(atoi(argv[i]+6));
        if(!strncmp(argv[i],"dynamic=",8)) {
            const char *rest = argv[i] + 8;
            unsigned min = hle_scale_parse(rest, &rest);
            unsigned max = min && *rest == ',' ? hle_scale_parse(rest + 1, &rest) : 0;
            unsigned target = 60;
            char tail;
            if (!max || *rest != ',' || sscanf(rest + 1, "%u%c", &target, &tail) != 1) {
                min = 0;
            }
            hle_back_set_dynamic(min,max,target);nc_movie_enable(hle_back_movie_tracking_on());
        }
        if (!strncmp(argv[i], "postshader=", 11)) {
            int v[8];char tail;
            if(sscanf(argv[i]+11,"%d,%d,%d,%d,%d,%d,%d,%d%c",&v[0],&v[1],&v[2],&v[3],&v[4],&v[5],&v[6],&v[7],&tail)==8)
                nc_present_set_shader_controls(v);
            else nc_present_set_shader(atoi(argv[i]+11));
        }
        if (!strncmp(argv[i], "slang=", 6)) {
            hle_slang_set_preset(argv[i] + 6);
        }
        if (!strncmp(argv[i], "fxaa=", 5)) {
            nc_present_set_fxaa(atoi(argv[i] + 5) != 0);
        }
        if (!strncmp(argv[i], "upscale=", 8)) {
            nc_present_set_upscale(!strcmp(argv[i] + 8, "fsr") ? NC_UPSCALE_FSR : !strcmp(argv[i] + 8, "sgsr") ? NC_UPSCALE_SGSR : NC_UPSCALE_BILINEAR);
        }
        if (!strncmp(argv[i], "picture=", 8)) {
            int b, c, s, g, sharpness;
            char tail;
            if (sscanf(argv[i] + 8, "%d,%d,%d,%d,%d%c", &b, &c, &s, &g, &sharpness, &tail) == 5) {
                nc_present_set_picture(b, c, s, g, sharpness);
                nc_log("hakuX-app", "picture: brightness %d%%, contrast %d%%, saturation %d%%, gamma %d%%, SGSR %d%%",
                       b, c, s, g, sharpness);
            } else {
                nc_log("hakuX-app", "invalid picture controls: keeping original output");
            }
        }
        /* vkdriver=<driver dir>|<library>|<hook library dir>: the custom
         * Vulkan driver chosen in the settings (Turnip), via adrenotools. */
        if (!strncmp(argv[i], "vkdriver=", 9)) {
            if (!nc_vk_driver_load(argv[i] + 9)) {
                return 1;
            }
        }
    }
    if (opt.video >= 0 && (opt.video & (NC_VIDEO_WIDESCREEN | NC_VIDEO_LETTERBOX))) {
        opt.horplus = false;
    }
    if (opt.horplus) {
        const float original = nc_aspect_ratio(NC_ASPECT_4_3);
        if (aspect != NC_ASPECT_FILL && nc_aspect_ratio(aspect) <= original) {
            aspect = NC_ASPECT_16_9;
        }
        const NcAspect projection_aspect = aspect == NC_ASPECT_FILL ? NC_ASPECT_16_9 : aspect;
        opt.horplus_scale = original / nc_aspect_ratio(projection_aspect);
    }
    nc_present_set_aspect(aspect);
    nc_present_set_horplus(opt.horplus);
    char producer[PROP_VALUE_MAX] = "", trace[PROP_VALUE_MAX] = "";
    hle_prop_get("debug.hakux.frame_trace", trace);
    hle_prop_get("debug.hakux.frame_producer_pace", producer);
    int producer_override = -1;
    if (atoi(trace) > 0 && (!strcmp(producer, "0") || !strcmp(producer, "1"))) {
        producer_override = producer[0] - '0';
    }
    hle_fe_set_swap_pace(hle_swap_pace_select(opt.fps_limit, opt.uncap, producer_override));
    nc_options_apply(&opt, false);
    nc_present_set_fps_limit(opt.fps_limit);
    nc_present_set_widescreen(opt.video >= 0 && (opt.video & NC_VIDEO_WIDESCREEN));
    nc_log("hakuX-app", "native core: disc %s, hdd %s%s", disc, argv[2], opt.uncap ? ", frame rate uncapped" : "");

    SDL_SetHint(SDL_HINT_ANDROID_TRAP_BACK_BUTTON, "1");
    /* the gamepads are the activity's (its controller router), unless the
     * legacy SDL input was asked for: SDL then doesn't open them either */
    if (!SDL_Init(SDL_INIT_VIDEO | (g_sdl_pads ? SDL_INIT_GAMEPAD : 0))) {
        nc_log("hakuX-app", "SDL_Init: %s", SDL_GetError());
        return 1;
    }
    /* no GL or Vulkan flag: the HLE GPU makes its own Vulkan surface of the
     * window's ANativeWindow (hw/xbox/hle/vk/swapchain.c) */
    SDL_Window *win = SDL_CreateWindow("hakuX", 0, 0, SDL_WINDOW_FULLSCREEN);
    if (!win) {
        nc_log("hakuX-app", "window: %s", SDL_GetError());
        return 1;
    }
    if (!nc_present_init()) {
        return 1;
    }
    nc_vsync_start();

    install_fault_handler();
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 16u << 20);
    pthread_t core;
    SDL_SetAtomicInt(&g_compatibility_ready, 0);
    SDL_SetAtomicInt(&g_core_state, 0);
    pthread_create(&core, &attr, core_thread, &opt);
    pthread_attr_destroy(&attr);

    SDL_Gamepad *pad = NULL;
    uint16_t rumble_l = 0, rumble_r = 0;
    bool quit = false;
    while (!quit) {
        SDL_Event ev;
        while (SDL_PollEvent(&ev)) {
            switch (ev.type) {
            case SDL_EVENT_QUIT:
                quit = true;
                break;
            case SDL_EVENT_KEY_DOWN:
                if (ev.key.key == SDLK_AC_BACK) {
                    quit = true;
                }
                break;
            case SDL_EVENT_GAMEPAD_ADDED:
                if (!pad) {
                    pad = SDL_OpenGamepad(ev.gdevice.which);
                    nc_log("hakuX-app", "gamepad: %s", pad ? SDL_GetGamepadName(pad) : SDL_GetError());
                }
                break;
            case SDL_EVENT_GAMEPAD_REMOVED:
                if (pad && SDL_GetGamepadID(pad) == ev.gdevice.which) {
                    SDL_CloseGamepad(pad);
                    pad = NULL;
                }
                break;
            default:
                break;
            }
        }

        if (g_sdl_pads) {
            NcPadState s;
            pthread_mutex_lock(&g_overlay_lock);
            s = g_overlay;
            pthread_mutex_unlock(&g_overlay_lock);
            if (pad) {
                read_gamepad(pad, &s);
            }
            nc_pad_set(0, &s);
            uint16_t l = 0, r = 0;
            nc_pad_rumble(0, &l, &r);
            if (pad && (l != rumble_l || r != rumble_r)) {
                SDL_RumbleGamepad(pad, l, r, l || r ? 1000 : 0);
                rumble_l = l;
                rumble_r = r;
            }
        }
        /* else the activity's router sets each player's pad as its input
         * comes (publish_pad), and takes rumble back (nativeGetRumble) */

        /* the activity's surface: replaced when it is made again, NULL while
         * it's gone */
        struct ANativeWindow *nw =
            SDL_GetPointerProperty(SDL_GetWindowProperties(win), SDL_PROP_WINDOW_ANDROID_WINDOW_POINTER, NULL);
        if (!nc_present_frame(nw)) {
            SDL_Delay(8);               /* nothing to wait for the panel on */
        }
        if (SDL_GetAtomicInt(&g_core_state) < 0) {
            SDL_Delay(16);
        }
    }
    nc_log("hakuX-app", "native core: leaving");
    _exit(0); /* the core thread has no stop yet; the activity's process ends with it */
}
