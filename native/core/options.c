/*
 * hakuX native core — a run's options (options.h), shared by the app's front
 * end (native/app/app_main.c) and xboxrun (native/run/xboxrun.c).
 */
#include "native/core/options.h"
#include "native/core/core.h"
#include "native/core/mods.h"
#include "native/core/xcheat.h"
#include "native/dev/dev.h"
#include "native/hle/hle_native.h"
#include "native/kernel/kernel.h"
#include "native/net/net.h"
#include "native/state/save.h"
#include "hw/xbox/hle/pb/pbres.h"
#include "hw/xbox/hle/vk/back.h"
#include "hw/xbox/hle/vk/render_scale.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

void nc_options_init(NcOptions *o)
{
    hle_draw_hd_texture_pack(NULL);
    *o = (NcOptions){ .async_pipe = true, .prebuild = true, .horplus_scale = 0.75f,
                      .video = -1, .av_pack = NC_AV_PACK_HDTV,
                      .read_timing = NC_READ_TIMING_AUTO };
}

static const char *value(const char *arg, const char *name)
{
    const size_t n = strlen(name);
    return !strncmp(arg, name, n) ? arg + n : NULL;
}

static unsigned parse_vblank_hz(const char *text)
{
    char *end;
    const unsigned long hz = strtoul(text, &end, 10);
    return *end == '\0' && hz >= 30 && hz <= 120 ? (unsigned)hz : 0;
}

bool nc_option(NcOptions *o, const char *arg)
{
    const char *v;
    if (nc_net_option(arg)) {
        /* net=, dns=, lanport=, lanbcast=, lanpeers=, kai= (native/net/net.h) */
    } else if (!strcmp(arg, "uncap")) {
        o->uncap = true;
    } else if ((v = value(arg, "fpslimit="))) {
        const int n = atoi(v);
        o->fps_limit = n > 0 && n <= 240 ? (unsigned)n : 0;
    } else if (!strcmp(arg, "relaunch")) {
        nc_core_set_relaunch(true);
    } else if (!strcmp(arg, "dash")) {
        nc_core_set_dashboard(true);            /* no disc: the disc argument is "none" */
    } else if ((v = value(arg, "loadstate="))) {
        nc_core_set_loadstate(v);
        nc_log("hakuX-app", "savestate %s", v);
    } else if ((v = value(arg, "mods="))) {
        nc_mods_set_manifest(v);                /* read as the disc opens */
    } else if ((v = value(arg, "hdtex="))) {
        hle_draw_hd_texture_pack(v);
    } else if ((v = value(arg, "xtrainer="))) {
        nc_xcheat_configure(v);
    } else if ((v = value(arg, "version="))) {
        nc_state_set_core_version(v);
    } else if ((v = value(arg, "ram="))) {
        if (!strcmp(v, "64") || !strcmp(v, "128")) setenv("NC_RAM_MB", v, 1);
    } else if ((v = value(arg, "readtiming="))) {
        if (!nc_read_timing_parse(v, &o->read_timing)) {
            nc_log("hakuX-native-io", "warning: invalid read timing mode; using auto");
        }
    } else if ((v = value(arg, "compat-session="))) {
        o->compatibility_session = strlen(v) == 32 && strspn(v, "0123456789abcdef") == 32 ? v : NULL;
    } else if ((v = value(arg, "scale="))) {
        const char *end = v;
        unsigned steps = hle_scale_parse(v, &end);
        if (!steps || *end) {
            steps = HLE_SCALE_NATIVE;
        }
        nc_hle_set_render_scale(steps);
        nc_log("hakuX-app", "render scale %gx", steps * 0.25);
    } else if ((v = value(arg, "anisotropy="))) {
        hle_back_set_anisotropy((unsigned)atoi(v));
        nc_log("hakuX-app", "anisotropy override: %u (0: original)", hle_back_anisotropy());
    } else if ((v = value(arg, "asyncpipe="))) {
        o->async_pipe = atoi(v) != 0;
    } else if ((v = value(arg, "prebuild="))) {
        o->prebuild = atoi(v) != 0;
    } else if ((v = value(arg, "lightgun="))) {
        setenv("NC_TOUCH_LIGHT_GUN", v, 1);
    } else if ((v = value(arg, "pads="))) {
        setenv("NC_PAD_MASK", v, 1);            /* read by the USB at boot (ohci.c) */
    } else if ((v = value(arg, "video="))) {
        o->video = (int64_t)strtoul(v, NULL, 16);
    } else if ((v = value(arg, "vblank50="))) {
        o->vblank50 = parse_vblank_hz(v);
    } else if ((v = value(arg, "vblank60="))) {
        o->vblank60 = parse_vblank_hz(v);
    } else if ((v = value(arg, "horplus="))) {
        o->horplus = !strcmp(v, "1");
    } else if ((v = value(arg, "avpack="))) {
        o->av_pack = !strcmp(v, "standard") ? NC_AV_PACK_STANDARD
                     : !strcmp(v, "svideo") ? NC_AV_PACK_SVIDEO
                     : !strcmp(v, "scart")  ? NC_AV_PACK_SCART
                     : !strcmp(v, "vga")    ? NC_AV_PACK_VGA
                                            : NC_AV_PACK_HDTV;
    } else if ((v = value(arg, "lang="))) {
        nc_kernel_set_language(atoi(v));
        nc_log("hakuX-app", "console language %s", v);
    } else if ((v = value(arg, "clock="))) {
        nc_kernel_set_clock(strtoll(v, NULL, 10));  /* none: the phone's time */
    } else if ((v = value(arg, "tz="))) {
        nc_kernel_set_time_zone(atoi(v));           /* none: the phone's zone */
    } else {
        return false;
    }
    return true;
}

void nc_options_apply(const NcOptions *o, bool pace_producer)
{
    /* The console's video settings: what the title may show (widescreen,
     * 480p/720p/1080i) and the cable it finds (HD modes need component). */
    nc_kernel_set_video(o->video, o->av_pack);
    nc_dev_nv2a_set_refresh_override(o->vblank50, o->vblank60);
    nc_hle_set_horplus(o->horplus ? o->horplus_scale : 0.0f);
    if (o->horplus) {
        nc_log("hakuX-app", "widescreen: experimental Hor+ enabled (horizontal scale %.6f)",
               o->horplus_scale);
    }
    if (o->video >= 0) {
        nc_log("hakuX-app", "video flags %08llx, AV pack %d", (unsigned long long)o->video, o->av_pack);
    }
    if (pace_producer && o->fps_limit) {
        char limit[16];
        snprintf(limit, sizeof(limit), "%u", o->fps_limit);
        setenv("HAKUX_HLE_FPS_LIMIT", limit, 1);
    } else {
        unsetenv("HAKUX_HLE_FPS_LIMIT");
    }
    nc_log("hakuX-app", "frame rate limit: %u FPS (0: disabled), %s", o->fps_limit,
           pace_producer ? "producer" : "presentation");
    if (o->uncap) {
        setenv("HAKUX_HLE_UNCAP", "1", 1);
    } else {
        unsetenv("HAKUX_HLE_UNCAP");
    }
    nc_hle_set_pipeline_options(o->async_pipe, o->prebuild);
    nc_log("hakuX-app", "shaders: asynchronous compilation %s, cached ones built before the game %s",
           o->async_pipe ? "on" : "off", o->prebuild ? "on" : "off");
}
