/*
 * hakuX native core — page tables for titles that keep their own.
 *
 * The core maps guest memory itself (core/vm.c) and titles never see page
 * tables, except one that reads CR3 and edits entries through the 0xF0000000
 * view of RAM, as Fable's pager does: it installs page tables for windows it
 * reserved and maps its pages into them, flushing with INVLPG or a CR3
 * reload. The page directory CR3 names starts empty (no 4 MiB present).
 * After each flush, what the title wrote is applied to the guest mapping:
 * present PTEs and 4 MiB PDEs map their pages, cleared ones unmap. Entries
 * are compared with the ones applied last, so a flush costs a scan of the
 * title's tables and the changed entries.
 *
 * Between flushes the CPU walks the tables on a TLB miss, and titles count
 * on it: Fable points a PDE at the page directory itself, so its page
 * tables appear as a 4 MiB window, adds a page table and reads its PTEs
 * through the window before any flush. A guest access to a page the guest
 * doesn't have first looks at the tables (nc_paging_fault).
 */
#include "native/kernel/kernel.h"
#include "native/kernel/invalidation_ranges.h"

#include <stdlib.h>

#define PTE_PRESENT 0x001u
#define PDE_LARGE   0x080u
#define LARGE_PAGE  0x400000u

static uint32_t g_pd_pa = UINT32_MAX;
static uint32_t g_pd_applied[1024];
static uint32_t *g_pt_applied[1024]; /* per present PDE: the PTEs applied */

uint32_t nc_paging_cr3(NcKernel *k)
{
    if (g_pd_pa == UINT32_MAX) {
        const uint32_t pa = nc_vm_alloc_phys(k->vm, NC_PAGE, 0, k->vm->ram_size);
        if (pa == UINT32_MAX) {
            nc_log("hakuX-native", "paging: no page for the page directory");
            return 0;
        }
        memset(k->vm->ram + pa, 0, NC_PAGE);
        g_pd_pa = pa;
        nc_log("hakuX-native", "paging: the title reads CR3; page directory at pa %08x", pa);
    }
    return g_pd_pa;
}

/* A failed unmap leaves the previous mapping live. Only invalidate code for
 * ranges that actually changed. A 4 MiB PDE is one mapping, never a set of
 * independently removed fragments. */
static bool unmap(NcKernel *k, uint32_t va, uint32_t len)
{
    if (!nc_vm_unmap(k->vm, va, len)) return false;
    nc_cpu_invalidate(k->cpu, va, len);
    return true;
}

static bool map_page(NcKernel *k, uint32_t va, uint32_t pa, uint32_t len)
{
    if (!nc_vm_map(k->vm, va, pa, len)) return false;
    for (uint32_t off = 0; off < len; off += NC_PAGE) {
        nc_vm_pin(k->vm, pa + off, true, 0);
    }
    return true;
}

/* On a failed batch retain only the PTEs that still have a mapping. */
static bool remove_run(NcKernel *k, uint32_t va, uint32_t *entries, unsigned count)
{
    if (unmap(k, va, count * NC_PAGE)) {
        memset(entries, 0, count * sizeof(*entries));
        return true;
    }
    if (count == 1) return false;
    bool ok = true;
    for (unsigned j = 0; j < count; ++j) {
        if (unmap(k, va + j * NC_PAGE, NC_PAGE)) entries[j] = 0;
        else ok = false;
    }
    return ok;
}

/* A partial table has no published directory entry. Its shadow PTEs still
 * describe exactly what is mapped, even if the guest edits the PDE again. */
static bool g_pending[1024];

static bool apply_pde(NcKernel *k, unsigned i)
{
    const uint8_t *ram = k->vm->ram;
    const uint32_t pde = nc_rd32(ram + g_pd_pa + 4 * i);
    const uint32_t old = g_pd_applied[i];
    if (!(pde & PTE_PRESENT) && !(old & PTE_PRESENT) && !g_pending[i]) return true;

    const uint32_t base = i << 22;
    const bool present = (pde & PTE_PRESENT) != 0;
    const bool large = present && (pde & PDE_LARGE);
    const uint32_t pa = pde & (large ? 0xFFC00000u : ~0xFFFu);
    /* Only RAM belongs to this mapper. Leave device and out-of-range PFNs
     * unmapped, as before, without advertising a successful mapping. */
    const bool valid = present && (uint64_t)pa + (large ? LARGE_PAGE : NC_PAGE) <= k->vm->ram_size;
    if ((old & (PTE_PRESENT | PDE_LARGE)) == (PTE_PRESENT | PDE_LARGE)) {
        if (old == pde && valid) return true;
        if (!unmap(k, base, LARGE_PAGE)) return false;
    }
    g_pd_applied[i] = 0;
    uint32_t *applied = g_pt_applied[i];
    if (!valid || large) {
        if (applied) {
            for (unsigned j = 0; j < 1024;) {
                const unsigned end = nc_present_run(applied, j);
                if (end == j) {
                    ++j;
                    continue;
                }
                if (!remove_run(k, base + j * NC_PAGE, applied + j, end - j)) return false;
                j = end;
            }
        }
        if (!valid) return true;
        if (!map_page(k, base, pa, LARGE_PAGE)) return false;
    } else {
        if (!applied) {
            applied = calloc(1024, sizeof(*applied));
            if (!applied) return false;
            g_pt_applied[i] = applied;
        }
        /* Compare actual mappings even when the table itself moved. A
         * rebind is two steps: a failed replacement leaves a genuine hole. */
        const uint8_t *table = ram + pa;
        for (unsigned j = 0; j < 1024; ++j) {
            const uint32_t pte = nc_rd32(table + 4 * j);
            if (pte == applied[j]) continue;
            const uint32_t va = base + j * NC_PAGE;
            const uint32_t phys = pte & ~0xFFFu;
            if (!(pte & PTE_PRESENT) || (uint64_t)phys + NC_PAGE > k->vm->ram_size) {
                if (!(applied[j] & PTE_PRESENT)) continue;
                unsigned end = j + 1;
                while (end < 1024 && (applied[end] & PTE_PRESENT) &&
                       !(nc_rd32(table + 4 * end) & PTE_PRESENT)) ++end;
                if (!remove_run(k, va, applied + j, end - j)) return false;
                j = end - 1;
                continue;
            }
            if ((applied[j] & PTE_PRESENT) && ((applied[j] ^ pte) & ~0xFFFu)) {
                if (!remove_run(k, va, applied + j, 1)) return false;
            }
            if (!(applied[j] & PTE_PRESENT) && !map_page(k, va, phys, NC_PAGE)) return false;
            applied[j] = pte;
        }
    }
    g_pd_applied[i] = pde;
    return true;
}

static bool sync_pde(NcKernel *k, unsigned i)
{
    bool ok = apply_pde(k, i);
    g_pending[i] = !ok;
    return ok;
}

/* Retry transient host errors once, without redoing completed mappings.
 * Do not retire a flush instruction with stale translations on failure. */
bool nc_paging_flush(NcKernel *k)
{
    if (g_pd_pa == UINT32_MAX) return true;
    for (unsigned i = 0; i < 1024; ++i) {
        if (!sync_pde(k, i) && !sync_pde(k, i)) {
            nc_log("hakuX-native", "paging: cannot synchronize PDE %u", i);
            return false;
        }
    }
    return true;
}

bool nc_paging_fault(NcKernel *k, uint32_t va)
{
    if (g_pd_pa == UINT32_MAX) return false;
    const unsigned i = va >> 22;
    if (!sync_pde(k, i) && !sync_pde(k, i)) return false;
    return nc_vm_phys(k->vm, va) != UINT32_MAX;
}

/* ---------------------------------------------------------- savestates */

typedef struct NcPagingState {
    uint32_t pd_pa;
    uint32_t pd_applied[1024];
    uint32_t ntables;
} NcPagingState;

typedef struct NcPagingTable {
    uint32_t pde;
    uint32_t pte[1024];
} NcPagingTable;

#define NC_DEF_SECTION PAGE
#define NC_DEF_FILE "native/state/paging.def"
#include "native/state/def.h"
#include "native/state/sections.h"

bool nc_page_state_save(NcBuf *b)
{
    static NcPagingState st;
    st.pd_pa = g_pd_pa;
    memcpy(st.pd_applied, g_pd_applied, sizeof(st.pd_applied));
    st.ntables = 0;
    for (unsigned i = 0; i < 1024; i++) {
        if (g_pending[i]) {
            nc_log("hakuX-native", "paging: not saving incomplete PDE %u", i);
            return false;
        }
        st.ntables += g_pt_applied[i] != NULL;
    }
    nc_rec_put(b, &nc_rec_NcPagingState, &st);
    for (unsigned i = 0; i < 1024; i++) {
        if (g_pt_applied[i]) {
            static NcPagingTable t;
            t.pde = i;
            memcpy(t.pte, g_pt_applied[i], sizeof(t.pte));
            nc_rec_put(b, &nc_rec_NcPagingTable, &t);
        }
    }
    return true;
}

bool nc_page_state_load(NcRd *r, unsigned v)
{
    static NcPagingState st;
    memset(&st, 0, sizeof(st));
    st.pd_pa = UINT32_MAX;
    nc_rec_get(r, &nc_rec_NcPagingState, &st, v);
    if (st.ntables > 1024) {
        return false;
    }
    for (unsigned i = 0; i < 1024; i++) {
        free(g_pt_applied[i]);
        g_pt_applied[i] = NULL;
    }
    g_pd_pa = st.pd_pa;
    memcpy(g_pd_applied, st.pd_applied, sizeof(g_pd_applied));
    for (unsigned n = 0; n < st.ntables; n++) {
        static NcPagingTable t;
        memset(&t, 0, sizeof(t));
        nc_rec_get(r, &nc_rec_NcPagingTable, &t, v);
        if (t.pde >= 1024 || g_pt_applied[t.pde]) {
            return false;
        }
        g_pt_applied[t.pde] = malloc(sizeof(t.pte));
        if (!g_pt_applied[t.pde]) {
            return false;
        }
        memcpy(g_pt_applied[t.pde], t.pte, sizeof(t.pte));
    }
    if (r->fail) return false;
    memset(g_pending, 0, sizeof(g_pending));
    return true;
}
