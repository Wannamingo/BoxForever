#include "hw/xbox/hle/mem/pageuse.h"
#include "hle_test.h"

static void test_pageuse(void)
{
    HlePageUse p;
    HT_CHECK(hle_pageuse_init(&p, 1u << 20));       /* 256 pages */
    hle_pageuse_mark(&p, 0x1800, 0x2000, 7);        /* pages 1..3 */
    hle_pageuse_mark(&p, 0x3000, 0x10, 4);          /* page 3 keeps max 7 */
    HT_CHECK(hle_pageuse_get(&p, 0x0000, 0x1000) == 0);
    HT_CHECK(hle_pageuse_get(&p, 0x3FFC, 4) == 7);
    HT_CHECK(hle_pageuse_get(&p, 0x0000, 0x100000) == 7);
    HT_CHECK(hle_pageuse_get(&p, 0xFFFFF000, 0x1000) == 0);   /* outside */
    HT_CHECK(p.max == 7);
    hle_pageuse_fini(&p);
}

static void test_gpu_read_ranges(void)
{
    HlePageUse p;
    HT_CHECK(hle_pageuse_init(&p, 1u << 20));
    HT_CHECK(hle_pageuse_track_ranges(&p));

    hle_pageuse_mark_read(&p, 0x10f8, 8, 2, 1);
    hle_pageuse_mark_read(&p, 0x1104, 8, 3, 1);
    HT_CHECK(hle_pageuse_get_range(&p, 0x10fc, 4, 1) == 3);
    HT_CHECK(hle_pageuse_get_range(&p, 0x1100, 4, 1) == 0);
    HT_CHECK(hle_pageuse_get_range(&p, 0x1105, 1, 1) == 3);
    HT_CHECK(hle_pageuse_get(&p, 0x1100, 4) == 3);  /* the guest fault remains page-wide */

    hle_pageuse_mark_read(&p, 0x1ffb, 8, 4, 3);
    HT_CHECK(hle_pageuse_get_range(&p, 0x1104, 4, 3) == 0);
    HT_CHECK(hle_pageuse_get_range(&p, 0x1ffc, 8, 3) == 4);
    HT_CHECK(hle_pageuse_get_range(&p, 0x2004, 4, 3) == 0);

    hle_pageuse_mark(&p, 0x1ff0, 4, 5);  /* an outstanding writeback protects the whole page */
    hle_pageuse_mark_read(&p, 0x1ffc, 4, 6, 4);
    HT_CHECK(hle_pageuse_get_range(&p, 0x1000, 4, 4) == 6);
    HT_CHECK(hle_pageuse_get_range(&p, 0x1000, 4, 6) == 0);

    hle_pageuse_mark_read(&p, 0x3000, 0x1000, 7, 6);
    HT_CHECK(hle_pageuse_get_range(&p, 0x3ffc, 4, 6) == 7);
    hle_pageuse_fini(&p);
}

int main(void)
{
    HT_RUN(test_pageuse);
    HT_RUN(test_gpu_read_ranges);
    HT_DONE();
}
