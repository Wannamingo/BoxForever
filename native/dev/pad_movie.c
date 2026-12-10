/* Record what a title reads from XID, after host mapping and input scripts.
 * The timeline is Xbox vblank, including periods with no new swaps. */
#include "native/dev/pad_movie.h"
#include "native/dev/dev.h"
#include "native/state/save.h"

#include <inttypes.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <zlib.h>

#define MOVIE_LIMIT 200000
#define MOVIE_PLAYERS 4
typedef struct PadEvent {
    uint64_t frame;
    uint8_t report[20];
} PadEvent;

typedef struct PadTrack {
    PadEvent *events;
    size_t count, capacity, cursor;
    uint8_t last[20];
} PadTrack;

static PadTrack g_tracks[MOVIE_PLAYERS];
static FILE *g_record;
static bool g_play, g_active;
static uint64_t g_first = UINT64_MAX;
static unsigned g_written;
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

static void reset(void)
{
    if (g_record) fclose(g_record);
    g_record = NULL;
    g_play = false;
    __atomic_store_n(&g_active, false, __ATOMIC_RELAXED);
    g_first = UINT64_MAX;
    g_written = 0;
    for (unsigned i = 0; i < MOVIE_PLAYERS; ++i) {
        free(g_tracks[i].events);
        g_tracks[i] = (PadTrack){.last = {0, 20}};
    }
}

static bool load(FILE *file, const char *identity)
{
    char line[160];
    if (!fgets(line, sizeof(line), file) || strcmp(line, identity)) return false;
    uint64_t prev = 0;
    unsigned total = 0;
    while (fgets(line, sizeof(line), file)) {
        uint64_t frame;
        unsigned player;
        int start = 0;
        if (++total > MOVIE_LIMIT || sscanf(line, "%" SCNu64 " %u %n", &frame, &player, &start) != 2 ||
            player >= MOVIE_PLAYERS || frame < prev || strlen(line + start) != 41 ||
            line[start + 40] != '\n') return false;
        PadTrack *track = &g_tracks[player];
        if (track->count == track->capacity) {
            size_t cap = track->capacity ? track->capacity * 2 : 128;
            PadEvent *more = realloc(track->events, cap * sizeof(*more));
            if (!more) return false;
            track->events = more;
            track->capacity = cap;
        }
        PadEvent *event = &track->events[track->count++];
        event->frame = prev = frame;
        for (unsigned i = 0; i < 20; ++i) {
            const char *p = line + start + 2 * i;
            const char hex[] = "0123456789abcdef";
            const char *hi = strchr(hex, p[0]), *lo = strchr(hex, p[1]);
            if (!hi || !lo) return false;
            event->report[i] = (hi - hex) * 16 + (lo - hex);
        }
        if (event->report[0] != 0 || event->report[1] != 20) return false;
    }
    return !ferror(file);
}

static bool start(const char *slot_path)
{
    const char *record = getenv("NC_PAD_RECORD"), *replay = getenv("NC_PAD_REPLAY");
    reset();
    if (!record && !replay) return true;
    if (record && replay) return false;
    NcStateInfo info = {0};
    nc_state_identity(&info);
    uint64_t slot_bytes = 0;
    uint32_t slot_crc = 0;
    if (slot_path) {
        FILE *slot = fopen(slot_path, "rb");
        if (!slot) return false;
        /* The container's header and section table already carry section CRCs. */
        struct stat st;
        uint8_t bytes[65536];
        size_t used = fread(bytes, 1, sizeof(bytes), slot);
        bool ok = !ferror(slot) && used && fstat(fileno(slot), &st) == 0;
        fclose(slot);
        if (!ok) return false;
        slot_bytes = (uint64_t)st.st_size;
        slot_crc = crc32(0, bytes, used);
    }
    char identity[160];
    uint32_t xbe[2];
    memcpy(xbe, info.xbe_sha1, sizeof(xbe));
    snprintf(identity, sizeof(identity), "BFINPUT1 %08x %08x %08x %" PRIu64 " %08x %u %" PRIu64 " %08x\n",
        info.title_id, xbe[0], xbe[1], info.disc_size, info.disc_hash, info.ram_size, slot_bytes, slot_crc);
    if (replay) {
        FILE *file = fopen(replay, "r");
        g_play = file && load(file, identity);
        if (file) fclose(file);
        if (!g_play) reset();
        return g_play;
    }
    g_record = fopen(record, "wx");
    if (g_record && fputs(identity, g_record) != EOF && fflush(g_record) == 0) return true;
    reset();
    return false;
}

bool nc_pad_movie_start(const char *slot_path)
{
    pthread_mutex_lock(&g_lock);
    bool ok = start(slot_path);
    __atomic_store_n(&g_active, g_record || g_play, __ATOMIC_RELEASE);
    pthread_mutex_unlock(&g_lock);
    return ok;
}

void nc_pad_movie_report(unsigned player, uint8_t report[20])
{
    if (!__atomic_load_n(&g_active, __ATOMIC_ACQUIRE)) return;
    pthread_mutex_lock(&g_lock);
    uint64_t now = nc_dev_nv2a_vblanks();
    if (g_first == UINT64_MAX) g_first = now;
    uint64_t frame = now >= g_first ? now - g_first : 0;
    PadTrack *track = &g_tracks[player];
    if (g_play) {
        while (track->cursor < track->count && track->events[track->cursor].frame <= frame) {
            const PadEvent *e = &track->events[track->cursor++];
            memcpy(track->last, e->report, 20);
            if (e->frame == frame) break; /* preserve multiple polls in this vblank */
        }
        memcpy(report, track->last, 20);
    } else if (g_record && memcmp(track->last, report, 20)) {
        char hex[41];
        for (unsigned i = 0; i < 20; ++i) snprintf(hex + 2 * i, 3, "%02x", report[i]);
        memcpy(track->last, report, 20);
        if (++g_written > MOVIE_LIMIT || fprintf(g_record, "%" PRIu64 " %u %s\n", frame, player, hex) < 0 ||
            fflush(g_record)) {
            nc_log("hakuX-native-usb", "input recording stopped: file limit or write failure");
            fclose(g_record);
            g_record = NULL;
            __atomic_store_n(&g_active, false, __ATOMIC_RELEASE);
        }
    }
    pthread_mutex_unlock(&g_lock);
}
