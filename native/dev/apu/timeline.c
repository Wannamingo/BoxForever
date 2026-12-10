/* Opt-in CSV using one host clock for the guest CPU, APU and AAudio.
 * The audio callback never waits for the writer or touches the file. */
#include "native/dev/apu/timeline.h"
#include "native/core/irq.h"
#include "native/dev/dev.h"

#include <inttypes.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>

typedef struct TimelineEvent {
    uint64_t ns, vblank;
    const char *event;
    uint32_t a, b, c;
} TimelineEvent;

enum { CAPACITY = 8192 };
static TimelineEvent g_events[CAPACITY];
static unsigned g_head, g_tail, g_dropped;
static pthread_mutex_t g_mutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_ready = PTHREAD_COND_INITIALIZER;
bool nc_apu_timeline_enabled;

void nc_apu_timeline_write(const char *event, uint32_t a, uint32_t b, uint32_t c)
{
    if (pthread_mutex_trylock(&g_mutex) != 0) {
        __atomic_add_fetch(&g_dropped, 1, __ATOMIC_RELAXED);
        return;
    }
    if (g_head - g_tail < CAPACITY) {
        g_events[g_head++ % CAPACITY] = (TimelineEvent){
            nc_irq_now_ns(), nc_dev_nv2a_vblanks(), event, a, b, c
        };
        pthread_cond_signal(&g_ready);
    } else {
        __atomic_add_fetch(&g_dropped, 1, __ATOMIC_RELAXED);
    }
    pthread_mutex_unlock(&g_mutex);
}

static void *writer(void *arg)
{
    FILE *file = arg;
    TimelineEvent batch[256];
    bool ok = fputs("host_ns,vblank,event,a,b,c\n", file) >= 0;
    while (ok) {
        pthread_mutex_lock(&g_mutex);
        while (g_head == g_tail) pthread_cond_wait(&g_ready, &g_mutex);
        unsigned n = 0;
        while (g_tail != g_head && n < sizeof(batch) / sizeof(*batch))
            batch[n++] = g_events[g_tail++ % CAPACITY];
        pthread_mutex_unlock(&g_mutex);
        for (unsigned i = 0; i < n && ok; ++i) {
            const TimelineEvent *e = &batch[i];
            ok = fprintf(file, "%" PRIu64 ",%" PRIu64 ",%s,%u,%u,%u\n",
                e->ns, e->vblank, e->event, e->a, e->b, e->c) >= 0;
        }
        unsigned dropped = __atomic_exchange_n(&g_dropped, 0, __ATOMIC_RELAXED);
        if (dropped && ok) ok = fprintf(file, "%" PRIu64 ",%" PRIu64 ",dropped,%u,0,0\n",
            batch[n - 1].ns, batch[n - 1].vblank, dropped) >= 0;
        if (ok) ok = fflush(file) == 0;
    }
    __atomic_store_n(&nc_apu_timeline_enabled, false, __ATOMIC_RELEASE);
    fclose(file);
    nc_log("hakuX-apu", "APU timeline stopped: write failed");
    return NULL;
}

void nc_apu_timeline_start(void)
{
    static bool tried;
    if (tried) return;
    tried = true;
    const char *path = getenv("NC_APU_TIMELINE");
    if (!path || !*path) return;
    FILE *file = fopen(path, "wx");
    pthread_t thread;
    if (!file || pthread_create(&thread, NULL, writer, file)) {
        if (file) fclose(file);
        nc_log("hakuX-apu", "Cannot start APU timeline: %s", path);
        return;
    }
    pthread_detach(thread);
    __atomic_store_n(&nc_apu_timeline_enabled, true, __ATOMIC_RELEASE);
}
