#include "native/core/movie.h"
#include "native/core/movie_policy.h"
#include <pthread.h>

static bool g_enabled;
static uint64_t g_current;
static uint64_t g_frame_ns;
static void publish_timing(uint64_t token, uint64_t ns)
{
    __atomic_store_n(&g_frame_ns, ns, __ATOMIC_RELAXED);
    __atomic_store_n(&g_current, token, __ATOMIC_RELEASE);
}

uint64_t nc_movie_timing(uint64_t *frame_ns)
{
    const uint64_t token = __atomic_load_n(&g_current, __ATOMIC_ACQUIRE);
    if (!token) return 0;
    *frame_ns = __atomic_load_n(&g_frame_ns, __ATOMIC_RELAXED);
    return token == __atomic_load_n(&g_current, __ATOMIC_ACQUIRE) ? token : 0;
}
static pthread_mutex_t g_lock=PTHREAD_MUTEX_INITIALIZER;
static uint64_t g_next,g_read_serial;
static struct { const void *file; uint64_t token,mask,read_serial;uint8_t header[36];uint32_t w,h; } g_stream[16];

void nc_movie_reset(void) { pthread_mutex_lock(&g_lock);memset(g_stream,0,sizeof(g_stream));publish_timing(0,0);pthread_mutex_unlock(&g_lock); }
void nc_movie_enable(bool on)
{
    /* Aspect tracking is optional. Movie timing is independent of aspect. */
    __atomic_store_n(&g_enabled,on,__ATOMIC_RELEASE);
}
uint64_t nc_movie_begin(const void *file,const char *path)
{
    if (!path) return 0;
    const size_t n = strlen(path);
    if (n < 4 || path[n-4] != '.' || (path[n-3]|32) != 'b' ||
        (path[n-2]|32) != 'i' || (path[n-1]|32) != 'k' || !nc_movie_path(path)) return 0;
    uint64_t result=0;pthread_mutex_lock(&g_lock);
    for(unsigned i=0;i<16;i++)if(g_stream[i].file==file){result=g_stream[i].token;break;}
    if(!result)for(unsigned i=0;i<16;i++)if(!g_stream[i].file){
        g_stream[i].file=file;result=g_stream[i].token=++g_next;break;
    }
    pthread_mutex_unlock(&g_lock);return result;
}
void nc_movie_read(uint64_t token,uint64_t offset,const void *data,size_t size)
{
    if (!token || !size) return;
    if (offset >= 36 && token == __atomic_load_n(&g_current, __ATOMIC_ACQUIRE)) return;
    pthread_mutex_lock(&g_lock);
    for(unsigned i=0;i<16;i++)if(g_stream[i].token==token) {
        g_stream[i].read_serial=++g_read_serial;
        for(size_t k=0;k<size&&offset+k<36;k++){
            g_stream[i].header[offset+k]=((const uint8_t*)data)[k];g_stream[i].mask|=1ull<<(offset+k);
        }
        if(offset<36&&g_stream[i].mask==((1ull<<36)-1)) {
            g_stream[i].w=g_stream[i].h=0;
            nc_movie_header(g_stream[i].header,&g_stream[i].w,&g_stream[i].h);
        }
        if (g_stream[i].w && g_stream[i].h) {
            const uint8_t *head = g_stream[i].header;
            const uint64_t num = nc_movie_le32(head + 28), den = nc_movie_le32(head + 32);
            publish_timing(token, (1000000000ull * den + num / 2) / num);
        } else if (token == __atomic_load_n(&g_current, __ATOMIC_RELAXED)) {
            publish_timing(0, 0);
        }
        break;
    }
    pthread_mutex_unlock(&g_lock);
}
void nc_movie_close(const void *file)
{
    pthread_mutex_lock(&g_lock);
    for (unsigned i=0; i<16; i++) if (g_stream[i].file == file) {
        if (g_stream[i].token == __atomic_load_n(&g_current, __ATOMIC_RELAXED))
            publish_timing(0, 0);
        memset(&g_stream[i], 0, sizeof(g_stream[i]));
    }
    pthread_mutex_unlock(&g_lock);
}
bool nc_movie_source(uint32_t *w,uint32_t *h)
{
    if(!__atomic_load_n(&g_enabled,__ATOMIC_ACQUIRE))return false;
    uint64_t latest=0;pthread_mutex_lock(&g_lock);
    for(unsigned i=0;i<16;i++)if(g_stream[i].w&&g_stream[i].h&&g_stream[i].read_serial>latest){
        *w=g_stream[i].w;*h=g_stream[i].h;latest=g_stream[i].read_serial;
    }
    pthread_mutex_unlock(&g_lock);return latest!=0;
}
