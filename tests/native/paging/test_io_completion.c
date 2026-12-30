/* Exercise NtReadFile's actual completion choices. The guest scheduler, wait
 * queue and HDD are test doubles, so a pass is not an in-game load test. */
#ifdef NDEBUG
#undef NDEBUG
#endif
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#ifdef _WIN32
#define strcasecmp _stricmp
#define strncasecmp _strnicmp
#else
#include <strings.h>
#endif

typedef struct { int vm; } NcKernel;
typedef int NcFrame;
enum { F_HOST, F_DISC, F_VOLUME };
typedef struct {
    const char *path;
    int kind, fd, partition;
    bool no_buffering, async, is_dir;
    uint64_t pos;
} NcFile;
#define NC_STATUS_SUCCESS 0u
#define NC_STATUS_INVALID_HANDLE 0xc0000008u
#define STATUS_INVALID_DEVICE_REQUEST 0xc0000010u
#define STATUS_PENDING 0x103u
#define STATUS_END_OF_FILE 0xc0000011u
static NcFile file;
static unsigned actual_size, delay, port, finished, queued, in_place, bytes;
static bool read_ok, accept_queue, cached_read;
static uint8_t scratch[8];
static const bool g_trace_io = false;
#define nc_log(...) ((void)0)
#define file_of(k, handle) (&file)
#define partition_root(nf) (-1)
#define nc_kernel_resident(...) true
#define io_offset(...) 0
#define nc_vm_will_write(...) ((void)0)
#define raw_io(...) ((void)0)
#define nc_vm_host(...) scratch
#define io_status(...) ((void)0)
#define nc_vm_rd32(...) 0u
#define file_size(nf) actual_size
#define disc_cached(...) cached_read
#define paced_read_ns(...) delay
#define file_port(...) port
#define can_block(k) true
#define nc_ke_block(k) ((void)0)
#define nc_movie_begin(...) 0u
#define read_file_in_place(...) (++in_place, read_ok)
#define disc_read_later(...) (++queued, accept_queue)
#define io_moved(k, nf, arg, new_pos) ((nf)->pos = (new_pos))
#define io_finish(k, nf, args, status, n, async) (++finished, bytes = (n), (status))
#include "nt_read_file.h"

static uint32_t args[8];
static void reset(void)
{
    memset(&file, 0, sizeof(file));
    memset(args, 0, sizeof(args));
    file.path = "\\Device\\Harddisk0\\partition1\\UDATA\\4156003B\\slot1\\SaveGames";
    file.async = true;
    args[6] = 24;
    actual_size = 100000;
    delay = port = finished = queued = in_place = bytes = 0;
    read_ok = accept_queue = true;
    cached_read = false;
}

static void expect_queue(void)
{
    assert(NtReadFile(NULL, NULL, args) == STATUS_PENDING);
    assert(queued == 1 && !in_place && !finished);
    reset();
}

int main(void)
{
    reset();
    assert(NtReadFile(NULL, NULL, args) == NC_STATUS_SUCCESS);
    assert(bytes == 24 && file.pos == 24 && !queued && in_place == 1 && finished == 1);
    args[6] = 8400;
    assert(NtReadFile(NULL, NULL, args) == NC_STATUS_SUCCESS);
    assert(bytes == 8400 && file.pos == 8424 && !queued && in_place == 2 && finished == 2);
    puts("PASS Madagascar header and body, immediate completion");

    reset();
    args[1] = 1; expect_queue();
    args[2] = 1; expect_queue();
    port = 1; expect_queue();
    delay = 1; expect_queue();
    file.no_buffering = true; expect_queue();
    args[6] = SYNC_LATER_MIN; expect_queue();
    file.kind = F_DISC; expect_queue();
    file.path = "\\Device\\Harddisk0\\partition1\\UDATA\\4156003B0\\SaveGames"; expect_queue();
    file.path = "\\Device\\Harddisk0\\partition1\\UDATA\\4156003B\\SaveGames.bak"; expect_queue();
    file.path = "\\Device\\Harddisk0\\partition3\\UDATA\\4156003B\\SaveGames"; expect_queue();
    file.path = "\\Device\\Harddisk0\\partition1\\UDATA\\4156003A\\SaveGames"; expect_queue();
    puts("PASS event, APC, port, delay, direct, threshold, media and path isolation");

    args[6] = 0;
    file.pos = actual_size + 8;
    assert(NtReadFile(NULL, NULL, args) == NC_STATUS_SUCCESS && !bytes && !in_place && !queued);
    args[6] = 24;
    assert(NtReadFile(NULL, NULL, args) == STATUS_END_OF_FILE && !bytes && !in_place && !queued);
    file.pos = actual_size - 1;
    assert(NtReadFile(NULL, NULL, args) == NC_STATUS_SUCCESS && bytes == 1 && file.pos == actual_size);
    reset();
    read_ok = false;
    assert(NtReadFile(NULL, NULL, args) == 0xc000009cu && !bytes && !file.pos);
    reset();
    port = 1;
    accept_queue = false;
    assert(NtReadFile(NULL, NULL, args) == NC_STATUS_SUCCESS);
    assert(queued == 1 && in_place == 1 && finished == 1 && bytes == 24);
    puts("PASS zero length, EOF, short read, read error and queue fallback");
    return 0;
}
