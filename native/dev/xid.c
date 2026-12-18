/*
 * hakuX native core — the Xbox gamepad (Duke): an XID device (class 0x58)
 * with a 20-byte input report on interrupt IN 2 and the rumble report on
 * interrupt OUT 2.
 *
 * Input comes from nc_pad_set, and for headless runs from NC_PAD_SCRIPT:
 * "ms:input[+input...]:hold_ms,..." (inputs: a b x y black white lt rt up
 * down left right start back ls rs, or a stick's position lx= ly= rx= ry=
 * -32767..32767), times from the first report; "60f:a:2" counts frames
 * instead (frame 60, held for 2: the HLE GPU's swaps in this process, after
 * a savestate's load the frames since it), the same each run. "@path" reads
 * it from a file (debug.hakux.env holds 91 characters).
 */
#include "native/dev/usb.h"
#include "native/dev/pad_movie.h"
#include "native/core/irq.h"
#include "hw/xbox/hle/vk/back.h"

#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define XID_PLAYERS 4
#define BACK_TAP_MS 80u

typedef struct Xid {
    NcUsbDev dev;
    unsigned player;
} Xid;

static const uint8_t k_dev_desc[18] = {
    18, 1, 0x10, 0x01, /* USB 1.1 */
    0, 0, 0,           /* class per interface */
    0x40,
    0x5e, 0x04, 0x02, 0x02, /* Microsoft, controller (0x0202) */
    0x00, 0x01, 1, 2, 3, 1,
};

static const uint8_t k_cfg_desc[32] = {
    9, 2, 32, 0, 1, 1, 0, 0x80, 50,
    9, 4, 0, 0, 2, 0x58, 0x42, 0, 0,  /* XID interface */
    7, 5, 0x82, 0x03, 0x20, 0, 4,     /* report: interrupt IN 2 */
    7, 5, 0x02, 0x03, 0x20, 0, 4,     /* rumble: interrupt OUT 2 */
};

static const uint8_t k_xid_desc[16] = {
    16, 0x42, 0x00, 0x01, /* XID 1.00 */
    1, 1,                 /* gamepad */
    20, 6,                /* input, output report sizes */
    0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
};

static const char *const k_strings[] = {"hakuX", "Microsoft Xbox Controller", "1"};

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static NcPadState g_pad[XID_PLAYERS];
static bool g_back_pending[XID_PLAYERS];
static uint64_t g_back_until[XID_PLAYERS];
static uint16_t g_rumble[XID_PLAYERS][2];

/* NC_PAD_SCRIPT. */
typedef struct ScriptStep {
    uint32_t at, hold;  /* ms, or frames */
    bool frames;
    uint16_t buttons;
    uint8_t analog;     /* bit n: analog[n] fully pressed */
    uint8_t sticks;     /* bit n: stick[n] (lx ly rx ry) set */
    int16_t stick[4];
} ScriptStep;
static ScriptStep g_script[64];
static unsigned g_nscript;
static uint64_t g_script_t0;

static uint64_t now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000 + (uint64_t)ts.tv_nsec / 1000000;
}

static bool script_button(const char *name, size_t n, ScriptStep *st)
{
    static const struct {
        const char *name;
        uint16_t buttons;
        uint8_t analog;
    } k_names[] = {
        {"a", 0, 1 << 0}, {"b", 0, 1 << 1}, {"x", 0, 1 << 2}, {"y", 0, 1 << 3},
        {"black", 0, 1 << 4}, {"white", 0, 1 << 5}, {"lt", 0, 1 << 6}, {"rt", 0, 1 << 7},
        {"up", NC_PAD_DPAD_UP, 0}, {"down", NC_PAD_DPAD_DOWN, 0}, {"left", NC_PAD_DPAD_LEFT, 0},
        {"right", NC_PAD_DPAD_RIGHT, 0}, {"start", NC_PAD_START, 0}, {"back", NC_PAD_BACK, 0},
        {"ls", NC_PAD_LTHUMB, 0}, {"rs", NC_PAD_RTHUMB, 0},
    };
    for (size_t i = 0; i < sizeof(k_names) / sizeof(k_names[0]); i++) {
        if (strlen(k_names[i].name) == n && !strncmp(k_names[i].name, name, n)) {
            st->buttons |= k_names[i].buttons;
            st->analog |= k_names[i].analog;
            return true;
        }
    }
    static const char k_sticks[4][3] = {"lx", "ly", "rx", "ry"};
    for (unsigned i = 0; i < 4; i++) {
        if (n > 3 && !strncmp(name, k_sticks[i], 2) && name[2] == '=') {
            const long v = strtol(name + 3, NULL, 10);
            st->stick[i] = (int16_t)(v > 32767 ? 32767 : v < -32767 ? -32767 : v);
            st->sticks |= 1u << i;
            return true;
        }
    }
    return false;
}

static void script_load(void)
{
    const char *s = getenv("NC_PAD_SCRIPT");
    if (!s || g_nscript) {
        return;
    }
    static char file[2048];
    if (*s == '@') {
        FILE *f = fopen(s + 1, "r");
        const size_t n = f ? fread(file, 1, sizeof(file) - 1, f) : 0;
        if (f) {
            fclose(f);
        }
        file[n] = 0;
        s = file;
    }
    while (*s && g_nscript < sizeof(g_script) / sizeof(g_script[0])) {
        ScriptStep st = {0};
        char *end;
        st.at = (uint32_t)strtoul(s, &end, 10);
        st.frames = *end == 'f';
        end += st.frames;
        if (*end != ':') {
            break;
        }
        s = end + 1;
        while (*s && *s != ':' && *s != ',') {
            size_t n = strcspn(s, "+:,");
            if (!script_button(s, n, &st)) {
                nc_log("hakuX-native-usb", "pad script: unknown input '%.*s'", (int)n, s);
            }
            s += n;
            if (*s == '+') {
                s++;
            }
        }
        st.hold = st.frames ? 9 : 150;
        if (*s == ':') {
            st.hold = (uint32_t)strtoul(s + 1, &end, 10);
            s = end + (*end == 'f');
        }
        g_script[g_nscript++] = st;
        if (*s == ',') {
            s++;
        }
    }
    nc_log("hakuX-native-usb", "pad script: %u steps", g_nscript);
}

static void make_report(unsigned player, uint8_t r[20], int len)
{
    NcPadState p;
    pthread_mutex_lock(&g_lock);
    p = g_pad[player];
    if (len >= 4 && (g_back_pending[player] || g_back_until[player])) {
        const uint64_t now = now_ms();
        if (g_back_pending[player]) {
            g_back_until[player] = now + BACK_TAP_MS;
            g_back_pending[player] = false;
        }
        if (now < g_back_until[player]) {
            p.buttons |= NC_PAD_BACK;
        } else {
            g_back_until[player] = 0;
        }
    }
    pthread_mutex_unlock(&g_lock);

    if (player == 0 && g_nscript) {
        if (!g_script_t0) {
            g_script_t0 = now_ms();
        }
        const uint64_t ms = now_ms() - g_script_t0, frame = hle_back_swap_count();
        for (unsigned i = 0; i < g_nscript; i++) {
            const ScriptStep *st = &g_script[i];
            const uint64_t t = st->frames ? frame : ms;
            if (t >= st->at && t < (uint64_t)st->at + st->hold) {
                p.buttons |= st->buttons;
                for (unsigned b = 0; b < 8; b++) {
                    if (st->analog & (1u << b)) {
                        p.analog[b] = 0xff;
                    }
                }
                int16_t *axis[4] = {&p.lx, &p.ly, &p.rx, &p.ry};
                for (unsigned a = 0; a < 4; a++) {
                    if (st->sticks & (1u << a)) {
                        *axis[a] = st->stick[a];
                    }
                }
            }
        }
    }

    r[0] = 0;  /* report id */
    r[1] = 20; /* length */
    nc_wr16(r + 2, p.buttons);
    memcpy(r + 4, p.analog, 8);
    nc_wr16(r + 12, (uint16_t)p.lx);
    nc_wr16(r + 14, (uint16_t)p.ly);
    nc_wr16(r + 16, (uint16_t)p.rx);
    nc_wr16(r + 18, (uint16_t)p.ry);
    if (len >= 20) nc_pad_movie_report(player, r);
}

static void take_rumble(unsigned player, const uint8_t *r, int len)
{
    if (len < 6) {
        return;
    }
    pthread_mutex_lock(&g_lock);
    g_rumble[player][0] = nc_rd16(r + 2);
    g_rumble[player][1] = nc_rd16(r + 4);
    pthread_mutex_unlock(&g_lock);
}

static int xid_control(NcUsbDev *d, const uint8_t *s, uint8_t *data, int len)
{
    Xid *x = (Xid *)d;
    const uint8_t type = s[0], req = s[1];
    const uint16_t value = nc_rd16(s + 2);
    switch ((type << 8) | req) {
    case 0xA101: /* HID GET_REPORT */
        if (value != 0x0100) {
            return NC_USB_STALL;
        }
        {
            uint8_t r[20];
            make_report(x->player, r, len);
            memcpy(data, r, MIN(len, 20));
            return MIN(len, 20);
        }
    case 0x2109: /* HID SET_REPORT */
        if (value != 0x0200) {
            return NC_USB_STALL;
        }
        take_rumble(x->player, data, len);
        return 0;
    case 0xC106: /* XID GET_DESCRIPTOR */
        if (value != 0x4200) {
            return NC_USB_STALL;
        }
        memcpy(data, k_xid_desc, MIN(len, (int)sizeof(k_xid_desc)));
        return MIN(len, (int)sizeof(k_xid_desc));
    case 0xC101: /* XID GET_CAPABILITIES: every bit and axis is live */
        if (value == 0x0100) {
            memset(data, 0xff, MIN(len, 20));
            data[0] = 0;
            if (len > 1) {
                data[1] = 20;
            }
            return MIN(len, 20);
        }
        if (value == 0x0200) {
            memset(data, 0xff, MIN(len, 6));
            data[0] = 0;
            if (len > 1) {
                data[1] = 6;
            }
            return MIN(len, 6);
        }
        return NC_USB_STALL;
    default:
        nc_log("hakuX-native-usb", "xid: unhandled request %02x %02x value %04x", type, req, value);
        return NC_USB_STALL;
    }
}

static int xid_data(NcUsbDev *d, bool in, int ep, uint8_t *buf, int len)
{
    Xid *x = (Xid *)d;
    if (ep != 2) {
        return NC_USB_STALL;
    }
    if (in) {
        static bool polled[XID_PLAYERS];
        if (!polled[x->player]) {
            polled[x->player] = true;
            nc_log("hakuX-native-usb", "gamepad %u: polled", x->player);
        }
        uint8_t r[20];
        make_report(x->player, r, len);
        {   /* button changes as the title reads them (a few a second at most) */
            static uint16_t s_last[XID_PLAYERS];
            static unsigned s_logged;
            const uint16_t b = (uint16_t)(r[2] | r[3] << 8);
            if (b != s_last[x->player] && s_logged < 200) {
                s_logged++;
                nc_log("hakuX-native-usb", "gamepad %u: buttons %04x -> %04x (A %02x)", x->player,
                       s_last[x->player], b, r[4]);
            }
            s_last[x->player] = b;
        }
        const int n = MIN(len, 20);
        memcpy(buf, r, n);
        return n;
    }
    take_rumble(x->player, buf, len);
    return len;
}

NcUsbDev *nc_xid_gamepad_new(unsigned player)
{
    Xid *x = calloc(1, sizeof(Xid));
    x->player = player % XID_PLAYERS;
    pthread_mutex_lock(&g_lock);
    g_back_pending[x->player] = false;
    g_back_until[x->player] = 0;
    pthread_mutex_unlock(&g_lock);
    x->dev.name = "gamepad";
    x->dev.dev_desc = k_dev_desc;
    x->dev.dev_desc_len = sizeof(k_dev_desc);
    x->dev.cfg_desc = k_cfg_desc;
    x->dev.cfg_desc_len = sizeof(k_cfg_desc);
    x->dev.strings = k_strings;
    x->dev.nstrings = 3;
    x->dev.control = xid_control;
    x->dev.data = xid_data;
    x->dev.pending_addr = -1;
    script_load();
    return &x->dev;
}

void nc_pad_set(unsigned player, const NcPadState *s)
{
    if (player < XID_PLAYERS) {
        pthread_mutex_lock(&g_lock);
        /* An unused Select shortcut prefix is sent as down/up together.
         * Start a short pulse at the first USB report so both the USB poll
         * and the game's own input update have time to see it. */
        if ((s->buttons & NC_PAD_BACK) && !(g_pad[player].buttons & NC_PAD_BACK)) {
            g_back_pending[player] = true;
        }
        g_pad[player] = *s;
        pthread_mutex_unlock(&g_lock);
    }
}

#ifdef HAKUX_FRAME_GENERATION_QA
bool nc_pad_large_right_stick(void)
{
    // Use the merged touch/gamepad state actually sent to the guest.
    const int64_t threshold = 16000;
    bool turning = false;
    pthread_mutex_lock(&g_lock);
    for (unsigned i = 0; i < XID_PLAYERS && !turning; ++i) {
        const int64_t x = g_pad[i].rx, y = g_pad[i].ry;
        turning = x * x + y * y >= threshold * threshold;
    }
    pthread_mutex_unlock(&g_lock);
    return turning;
}
#endif

void nc_pad_rumble(unsigned player, uint16_t *left, uint16_t *right)
{
    if (player < XID_PLAYERS) {
        pthread_mutex_lock(&g_lock);
        *left = g_rumble[player][0];
        *right = g_rumble[player][1];
        pthread_mutex_unlock(&g_lock);
    }
    /* Paused (the menu open, the device asleep), the motors stop: the
     * title's last strengths went on shaking the controller meanwhile. Its
     * strengths come back with the emulation. */
    if (nc_paused()) {
        *left = *right = 0;
    }
}


/* Light gun XID reports. Android supplies the last aimed point and latches a
 * short tap until an interrupt poll sees it. Calibration lives in the guest's
 * accessory instance and is reset by its normal SET_REPORT request. */
typedef struct LightGun {
    NcUsbDev dev;
    int center_x, center_y, corner_x, corner_y;
} LightGun;


static struct {
    int x, y;
    bool visible, held, shot, reload, start, back;
} g_gun;

void nc_light_gun_input(int command, bool visible, int x, int y)
{
    pthread_mutex_lock(&g_lock);
    switch (command) {
    case GUN_CLEAR:
        memset(&g_gun, 0, sizeof(g_gun));
        break;
    case GUN_RELEASE:
        g_gun.held = false;
        break;
    case GUN_AIM:
        g_gun.visible = visible;
        g_gun.x = x;
        g_gun.y = y;
        if (!g_gun.held && visible) {
            g_gun.shot = true;
            g_gun.held = true;
        }
        break;
    case GUN_RELOAD:
        g_gun.reload = true;
        break;
    case GUN_START:
        g_gun.start = true;
        break;
    case GUN_BACK:
        g_gun.back = true;
        break;
    }
    pthread_mutex_unlock(&g_lock);
}

static const uint8_t k_gun_dev[] = {
    18, 1, 0x10, 1, 0, 0, 0, 64, 0x9a, 0x0b, 0x6b, 1, 0x57, 4, 1, 2, 0, 1,
};
static const uint8_t k_gun_cfg[] = {
    9, 2, 32, 0, 1, 1, 0, 0x80, 50,
    9, 4, 0, 0, 2, 0x58, 0x42, 0, 0,
    7, 5, 0x81, 3, 64, 0, 4,
    7, 5, 0x02, 3, 64, 0, 8,
};
static const uint8_t k_gun_xid[] = {
    16, 0x42, 0, 1, 1, 0x50, 20, 10, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
};
static const uint8_t k_gun_in_caps[] = {
    0, 20, 0x3f, 0x20, 0xff, 0xff, 0xff, 0xff, 0, 0, 0, 0, 0xff, 0xff, 0xff, 0xff, 0, 0, 0, 0,
};
static const uint8_t k_gun_out_caps[] = { 0, 6, 0xff, 0xff, 0xff, 0xff };
static const uint8_t k_gun_cal_caps[] = { 1, 10, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff };
static const char *const k_gun_strings[] = {"BoxForever", "Xbox Light Gun"};

static int16_t gun_axis(int raw, int center, int corner)
{
    const int denom = 25000 + corner;
    const int centered = raw + center;
    const int scaled = denom >= 4096 && denom <= 65535 ? centered * 25000 / denom : centered;
    return (int16_t)(scaled < -32768 ? -32768 : MIN(32767, scaled));
}

static int gun_copy(uint8_t *out, int len, const uint8_t *report, int size)
{
    const int n = MIN(len, size);
    if (n > 0) memcpy(out, report, n);
    return n;
}

static int gun_report(LightGun *gun, uint8_t *out, int len)
{
    uint8_t r[20] = {0, 20};
    pthread_mutex_lock(&g_lock);
    r[2] = g_pad[0].buttons & 0x3f;
    if (g_gun.start) r[2] |= 0x10;
    if (g_gun.back) r[2] |= 0x20;
    const bool visible = g_gun.visible && !g_gun.reload;
    if (visible) {
        r[3] = 0x20;
        nc_wr16(r + 12, (uint16_t)gun_axis(g_gun.x, gun->center_x, gun->corner_x));
        nc_wr16(r + 14, (uint16_t)gun_axis(g_gun.y, gun->center_y, -gun->corner_y));
    }
    if ((visible && (g_gun.held || g_gun.shot)) || g_gun.reload || g_pad[0].analog[0]) r[4] = 0xff;
    r[5] = g_pad[0].analog[1];
    g_gun.shot = g_gun.reload = g_gun.start = g_gun.back = false;
    pthread_mutex_unlock(&g_lock);
    return gun_copy(out, len, r, sizeof(r));
}

static void gun_calibration(LightGun *gun, const uint8_t *data)
{
    gun->center_x = (int16_t)nc_rd16(data + 2);
    gun->center_y = (int16_t)nc_rd16(data + 4);
    gun->corner_x = (int16_t)nc_rd16(data + 6);
    gun->corner_y = (int16_t)nc_rd16(data + 8);
    nc_log("hakuX-native-usb", "light gun calibration: center %d,%d corner %d,%d",
           gun->center_x, gun->center_y, gun->corner_x, gun->corner_y);
}

static int gun_control(NcUsbDev *dev, const uint8_t *setup, uint8_t *data, int len)
{
    LightGun *gun = (LightGun *)dev;
    const uint16_t request = (setup[0] << 8) | setup[1], value = nc_rd16(setup + 2);
    switch (request) {
    case 0xC106:
        if (value == 0x4200) return gun_copy(data, len, k_gun_xid, sizeof(k_gun_xid));
        break;
    case 0xC101:
        if (value == 0x0100) return gun_copy(data, len, k_gun_in_caps, sizeof(k_gun_in_caps));
        if (value == 0x0200) return gun_copy(data, len, k_gun_out_caps, sizeof(k_gun_out_caps));
        if (value == 0x0201) return gun_copy(data, len, k_gun_cal_caps, sizeof(k_gun_cal_caps));
        break;
    case 0xA101:
        if (value == 0x0100) return gun_report(gun, data, len);
        break;
    case 0x2109:
        if (value == 0x0201 && len >= 10) {
            gun_calibration(gun, data);
            return 0;
        }
        if (value == 0x0200 && len >= 6) return 0;
        break;
    }
    return NC_USB_STALL;
}

static int gun_data(NcUsbDev *dev, bool in, int ep, uint8_t *data, int len)
{
    if (in && ep == 1) return gun_report((LightGun *)dev, data, len);
    if (!in && ep == 2) {
        if (len >= 10 && data[0] == 1) gun_calibration((LightGun *)dev, data);
        return len;
    }
    return NC_USB_STALL;
}

NcUsbDev *nc_xid_light_gun_new(void)
{
    LightGun *gun = calloc(1, sizeof(*gun));
    gun->dev = (NcUsbDev) {
        .name = "light gun", .dev_desc = k_gun_dev, .dev_desc_len = sizeof(k_gun_dev),
        .cfg_desc = k_gun_cfg, .cfg_desc_len = sizeof(k_gun_cfg), .strings = k_gun_strings, .nstrings = 2,
        .control = gun_control, .data = gun_data, .pending_addr = -1,
    };
    nc_log("hakuX-native-usb", "player 1 light gun attached");
    return &gun->dev;
}
