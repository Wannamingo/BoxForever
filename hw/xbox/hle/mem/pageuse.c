/*
 * hakuX HLE GPU — the page-use table (pageuse.h).
 */
#include "hw/xbox/hle/mem/pageuse.h"

enum { PAGE_BYTES = 1u << HLE_PAGE_SHIFT, WORDS_PER_PAGE = PAGE_BYTES / 4 };

struct HlePageUseRange {
    uint64_t words[WORDS_PER_PAGE / 64];
    bool full;                 /* a whole-page read or a writeback may still be pending */
};

bool hle_pageuse_init(HlePageUse *p, uint64_t ram_bytes)
{
    memset(p, 0, sizeof(*p));
    p->npages = (uint32_t)(ram_bytes >> HLE_PAGE_SHIFT);
    p->v = calloc(p->npages ? p->npages : 1, sizeof(uint64_t));
    return p->v != NULL;
}

void hle_pageuse_fini(HlePageUse *p)
{
    free(p->reads);
    free(p->v);
    memset(p, 0, sizeof(*p));
}

bool hle_pageuse_track_ranges(HlePageUse *p)
{
    if (!p->reads && !p->max) {
        p->reads = calloc(p->npages, sizeof(*p->reads));
    }
    return p->reads != NULL;
}

static uint64_t word_mask(unsigned lo, unsigned hi, unsigned block)
{
    const unsigned start = lo > block ? lo - block : 0;
    const unsigned end = hi - block < 63 ? hi - block : 63;
    return (UINT64_MAX << start) & (UINT64_MAX >> (63 - end));
}

static void mark(HlePageUse *p, uint32_t pa, uint32_t len, uint64_t value,
                 uint64_t completed, bool read)
{
    if (!len) {
        return;
    }
    uint64_t first = pa >> HLE_PAGE_SHIFT;
    const uint64_t end = (uint64_t)pa + len - 1;
    uint64_t last = end >> HLE_PAGE_SHIFT;
    for (uint64_t i = first; i <= last && i < p->npages; i++) {
        if (p->reads) {
            HlePageUseRange *r = &p->reads[i];
            if (p->v[i] <= completed) {
                memset(r, 0, sizeof(*r));
            }
            unsigned lo = i == first ? (pa & (PAGE_BYTES - 1)) / 4 : 0;
            unsigned hi = i == last ? (end & (PAGE_BYTES - 1)) / 4 : WORDS_PER_PAGE - 1;
            if (!read || (lo == 0 && hi == WORDS_PER_PAGE - 1)) {
                r->full = true;
            }
            if (!r->full) {
                for (unsigned j = lo / 64; j <= hi / 64; j++) {
                    r->words[j] |= word_mask(lo, hi, 64 * j);
                }
            }
        }
        if (p->v[i] < value) {
            p->v[i] = value;
        }
    }
    if (p->max < value) {
        p->max = value;
    }
}

void hle_pageuse_mark(HlePageUse *p, uint32_t pa, uint32_t len, uint64_t value)
{
    mark(p, pa, len, value, 0, false);
}

void hle_pageuse_mark_read(HlePageUse *p, uint32_t pa, uint32_t len, uint64_t value,
                          uint64_t completed)
{
    mark(p, pa, len, value, completed, true);
}

uint64_t hle_pageuse_get(const HlePageUse *p, uint32_t pa, uint32_t len)
{
    uint64_t m = 0;
    if (!len) {
        return 0;
    }
    uint64_t first = pa >> HLE_PAGE_SHIFT;
    uint64_t last = ((uint64_t)pa + len - 1) >> HLE_PAGE_SHIFT;
    for (uint64_t i = first; i <= last && i < p->npages; i++) {
        if (p->v[i] > m) {
            m = p->v[i];
        }
    }
    return m;
}

uint64_t hle_pageuse_get_range(const HlePageUse *p, uint32_t pa, uint32_t len, uint64_t completed)
{
    if (!p->reads || !len) {
        return hle_pageuse_get(p, pa, len);
    }
    const uint64_t end = (uint64_t)pa + len - 1;
    const uint64_t first = pa >> HLE_PAGE_SHIFT, last = end >> HLE_PAGE_SHIFT;
    uint64_t value = completed;
    for (uint64_t i = first; i <= last && i < p->npages; i++) {
        if (p->v[i] <= value) {
            continue;
        }
        const HlePageUseRange *r = &p->reads[i];
        const unsigned lo = i == first ? (pa & (PAGE_BYTES - 1)) / 4 : 0;
        const unsigned hi = i == last ? (end & (PAGE_BYTES - 1)) / 4 : WORDS_PER_PAGE - 1;
        if (r->full) {
            value = p->v[i];
            continue;
        }
        for (unsigned j = lo / 64; j <= hi / 64; j++) {
            if (r->words[j] & word_mask(lo, hi, 64 * j)) {
                value = p->v[i];
                break;
            }
        }
    }
    return value > completed ? value : 0;
}
