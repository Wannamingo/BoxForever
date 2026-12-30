#include "native/kernel/invalidation_ranges.h"
#include "hle_test.h"

static void test_unordered_sites(void)
{
    NcCodeSpan spans[64];
    unsigned n = nc_add_site(spans, 0, 0x1fff);
    n = nc_add_site(spans, n, 0x2000);
    n = nc_add_site(spans, n, 0x1000);
    n = nc_add_site(spans, n, 0x1042);
    n = nc_add_site(spans, n, 0x2000);
    HT_EQ_U32(n, 2);
    HT_EQ_U32(spans[0].first, 0x1000);
    HT_EQ_U32(spans[0].last, 0x1fff);
    HT_EQ_U32(spans[1].first, 0x2000);
    HT_EQ_U32(spans[1].last, 0x2000);
}

static void test_full_queue(void)
{
    NcCodeSpan spans[64];
    unsigned n = 0;
    for (unsigned i = 0; i < 64; ++i) n = nc_add_site(spans, n, 0x7fffffffu - 4096 * i);
    HT_EQ_U32(n, 64);
    for (unsigned i = 0; i < n; ++i) {
        HT_EQ_U32(spans[i].first, 0x7fffffffu - 4096 * i);
        HT_EQ_U32(spans[i].first, spans[i].last);
    }
}

static void test_page_table(void)
{
    uint32_t pages[1024] = {1, 3, 0x400, 0x401};
    HT_EQ_U32(nc_present_run(pages, 0), 2);
    HT_EQ_U32(nc_present_run(pages, 2), 2);
    HT_EQ_U32(nc_present_run(pages, 3), 4);
    for (unsigned i = 0; i < 1024; ++i) pages[i] = 0xfffff001u;
    HT_EQ_U32(nc_present_run(pages, 0), 1024);
    HT_EQ_U32(nc_present_run(pages, 1023), 1024);
    HT_EQ_U32(nc_present_run(pages, 1024), 1024);
}

int main(void)
{
    HT_RUN(test_unordered_sites);
    HT_RUN(test_full_queue);
    HT_RUN(test_page_table);
    HT_DONE();
}
