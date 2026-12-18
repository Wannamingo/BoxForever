/*
 * hakuX native core — guest memory.
 */
#include "native/core/vm.h"
#include "hw/xbox/hle/uma/uma.h"

#include <dlfcn.h>

#include <errno.h>
#include <stdlib.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifndef MFD_CLOEXEC
#define MFD_CLOEXEC 1u
#endif

#define NC_GUARD (64u * 1024u)

static int memfd(const char *name)
{
    return (int)syscall(__NR_memfd_create, name, MFD_CLOEXEC);
}

void nc_vm_reserve_gpu_padding(NcVm *vm)
{
    if (vm->ram_size > NC_RAM_RETAIL) {
        const uint32_t first = (vm->ram_size - NC_GPU_INSTANCE_PADDING) / NC_PAGE;
        memset(vm->page_used + first, 1, NC_GPU_INSTANCE_PADDING / NC_PAGE);
    }
}

bool nc_vm_init(NcVm *vm, uint32_t ram_size)
{
    memset(vm, 0, sizeof(*vm));
    vm->ram_fd = -1;

    /* 4 GiB of guest address space with PROT_NONE guards on both sides. */
    vm->reservation_len = (1ull << 32) + 2 * NC_GUARD;
    void *r = mmap(NULL, vm->reservation_len, PROT_NONE,
                   MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
    if (r == MAP_FAILED) {
        nc_log("hakuX-native", "vm: reserve failed: %s", strerror(errno));
        return false;
    }
    vm->reservation = r;
    vm->base = (uint8_t *)r + NC_GUARD;

    /* Guest RAM is an AHB's memory when the platform gives its fd (the
     * GPU imports the same buffer: vertices, uploads and readbacks in place,
     * as UMA allows), else a memfd. NC_RAM_MEMFD=1: the memfd (A/B). */
    const char *mf = getenv("NC_RAM_MEMFD");
    vm->ram_fd = mf && atoi(mf) ? -1 : hle_uma_ram_fd(ram_size);
    if (vm->ram_fd < 0) {
        vm->ram_fd = memfd("hakux-ram");
        if (vm->ram_fd < 0 || ftruncate(vm->ram_fd, ram_size) != 0) {
            nc_log("hakuX-native", "vm: guest RAM memfd failed: %s", strerror(errno));
            return false;
        }
    }
    vm->ram_size = ram_size;
    vm->page_used = calloc(ram_size / NC_PAGE, 1);
    vm->pte = calloc((1ull << 32) / NC_PAGE, sizeof(uint32_t));
    vm->rmap = calloc(ram_size / NC_PAGE, sizeof(uint32_t));
    /* Stable for the lifetime of this VM. Reserve tracking and access
     * bits together, before publishing any guest views. */
    vm->wp = calloc(ram_size / NC_PAGE, 2);
    vm->pin = calloc(ram_size / NC_PAGE, 1);
    if (!vm->page_used || !vm->pte || !vm->rmap || !vm->wp || !vm->pin) {
        return false;
    }

    vm->noaccess = vm->wp + ram_size / NC_PAGE;

    /* Host code's own view of RAM, outside the guest's address space: never
     * write-protected (dirty tracking applies to guest accesses). */
    void *phys = mmap(NULL, ram_size, PROT_READ | PROT_WRITE, MAP_SHARED, vm->ram_fd, 0);
    if (phys == MAP_FAILED) {
        nc_log("hakuX-native", "vm: RAM view failed: %s", strerror(errno));
        return false;
    }
    vm->phys = phys;

    /* The contiguous window: VA 0x80000000 + pa for all of RAM. And the
     * NV2A's BAR1 aperture at 0xF0000000, another view of RAM, where D3D's
     * tiled locks point (D3DLOCK_TILED). */
    if (!nc_vm_map(vm, NC_CONTIG_WINDOW, 0, ram_size) || !nc_vm_map(vm, NC_GPU_WINDOW, 0, ram_size)) {
        return false;
    }
    vm->ram = vm->base + NC_CONTIG_WINDOW;

    /* Physical memory below the kernel image (0x10000) is never handed out,
     * as on the Xbox: devices whose DMA pointers the title hasn't set yet
     * (the APU's notifiers and FE writes, for one) write near address 0. */
    nc_vm_claim_phys(vm, 0, 0x10000);
    /* With expanded RAM, D3D's push DMA excludes the upper GPU padding.
     * Reserve it before any contiguous allocation can prevent the later
     * instance-memory claim from reserving the range. */
    nc_vm_reserve_gpu_padding(vm);
    nc_log("hakuX-native", "vm: guest base %p, RAM %u MiB", (void *)vm->base, ram_size >> 20);
    return true;
}

static void begin_protection(NcVm *vm);
static void end_protection(NcVm *vm);

bool nc_vm_map(NcVm *vm, uint32_t va, uint32_t pa, uint32_t len)
{
    if ((va | pa | len) & (NC_PAGE - 1) || (uint64_t)pa + len > vm->ram_size ||
        (uint64_t)va + len > (1ull << 32)) {
        nc_log("hakuX-native", "vm: bad map va=%08x pa=%08x len=%x", va, pa, len);
        return false;
    }
    void *want = vm->base + va;
    /* Do not replace a VA between prot_views' reverse-map check and
     * mprotect. Publish the PTE and restore any guards in the same step. */
    begin_protection(vm);
    void *m = mmap(want, len, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_FIXED, vm->ram_fd, pa);
    if (m != want) {
        end_protection(vm);
        nc_log("hakuX-native", "vm: map va=%08x pa=%08x len=%x failed: %s", va, pa, len,
               strerror(errno));
        return false;
    }
    uint32_t conflict = 0, conflict_off = 0;
    const bool window = va == NC_CONTIG_WINDOW || va == NC_GPU_WINDOW;
    for (uint32_t off = 0; off < len; off += NC_PAGE) {
        const uint32_t page = (pa + off) / NC_PAGE;
        const uint32_t old = vm->pte[(va + off) / NC_PAGE];
        if ((old & NC_PTE_VALID) && vm->rmap[old / NC_PAGE] == va + off) {
            vm->rmap[old / NC_PAGE] = 0;
        }
        vm->pte[(va + off) / NC_PAGE] = (pa + off) | NC_PTE_VALID;
        if (!window) {
            /* A page at a second address: two allocations sharing it corrupt each other. */
            const uint32_t prev = vm->rmap[page];
            if (prev && prev != va + off && vm->pte[prev / NC_PAGE] == ((pa + off) | NC_PTE_VALID)) {
                if (!conflict) {
                    conflict = prev;
                    conflict_off = off;
                }
            }
            vm->rmap[page] = va + off;
        }
        if (__atomic_load_n(&vm->noaccess[page], __ATOMIC_ACQUIRE)) {
            mprotect(vm->base + va + off, NC_PAGE, PROT_NONE); /* still no access (nc_vm_noaccess) */
        } else if (__atomic_load_n(&vm->wp[page], __ATOMIC_ACQUIRE) == NC_WP_CLEAN) {
            mprotect(vm->base + va + off, NC_PAGE, PROT_READ); /* still tracked */
        }
    }
    end_protection(vm);
    if (conflict) {
        static unsigned s_warned;
        if (__atomic_fetch_add(&s_warned, 1, __ATOMIC_RELAXED) < 16) {
            nc_log("hakuX-native", "vm: pa %08x mapped at %08x is mapped again at %08x",
                   pa + conflict_off, conflict, va + conflict_off);
        }
    }
    return true;
}

void (*nc_vm_write_hook)(uint32_t va, uint32_t len);
NcVmDma nc_vm_dma;

/* Pages [page, page + n)'s guest views (the contiguous and GPU windows, the
 * user mappings in rmap as runs of consecutive VAs): prot. */

static void prot_views(NcVm *vm, uint32_t page, uint32_t n, int prot)
{
    mprotect(vm->base + NC_CONTIG_WINDOW + page * NC_PAGE, (size_t)n * NC_PAGE, prot);
    mprotect(vm->base + NC_GPU_WINDOW + page * NC_PAGE, (size_t)n * NC_PAGE, prot);
    uint32_t run_va = 0, run_n = 0;
    for (uint32_t i = 0; i <= n; i++) {
        uint32_t va = 0;
        if (i < n) {
            va = vm->rmap[page + i];
            if (va && nc_vm_phys(vm, va) != (page + i) * NC_PAGE) {
                va = 0;
            }
        }
        if (run_n && va && va == run_va + run_n * NC_PAGE) {
            run_n++;
            continue;
        }
        if (run_n) {
            mprotect(vm->base + run_va, (size_t)run_n * NC_PAGE, prot);
        }
        run_va = va;
        run_n = va ? 1 : 0;
    }
}

/* A GPU clean can publish CLEAN, lose the CPU's first write, then
 * finish applying read-only protection to already-dirty pages. Order
 * each change across all aliases, including restoration after readback.
 * The synchronous guest fault path can also enter here. Keep this
 * section limited to host metadata, mmap and mprotect: no guest loads or
 * stores, HLE calls, logging, allocation, or waits for GPU work. */
static void begin_protection(NcVm *vm)
{
    while (__atomic_exchange_n(&vm->protection_lock, 1, __ATOMIC_ACQUIRE)) {
        while (__atomic_load_n(&vm->protection_lock, __ATOMIC_RELAXED)) {
#if defined(__aarch64__)
            __asm__ volatile("yield");
#endif
        }
    }
}

static void end_protection(NcVm *vm)
{
    __atomic_store_n(&vm->protection_lock, 0, __ATOMIC_RELEASE);
}

void nc_vm_protect_pages(NcVm *vm, uint32_t pa, uint32_t n, bool ro)
{
    if (!n || (uint64_t)(pa / NC_PAGE) + n > vm->ram_size / NC_PAGE) {
        return;
    }
    const uint32_t page = pa / NC_PAGE;
    begin_protection(vm);
    const int prot = ro ? PROT_READ : PROT_READ | PROT_WRITE;
    /* The flag is set before the pages are protected and cleared after
     * they're writable again: a guest store that faults on another thread
     * meanwhile always finds its page marked (dirty.c takes the fault as a
     * tracking one), never protected and unmarked. */
    if (ro) {
        for (uint32_t i = 0; i < n; i++) {
            __atomic_store_n(&vm->wp[page + i], NC_WP_CLEAN, __ATOMIC_RELEASE);
        }
    }
    /* Never open a no-access page even momentarily. A single run
     * still covers the common case of an entirely accessible range. */
    uint32_t first = 0;
    for (uint32_t i = 0; i < n; ++i) {
        if (__atomic_load_n(&vm->noaccess[page + i], __ATOMIC_ACQUIRE)) {
            if (i > first) {
                prot_views(vm, page + first, i - first, prot);
            }
            first = i + 1;
        }
    }
    if (first < n) {
        prot_views(vm, page + first, n - first, prot);
    }
    /* Keep a final check for guards published during alias changes. */
    for (uint32_t i = 0; i < n; ++i) {
        if (__atomic_load_n(&vm->noaccess[page + i], __ATOMIC_ACQUIRE)) {
            prot_views(vm, page + i, 1, PROT_NONE);
        }
    }
    if (!ro) {
        for (uint32_t i = 0; i < n; i++) {
            __atomic_store_n(&vm->wp[page + i], 0, __ATOMIC_RELEASE);
        }
    }
    end_protection(vm);
}

void nc_vm_noaccess(NcVm *vm, uint32_t pa, uint32_t n, bool on)
{
    const uint32_t page = pa / NC_PAGE;
    if (!n || (uint64_t)page + n > vm->ram_size / NC_PAGE) {
        return;
    }
    begin_protection(vm);
    if (on) {
        /* marked first: a fault meanwhile finds its page marked */
        for (uint32_t i = 0; i < n; i++) {
            __atomic_store_n(&vm->noaccess[page + i], 1, __ATOMIC_RELEASE);
        }
        prot_views(vm, page, n, PROT_NONE);
        end_protection(vm);
        return;
    }
    /* back to what write tracking wants, in runs of the same */
    for (uint32_t i = 0; i < n;) {
        const uint8_t wp = __atomic_load_n(&vm->wp[page + i], __ATOMIC_ACQUIRE);
        uint32_t k = 1;
        while (i + k < n && __atomic_load_n(&vm->wp[page + i + k], __ATOMIC_ACQUIRE) == wp) {
            k++;
        }
        prot_views(vm, page + i, k, wp == NC_WP_CLEAN ? PROT_READ : PROT_READ | PROT_WRITE);
        i += k;
    }
    for (uint32_t i = 0; i < n; i++) {
        __atomic_store_n(&vm->noaccess[page + i], 0, __ATOMIC_RELEASE);
    }
    end_protection(vm);
}

bool nc_vm_noaccess_has(NcVm *vm, uint32_t pa)
{
    return pa < vm->ram_size && __atomic_load_n(&vm->noaccess[pa / NC_PAGE], __ATOMIC_ACQUIRE);
}

void nc_vm_protect_page(NcVm *vm, uint32_t pa, bool ro)
{
    nc_vm_protect_pages(vm, pa & ~(NC_PAGE - 1), 1, ro);
}

bool nc_vm_unmap(NcVm *vm, uint32_t va, uint32_t len)
{
    if (!len || ((va | len) & (NC_PAGE - 1)) || (uint64_t)va + len > (1ull << 32)) {
        return false;
    }
    void *want = vm->base + va;
    begin_protection(vm);
    if (mmap(want, len, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED | MAP_NORESERVE, -1,
             0) != want) {
        end_protection(vm);
        return false;
    }
    for (uint32_t off = 0; off < len; off += NC_PAGE) {
        const uint32_t e = vm->pte[(va + off) / NC_PAGE];
        if ((e & NC_PTE_VALID) && vm->rmap[e / NC_PAGE] == va + off) {
            vm->rmap[e / NC_PAGE] = 0;
        }
        vm->pte[(va + off) / NC_PAGE] = 0;
    }
    end_protection(vm);
    return true;
}

/* A page an address still maps, handed out again: its owner and the new one
 * both write it (the new one zeroes it, mostly). Logged, the first 16, with
 * the caller as an offset in this library (llvm-addr2line). */
static void check_unmapped(const NcVm *vm, uint32_t p, uint32_t pages, void *ra)
{
    static unsigned warned;
    for (uint32_t i = 0; i < pages && warned < 16; i++) {
        const uint32_t va = vm->rmap[p + i];
        if (va && vm->pte[va / NC_PAGE] == (((p + i) * NC_PAGE) | NC_PTE_VALID)) {
            warned++;
            Dl_info di;
            const uintptr_t base = dladdr((void *)check_unmapped, &di) ? (uintptr_t)di.dli_fbase : 0;
            nc_log("hakuX-native", "vm: allocated pa %08x (of %u pages) while %08x still maps it, from +%lx",
                   (p + i) * NC_PAGE, pages, va, (unsigned long)((uintptr_t)ra - base));
        }
    }
}

/* Preserve the minimum one-page allocation for zero bytes. A rounded
 * length or lower bound at 4 GiB must not wrap to zero. Page counts fit
 * in 32 bits even for the full guest address space. */
static uint32_t allocation_pages(uint32_t len)
{
    return len ? (len - 1) / NC_PAGE + 1 : 1;
}

static uint32_t first_page(uint32_t lo, uint32_t step)
{
    const uint32_t page = (uint32_t)(((uint64_t)lo + NC_PAGE - 1) / NC_PAGE);
    return nc_align_up(page, step);
}

uint32_t nc_vm_alloc_phys_ex(NcVm *vm, uint32_t len, uint32_t lo, uint32_t hi, uint32_t align,
                             bool top_down)
{
    const uint32_t pages = allocation_pages(len);
    const uint32_t step = (align > NC_PAGE ? align : NC_PAGE) / NC_PAGE;
    const uint32_t first = first_page(lo, step);
    const uint32_t last = (hi && hi < vm->ram_size ? hi : vm->ram_size) / NC_PAGE;
    if (last < pages || first > last - pages) {
        return UINT32_MAX;
    }
    const uint32_t top = (last - pages) / step * step;
    /* A window [p, p + pages) that meets a used page u fails, and so does
     * every other window over u: the next candidate is the first past u
     * (bottom-up) or the last that ends at u (top-down), not the next step.
     * Stepping one alignment at a time rescanned the run for every start:
     * The Warriors sizes its heap with ~2000 requests larger than the free
     * run, ~13 ms each that way. */
    uint32_t p = top_down ? top : first;
    for (;;) {
        if (p < first || p > top) {
            return UINT32_MAX;
        }
        uint32_t run = 0;
        while (run < pages && !vm->page_used[p + run]) {
            run++;
        }
        if (run == pages) {
            check_unmapped(vm, p, pages, __builtin_return_address(0));
            memset(vm->page_used + p, 1, pages);
            return p * NC_PAGE;
        }
        const uint32_t u = p + run;     /* the used page */
        if (top_down) {
            if (u < pages) {
                return UINT32_MAX;
            }
            const uint32_t q = (u - pages) / step * step;
            if (q >= p) {               /* (can't happen: u < p + pages) */
                return UINT32_MAX;
            }
            p = q;
        } else {
            p = (u + 1 + step - 1) / step * step;
        }
    }
}

static uint32_t free_pages(const NcVm *vm);

void nc_vm_free_phys(NcVm *vm, uint32_t pa, uint32_t len)
{
    const uint32_t pages = nc_align_up(len, NC_PAGE) / NC_PAGE;
    if ((uint64_t)pa + (uint64_t)pages * NC_PAGE <= vm->ram_size) {
        for (uint32_t p = pa / NC_PAGE; p < pa / NC_PAGE + pages; p++) {
            /* A page freed while an address still maps it is handed out twice. */
            const uint32_t va = vm->rmap[p];
            if (va && vm->pte[va / NC_PAGE] == ((p * NC_PAGE) | NC_PTE_VALID)) {
                static unsigned s_warned;
                if (s_warned++ < 16) {
                    nc_log("hakuX-native", "vm: pa %08x freed while %08x still maps it", p * NC_PAGE, va);
                }
            }
        }
        memset(vm->page_used + pa / NC_PAGE, 0, pages);
        memset(vm->pin + pa / NC_PAGE, 0, pages);
        if (vm->ram_size > NC_RAM_RETAIL && pa + pages * NC_PAGE > vm->ram_size - NC_GPU_INSTANCE_PADDING) {
            nc_vm_reserve_gpu_padding(vm);
        }
    }
}

void nc_vm_pin(NcVm *vm, uint32_t pa, bool known, int lock)
{
    if (pa >= vm->ram_size) {
        return;
    }
    uint8_t *p = &vm->pin[pa / NC_PAGE];
    const unsigned count = *p & 0x7Fu;
    if (lock > 0 && count < 0x7F) {
        *p = (uint8_t)((*p & NC_PIN_KNOWN) | (count + 1));
    } else if (lock < 0 && count) {
        *p = (uint8_t)((*p & NC_PIN_KNOWN) | (count - 1));
    }
    if (known) {
        *p |= NC_PIN_KNOWN;
    }
}

/* A used page that can move: mapped at exactly the one VA its reverse map
 * names, not pinned, with guest access (without it, its RAM is older than
 * what the HLE puts there at the next access: nc_vm_noaccess). Tracked
 * pages move too (relocate). */
static bool movable(const NcVm *vm, uint32_t p)
{
    const uint32_t va = vm->rmap[p];
    return va && !vm->pin[p] && !__atomic_load_n(&vm->noaccess[p], __ATOMIC_ACQUIRE) && vm->pte[va / NC_PAGE] == ((p * NC_PAGE) | NC_PTE_VALID);
}

/* A free page a moved one can go to: one without guest access may still get
 * what the HLE owes it. */
static bool takes_move(const NcVm *vm, uint32_t p)
{
    return !vm->page_used[p] && !__atomic_load_n(&vm->noaccess[p], __ATOMIC_ACQUIRE);
}

/* Movable page q's contents, and the VA mapping it, to free page `to`.
 * Write tracking follows physical pages, freed ones too, and the HLE knows
 * them by physical address: GPU work may still read either page in place,
 * and what the HLE saw in them is neither page's contents from here on (q
 * goes to the new block, `to` holds the VA's page). A tracked one waits for
 * that GPU work, and both are reported written: dirty, untracked. Copied
 * unreported, a page took over the tracking of what `to` held, faulted as
 * the guest wrote it and never moved again: Project Gotham Racing 2's
 * image pages, moved out of earlier blocks' way onto freed textures,
 * left no window for its attract replay's 20 MiB. */
static bool relocate(NcVm *vm, uint32_t q, uint32_t to)
{
    const bool tracked = __atomic_load_n(&vm->wp[q], __ATOMIC_ACQUIRE) ||
                         __atomic_load_n(&vm->wp[to], __ATOMIC_ACQUIRE);
    if (tracked && nc_vm_dma.fence) {
        const uint64_t a = nc_vm_dma.fence(q * NC_PAGE, NC_PAGE), b = nc_vm_dma.fence(to * NC_PAGE, NC_PAGE);
        nc_vm_dma.wait(a > b ? a : b);
    }
    const uint32_t va = vm->rmap[q];
    memcpy(vm->ram + (size_t)to * NC_PAGE, vm->ram + (size_t)q * NC_PAGE, NC_PAGE);
    vm->page_used[to] = 1;
    if (!nc_vm_map(vm, va, to * NC_PAGE, NC_PAGE)) {
        vm->page_used[to] = 0;
        return false;
    }
    /* nc_vm_map retired the previous reverse mapping under the guard. */
    vm->page_used[q] = 0;
    if (tracked && nc_vm_dma.wrote) {
        nc_vm_dma.wrote(q * NC_PAGE, NC_PAGE);
        nc_vm_dma.wrote(to * NC_PAGE, NC_PAGE);
    }
    return true;
}

uint32_t nc_vm_alloc_phys_compact(NcVm *vm, uint32_t len, uint32_t lo, uint32_t hi, uint32_t align, uint32_t *moved)
{
    *moved = 0;
    const uint32_t pages = allocation_pages(len);
    const uint32_t step = (align > NC_PAGE ? align : NC_PAGE) / NC_PAGE;
    const uint32_t first = first_page(lo, step);
    const uint32_t last = (hi && hi < vm->ram_size ? hi : vm->ram_size) / NC_PAGE;
    if (last < pages || first > last - pages) {
        return UINT32_MAX;
    }
    if (free_pages(vm) < pages) {
        return UINT32_MAX;
    }
    /* The window needing the fewest moves, the highest of equals. */
    uint32_t best = UINT32_MAX, best_used = UINT32_MAX;
    for (int64_t s = (int64_t)((last - pages) / step * step); s >= first; s -= step) {
        uint32_t used = 0;
        bool ok = true;
        for (uint32_t i = 0; i < pages && ok; i++) {
            const uint32_t p = (uint32_t)s + i;
            if (vm->page_used[p]) {
                ok = movable(vm, p);
                used++;
            }
        }
        if (ok && used < best_used) {
            best = (uint32_t)s;
            best_used = used;
            if (!used) {
                break; /* highest free window, no relocation can improve it */
            }
        }
    }
    if (best == UINT32_MAX) {
        return UINT32_MAX;
    }
    /* Each used page goes to the lowest free page outside the window, anywhere
     * in RAM: the range bounds the new block, not the virtual pages moved out
     * of its way (a 16 MiB bound ran the search to page `last`, in use, and
     * mapped two addresses onto it: Blinx's model data). */
    const uint32_t ram_pages = vm->ram_size / NC_PAGE;
    uint32_t to = 0;
    for (uint32_t p = best; p < best + pages; p++) {
        if (!vm->page_used[p]) {
            continue;
        }
        while (to < ram_pages && (!takes_move(vm, to) || (to >= best && to < best + pages))) {
            to++;
        }
        if (to >= ram_pages || !relocate(vm, p, to)) {
            return UINT32_MAX;
        }
        (*moved)++;
    }
    memset(vm->page_used + best, 1, pages);
    return best * NC_PAGE;
}

/* As the Xbox kernel's MmAllocateContiguousMemory: the highest window in
 * [lo, hi) whose pages are free or can move, the ones that can moved to the
 * highest free pages outside it (below the top reserve while there are
 * any). What never moves (contiguous blocks, the kernel's own) packs at the
 * top of RAM, virtual memory below it, and what is free gathers in one run
 * at the bottom. Taking only free windows put such blocks under the virtual
 * pages (which take the highest free pages first), and once the memory
 * around them was freed they were stranded in the middle: Fable's new game
 * asks for 6.7 MiB with 15 MiB free, and a 56 KiB contiguous block and a
 * 24 KiB kernel block at 0x650000 left no window. */
uint32_t nc_vm_alloc_phys_top(NcVm *vm, uint32_t len, uint32_t lo, uint32_t hi, uint32_t align, uint32_t *moved)
{
    *moved = 0;
    const uint32_t pages = allocation_pages(len);
    const uint32_t step = (align > NC_PAGE ? align : NC_PAGE) / NC_PAGE;
    const uint32_t first = first_page(lo, step);
    const uint32_t last = (hi && hi < vm->ram_size ? hi : vm->ram_size) / NC_PAGE;
    if (last < pages || first > last - pages) {
        return UINT32_MAX;
    }
    /* A window over a page that can't move fails, and so does every other
     * window over it: the next candidate is the highest that ends below it,
     * so each page is looked at once. */
    uint32_t p = (last - pages) / step * step, used;
    for (;;) {
        if (p < first) {
            return UINT32_MAX;
        }
        uint32_t i = pages;
        used = 0;
        for (; i > 0; i--) {
            const uint32_t q = p + i - 1;
            if (vm->page_used[q]) {
                if (!movable(vm, q)) {
                    break;
                }
                used++;
            }
        }
        if (i == 0) {
            break;
        }
        const uint32_t u = p + i - 1;   /* the page that can't move */
        if (u < first + pages) {
            return UINT32_MAX;
        }
        p = (u - pages) / step * step;
    }
    if (used && free_pages(vm) < pages) {
        return UINT32_MAX;              /* nowhere to move them */
    }
    const uint32_t ram_pages = vm->ram_size / NC_PAGE;
    const uint32_t below = NC_TOP_RESERVE / NC_PAGE < ram_pages ? ram_pages - NC_TOP_RESERVE / NC_PAGE : ram_pages;
    int64_t to = below;
    bool reserve = false;
    for (uint32_t q = p; used && q < p + pages; q++) {
        if (!vm->page_used[q]) {
            continue;
        }
        for (;;) {
            if (--to < (reserve ? (int64_t)below : 0)) {
                if (reserve) {
                    return UINT32_MAX;
                }
                reserve = true;         /* then in the reserve */
                to = ram_pages;
                continue;
            }
            if (takes_move(vm, (uint32_t)to) && (to < p || to >= p + pages)) {
                break;
            }
        }
        if (!relocate(vm, q, (uint32_t)to)) {
            return UINT32_MAX;
        }
        (*moved)++;
    }
    check_unmapped(vm, p, pages, __builtin_return_address(0));
    memset(vm->page_used + p, 1, pages);
    return p * NC_PAGE;
}

bool nc_vm_claim_phys(NcVm *vm, uint32_t pa, uint32_t len)
{
    if ((pa | len) & (NC_PAGE - 1) || (uint64_t)pa + len > vm->ram_size) {
        return false;
    }
    for (uint32_t p = pa / NC_PAGE; p < (pa + len) / NC_PAGE; p++) {
        if (vm->page_used[p]) {
            return false;
        }
    }
    /* Claim only after the whole range has passed the conflict check. */
    memset(vm->page_used + pa / NC_PAGE, 1, len / NC_PAGE);
    return true;
}

/* The smallest free run in pages [first, last) of at least want pages
 * (the highest of equals): its first page, its length in *run. */
static uint32_t smallest_run(const NcVm *vm, uint32_t first, uint32_t last, uint32_t want, uint32_t *run)
{
    uint32_t best = UINT32_MAX, best_len = UINT32_MAX;
    for (uint32_t p = first; p < last;) {
        if (vm->page_used[p]) {
            p++;
            continue;
        }
        uint32_t q = p;
        while (q < last && !vm->page_used[q]) {
            q++;
        }
        if (q - p >= want && q - p <= best_len) {
            best = p;
            best_len = q - p;
        }
        p = q;
    }
    *run = best_len;
    return best;
}

/* Best fit: the smallest free run that holds it, so that small and
 * long-lived allocations (page tables) fill holes and leave the
 * large runs whole for MmAllocateContiguousMemory; from the top end of the
 * run, the highest of equals, so the kernel's own memory stays high (low RAM
 * is the title's: nc_vm_alloc_at; the pool's first range sits just above
 * the kernel, kernel.c POOL_BASE). */
uint32_t nc_vm_alloc_phys(NcVm *vm, uint32_t len, uint32_t lo, uint32_t hi)
{
    const uint32_t pages = allocation_pages(len);
    const uint32_t first = first_page(lo, 1), last = (hi < vm->ram_size ? hi : vm->ram_size) / NC_PAGE;
    uint32_t run;
    uint32_t p = smallest_run(vm, first, last, pages, &run);
    if (p == UINT32_MAX) {
        return UINT32_MAX;
    }
    p += run - pages;
    check_unmapped(vm, p, pages, __builtin_return_address(0));
    memset(vm->page_used + p, 1, pages);
    return p * NC_PAGE;
}

/* The kernel's own blocks of more than a page (large Ex blocks, pool chunks)
 * never move (they are reached through the contiguous window): placed as a
 * contiguous allocation (nc_vm_alloc_phys_top), below the top reserve if
 * they can. */
uint32_t nc_vm_alloc_phys_high(NcVm *vm, uint32_t len)
{
    uint32_t moved;
    const uint32_t pa = nc_vm_alloc_phys_top(vm, len, 0, vm->ram_size - NC_TOP_RESERVE, NC_PAGE, &moved);
    return pa != UINT32_MAX ? pa : nc_vm_alloc_phys_top(vm, len, 0, vm->ram_size, NC_PAGE, &moved);
}

static uint32_t free_pages(const NcVm *vm)
{
    uint32_t n = 0;
    for (uint32_t p = 0; p < vm->ram_size / NC_PAGE; p++) {
        n += !vm->page_used[p];
    }
    return n;
}

uint32_t nc_vm_free_bytes(const NcVm *vm)
{
    return free_pages(vm) * NC_PAGE;
}

void nc_vm_free_runs(const NcVm *vm, char *buf, size_t len)
{
    const uint32_t pages = vm->ram_size / NC_PAGE;
    uint32_t runs = 0, largest = 0;
    int n = 0;
    buf[0] = 0;
    for (uint32_t p = 0; p < pages;) {
        if (vm->page_used[p]) {
            p++;
            continue;
        }
        uint32_t q = p;
        while (q < pages && !vm->page_used[q]) {
            q++;
        }
        runs++;
        largest = q - p > largest ? q - p : largest;
        if (q - p >= 16 && n >= 0 && (size_t)n < len - 40) { /* runs of 64 KiB or more */
            n += snprintf(buf + n, len - (size_t)n, " %x+%uK", p * NC_PAGE, (q - p) * (NC_PAGE >> 10));
        }
        p = q;
    }
    if (n >= 0 && (size_t)n < len - 48) {
        snprintf(buf + n, len - (size_t)n, " | %u runs, largest %u KiB", runs, largest * (NC_PAGE >> 10));
    }
}

/* Zeroed pages at va. With pa_out the memory is one physical run; without,
 * any free pages back it: the highest free pages first, below the top
 * NC_TOP_RESERVE (the GPU's instance memory), so that virtual memory packs at
 * the top of RAM with the contiguous allocations (which also come from the
 * top) and what is free gathers in one run at the bottom (pages strewn over
 * RAM left Fable no 3.6 MiB run with 7 MiB free). Low RAM stays free for the
 * title, as on the Xbox: Halo asks for its game state at physical 0x61000,
 * just above the kernel, and 0x3A6000 (25 MiB in all) at start, after its
 * image, heap and stacks have their pages. */
bool nc_vm_alloc_at(NcVm *vm, uint32_t va, uint32_t len, uint32_t *pa_out)
{
    if ((va & (NC_PAGE - 1)) || len > vm->ram_size || (uint64_t)va + len > (1ull << 32)) {
        return false;
    }
    len = nc_align_up(len, NC_PAGE);
    const uint32_t ram_pages = vm->ram_size / NC_PAGE;
    /* The vCPU owns the allocator for this entire request. Once a free
     * run is consumed, resume immediately below it. Scan the reserve last. */
    const uint32_t reserve = NC_TOP_RESERVE / NC_PAGE < ram_pages ? NC_TOP_RESERVE / NC_PAGE : 0;
    uint32_t below = ram_pages - reserve, above = ram_pages;
    for (uint32_t done = 0; done < len;) {
        uint32_t piece = len - done, pa = UINT32_MAX;
        if (pa_out) {
            pa = nc_vm_alloc_phys(vm, piece, 0, vm->ram_size);
        } else {
            /* the highest free page below the reserve, else in it */
            uint32_t top = UINT32_MAX;
            while (below) {
                const uint32_t p = --below;
                if (!vm->page_used[p]) {
                    top = p;
                    break;
                }
            }
            while (top == UINT32_MAX && above > ram_pages - reserve) {
                const uint32_t p = --above;
                if (!vm->page_used[p]) {
                    top = p;
                }
            }
            if (top != UINT32_MAX) {
                uint32_t q = top + 1, p = top;   /* the run [p, q) down from it */
                while (p > 0 && !vm->page_used[p - 1] && (q - p) * NC_PAGE < piece) {
                    p--;
                }
                if (top < ram_pages - reserve) {
                    below = p;
                } else {
                    above = p;
                }
                piece = (q - p) * NC_PAGE;
                memset(vm->page_used + p, 1, q - p);
                pa = p * NC_PAGE;
            }
        }
        if (pa == UINT32_MAX || !nc_vm_map(vm, va + done, pa, piece)) {
            if (pa == UINT32_MAX) {
                nc_log("hakuX-native", "vm: out of physical memory for %u KiB at %08x (%u KiB free)", len >> 10, va,
                       free_pages(vm) * (NC_PAGE >> 10));
            } else {
                nc_vm_free_phys(vm, pa, piece);
            }
            for (uint32_t off = 0; off < done; off += NC_PAGE) {
                const uint32_t p = va + off;
                const uint32_t got = nc_vm_phys(vm, p);
                if (got == UINT32_MAX) {
                    continue;
                }
                /* Never recycle backing memory while its mapping is live. */
                if (nc_vm_unmap(vm, p, NC_PAGE)) {
                    nc_vm_free_phys(vm, got & ~(NC_PAGE - 1), NC_PAGE);
                } else {
                    nc_log("hakuX-native", "vm: rollback kept mapped page at %08x", p);
                }
            }
            return false;
        }
        memset(vm->ram + pa, 0, piece);
        if (pa_out) {
            *pa_out = pa;
        }
        done += piece;
    }
    return true;
}
