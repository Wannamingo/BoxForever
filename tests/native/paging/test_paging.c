/* Test the actual FEX guest paging implementation with controlled VM failures.
 * Linux/Android also back the 4 MiB test window with real file mappings. */
#ifdef NDEBUG
#undef NDEBUG
#endif
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifndef _WIN32
#include <sys/mman.h>
#include <unistd.h>
#endif

#define NC_PAGE 4096u
#define BLOCK (1024u * NC_PAGE)
#define RAM (3u * BLOCK)
#define INDEX 1023u
#define BASE (INDEX * BLOCK)
#define PT NC_PAGE
#define ALT (2u * NC_PAGE)
#define PAGE(n) ((n) * NC_PAGE)
#define VA(n) (BASE + PAGE(n))
#define PRESENT(p) ((p) | 1u)
#define LARGE(p) ((p) | 0x81u)
typedef struct { uint8_t *ram; uint32_t ram_size; } NcVm;
typedef struct { NcVm *vm; void *cpu; } NcKernel;
static uint8_t memory[RAM];
static NcVm vm = {memory, RAM};
static NcKernel kernel = {&vm, NULL};
static uint32_t shadow[1024], pins[RAM / NC_PAGE], invalid[1024];
static unsigned maps, removals, fail_maps, fail_unmaps, fail_batches;
static uint32_t fail_va;
static bool fail_alloc;

#ifndef _WIN32
static int fd;
static uint8_t *window;
#endif

static uint32_t nc_rd32(const void *p)
{
    uint32_t word;
    memcpy(&word, p, sizeof(word));
    return word;
}

static void write32(uint32_t pa, uint32_t value)
{
    memcpy(memory + pa, &value, sizeof(value));
}

static uint32_t nc_vm_alloc_phys(NcVm *v, uint32_t len, uint32_t start, uint32_t last)
{
    assert(v == &vm && len == NC_PAGE && !start && last == RAM);
    return 0;
}

static uint32_t nc_vm_phys(NcVm *v, uint32_t va)
{
    assert(v == &vm && va >= BASE);
    const uint32_t p = shadow[(va - BASE) / NC_PAGE];
    return p == UINT32_MAX ? p : p + va % NC_PAGE;
}

static bool nc_vm_map(NcVm *v, uint32_t va, uint32_t pa, uint32_t len)
{
    assert(v == &vm && va >= BASE && len <= RAM && pa <= RAM - len);
    ++maps;
    if (fail_maps && va == fail_va) {
        --fail_maps;
        return false;
    }
#ifndef _WIN32
    uint8_t *addr = window + (va - BASE);
    assert(mmap(addr, len, PROT_READ | PROT_WRITE, MAP_FIXED | MAP_SHARED, fd, pa) == addr);
    addr[0] = 0x6a;
    uint8_t b = 0;
    assert(pread(fd, &b, 1, pa) == 1 && b == 0x6a);
#endif
    for (unsigned off = 0; off < len; off += NC_PAGE) {
        unsigned i = (va - BASE + off) / NC_PAGE;
        assert(i < 1024 && shadow[i] == UINT32_MAX);
        shadow[i] = pa + off;
    }
    return true;
}

static bool nc_vm_unmap(NcVm *v, uint32_t va, uint32_t len)
{
    assert(v == &vm && va >= BASE);
    ++removals;
    if (len > NC_PAGE && fail_batches) {
        --fail_batches;
        return false;
    }
    if (fail_unmaps && va == fail_va) {
        --fail_unmaps;
        return false;
    }
#ifndef _WIN32
    uint8_t *addr = window + (va - BASE);
    assert(mmap(addr, len, PROT_NONE, MAP_FIXED | MAP_ANONYMOUS | MAP_PRIVATE, -1, 0) == addr);
#endif
    for (unsigned off = 0; off < len; off += NC_PAGE) {
        unsigned i = (va - BASE + off) / NC_PAGE;
        assert(i < 1024 && shadow[i] != UINT32_MAX);
        shadow[i] = UINT32_MAX;
    }
    return true;
}

static void nc_vm_pin(NcVm *v, uint32_t pa, bool known, int lock)
{
    assert(v == &vm && pa < RAM && known && !lock);
    ++pins[pa / NC_PAGE];
}

static void nc_cpu_invalidate(void *cpu, uint32_t va, uint32_t len)
{
    assert(!cpu && va >= BASE);
    for (unsigned off = 0; off < len; off += NC_PAGE) {
        const unsigned i = (va - BASE + off) / NC_PAGE;
        assert(i < 1024 && shadow[i] == UINT32_MAX);
        ++invalid[i];
    }
}

/* Model the two PAGE records without linking Android's complete HXS writer. */
typedef struct { unsigned records; } NcBuf;
typedef struct { bool fail; } NcRd;
static uint8_t directory_record[4104], table_record[4100];
#define nc_rec_NcPagingState directory_record
#define nc_rec_NcPagingTable table_record
#define nc_rec_put(b, rec, obj) do { assert(sizeof(*(obj)) == sizeof(*(rec))); \
    memcpy((rec), (obj), sizeof(*(obj))); (b)->records++; } while (0)
#define nc_rec_get(r, rec, obj, v) do { assert((v) == 1 && !(r)->fail); \
    memcpy((obj), (rec), sizeof(*(obj))); } while (0)
#define nc_log(...) ((void)0)
static void *test_calloc(size_t count, size_t size)
{
    return fail_alloc ? NULL : calloc(count, size);
}

#define calloc test_calloc
#include "native/kernel/paging.c"
#undef calloc

static void pde(uint32_t value) { write32(4 * INDEX, value); }
static void pte(unsigned i, uint32_t value) { write32(PT + 4 * i, value); }
static bool sync_once(void) { return sync_pde(&kernel, INDEX); }
static void fresh(void)
{
    free(g_pt_applied[INDEX]);
    g_pt_applied[INDEX] = NULL;
    g_pd_pa = UINT32_MAX;
    memset(g_pd_applied, 0, sizeof(g_pd_applied));
    memset(g_pending, 0, sizeof(g_pending));
    memset(shadow, 0xff, sizeof(shadow));
    memset(invalid, 0, sizeof(invalid));
    memset(pins, 0, sizeof(pins));
    memset(memory, 0, 3 * NC_PAGE);
    fail_va = maps = removals = fail_maps = fail_unmaps = fail_batches = 0;
    fail_alloc = false;
    assert(nc_paging_flush(&kernel));
    assert(!nc_paging_fault(&kernel, BASE));
    assert(nc_paging_cr3(&kernel) == 0 && g_pd_pa == 0);
    pde(PRESENT(PT));
}

/* A title may point a PDE at the directory itself and read the newly
 * inserted table through the resulting view before its next INVLPG. */
static void recursive_directory(void)
{
    fresh();
    pde(PRESENT(0));
    assert(nc_paging_fault(&kernel, VA(INDEX)) && shadow[INDEX] == 0);
    write32(23 * 4, PRESENT(PT));
    assert(nc_paging_fault(&kernel, VA(23)) && shadow[23] == PT);
    write32(23 * 4, PRESENT(ALT));
    fail_va = VA(23);
    fail_maps = 1;
    assert(nc_paging_fault(&kernel, VA(23)) && shadow[23] == ALT);
    assert(invalid[23] == 1 && pins[PT / NC_PAGE] == 1 && pins[ALT / NC_PAGE] == 1);
    write32(23 * 4, 0);
    pde(0);
    assert(nc_paging_flush(&kernel) && invalid[23] == 2 && invalid[INDEX] == 1);
    assert(!nc_paging_fault(&kernel, VA(23)));
}

static void batch_failures(unsigned target)
{
    fresh();
    for (unsigned i = 0; i < 3; ++i) pte(i, PRESENT(PAGE(i + 10)));
    fail_va = VA(target);
    fail_maps = 1;
    assert(!sync_once());
    assert(shadow[target] == UINT32_MAX && !pins[target + 10]);
    assert(!g_pd_applied[INDEX] && !g_pt_applied[INDEX][target]);
    assert(sync_once() && maps == 4);
    for (unsigned i = 0; i < 3; ++i) {
        assert(shadow[i] == PAGE(i + 10) && pins[i + 10] == 1);
        pte(i, 0);
    }
    fail_batches = fail_unmaps = 1;
    assert(!sync_once());
    for (unsigned i = 0; i < 3; ++i) {
        assert(invalid[i] == (unsigned)(i != target));
        assert(shadow[i] == (i == target ? PAGE(i + 10) : UINT32_MAX));
    }
    assert(sync_once() && removals == 5);
    for (unsigned i = 0; i < 3; ++i) assert(invalid[i] == 1);
    assert(sync_once() && removals == 5 && maps == 4);
}

static void rebind(void)
{
    fresh();
    pte(1023, PRESENT(PAGE(9)));
    assert(sync_once());
    pte(1023, PRESENT(PAGE(11)));
    fail_va = VA(1023);
    fail_unmaps = 1;
    assert(!sync_once() && maps == 1 && invalid[1023] == 0 && shadow[1023] == PAGE(9));
    fail_maps = 1;
    assert(!sync_once() && invalid[1023] == 1 && shadow[1023] == UINT32_MAX);
    assert(!pins[11] && !g_pt_applied[INDEX][1023]);
    assert(nc_paging_fault(&kernel, UINT32_MAX));
    assert(nc_vm_phys(&vm, UINT32_MAX) == PAGE(12) - 1);
    assert(pins[11] == 1 && invalid[1023] == 1);
    pte(1023, PRESENT(PAGE(11)) | 2);
    assert(sync_once() && maps == 3 && invalid[1023] == 1);
}

static void change_target(void)
{
    fresh();
    pte(1, PRESENT(PAGE(6)));
    pte(2, PRESENT(PAGE(7)));
    fail_va = VA(2);
    fail_maps = 1;
    assert(!sync_once() && shadow[1] == PAGE(6));
    pde(PRESENT(ALT));
    write32(ALT + 4 * 3, PRESENT(PAGE(8)));
    fail_va = VA(3);
    fail_maps = 1;
    assert(!sync_once() && invalid[1] == 1 && !pins[7] && !pins[8]);
    pde(0);
    assert(sync_once() && !g_pending[INDEX]);
    pde(PRESENT(PT));
    assert(sync_once());
    pde(LARGE(BLOCK));
    fail_batches = 1;
    fail_va = VA(2);
    fail_unmaps = 1;
    assert(!sync_once() && shadow[1] == UINT32_MAX && shadow[2] == PAGE(7));
    pde(0);
    assert(sync_once() && shadow[2] == UINT32_MAX && !g_pending[INDEX]);
}

static void large_page(void)
{
    fresh();
    pde(LARGE(BLOCK));
    fail_va = BASE;
    fail_maps = 1;
    assert(!sync_once() && !g_pd_applied[INDEX] && !pins[1024]);
    assert(sync_once() && shadow[0] == BLOCK && shadow[1023] == 2 * BLOCK - NC_PAGE);
    assert(sync_once() && maps == 2);
    pde(LARGE(2 * BLOCK));
    fail_batches = 1;
    assert(!sync_once() && shadow[0] == BLOCK && shadow[1023] == 2 * BLOCK - NC_PAGE);
    assert(!invalid[0] && g_pd_applied[INDEX] == LARGE(BLOCK));
    fail_maps = 1;
    assert(!sync_once() && invalid[0] == 1 && shadow[0] == UINT32_MAX);
    assert(!g_pd_applied[INDEX] && !pins[2048]);
    assert(sync_once() && pins[2048] == 1);
    pde(PRESENT(PT));
    pte(3, PRESENT(PAGE(20)));
    assert(sync_once() && shadow[3] == PAGE(20) && invalid[1023] == 2);
    pde(LARGE(BLOCK));
    assert(sync_once() && invalid[3] == 3 && shadow[3] == BLOCK + PAGE(3));
}

static void unsupported_pfns(void)
{
    fresh();
    pte(0, PRESENT(PAGE(8)));
    assert(sync_once());
    pte(0, PRESENT(RAM));
    assert(sync_once() && shadow[0] == UINT32_MAX && invalid[0] == 1 && maps == 1);
    pde(LARGE(RAM));
    assert(sync_once() && !g_pd_applied[INDEX]);
    pde(PRESENT(RAM));
    assert(sync_once() && !g_pd_applied[INDEX]);
}

static void retry_and_snapshot(void)
{
    fresh();
    NcBuf b = {0};
    NcRd r = {false};
    fail_alloc = true;
    assert(!sync_once() && !g_pd_applied[INDEX]);
    fail_alloc = false;
    fail_va = VA(8);
    fail_maps = 1;
    pte(8, PRESENT(PAGE(15)));
    assert(nc_paging_flush(&kernel) && maps == 2 && pins[15] == 1);
    assert(nc_page_state_save(&b) && b.records == 2);
    pte(8, 0);
    fail_unmaps = 2;
    assert(!nc_paging_flush(&kernel) && g_pending[INDEX]);
    assert(!invalid[8] && shadow[8] == PAGE(15));
    assert(!nc_page_state_save(&b) && b.records == 2);
    pte(8, PRESENT(PAGE(15)));
    assert(nc_page_state_load(&r, 1));
    assert(nc_paging_flush(&kernel) && maps == 2 && !g_pending[INDEX]);
    pte(8, 0);
    assert(nc_paging_flush(&kernel) && invalid[8] == 1);
    pte(8, PRESENT(PAGE(20)));
    fail_maps = 2;
    assert(!nc_paging_fault(&kernel, VA(8)) && !pins[20]);
    assert(!nc_page_state_save(&b));
    assert(nc_paging_fault(&kernel, VA(8)) && pins[20] == 1);
    assert(nc_page_state_save(&b) && b.records == 4);
}

int main(void)
{
#ifndef _WIN32
    if (sysconf(_SC_PAGESIZE) != NC_PAGE) {
        fprintf(stderr, "requires a 4 KiB host for this real mapping test\n");
        return 77;
    }
    char name[] = "fex-test-XXXXXX";
    fd = mkstemp(name);
    assert(fd >= 0);
    assert(unlink(name) == 0 && ftruncate(fd, RAM) == 0);
    window = mmap(NULL, BLOCK, PROT_NONE, MAP_ANONYMOUS | MAP_PRIVATE, -1, 0);
    assert(window != MAP_FAILED);
#endif
    recursive_directory();
    puts("PASS recursive directory and access before flush");
    for (unsigned i = 0; i < 3; ++i) batch_failures(i);
    puts("PASS mapping/unmap failures: first, middle, last");
    rebind();
    puts("PASS rebind, 4 GiB boundary, unchanged mapping");
    change_target();
    puts("PASS table changes while pending and partial drop");
    large_page();
    puts("PASS large page failure, retry and transitions");
    unsupported_pfns();
    puts("PASS unsupported RAM ranges");
    retry_and_snapshot();
    puts("PASS transient/persistent failures and PAGE records");
    free(g_pt_applied[INDEX]);
#ifndef _WIN32
    assert(munmap(window, BLOCK) == 0 && close(fd) == 0);
    puts("PASS file-backed mmap");
#endif
    return 0;
}
