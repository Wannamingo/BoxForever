#include "native/state/cache_policy.h"
#include "hle_test.h"

static void test_storage_reserve(void)
{
    const uint64_t mib = 1u << 20;
    HT_CHECK(!nc_cache_allow_store(15 * mib, 4096 * mib));
    HT_CHECK(!nc_cache_allow_store(400 * mib, 399 * mib));
    HT_CHECK(!nc_cache_allow_store(400 * mib, 947 * mib));
    HT_CHECK(nc_cache_allow_store(400 * mib, 948 * mib));
    HT_CHECK(!nc_cache_allow_store(UINT64_MAX, UINT64_MAX));
}

static void test_stored_block_threshold(void)
{
    HT_CHECK(!nc_cache_dense_piece(0, 0));
    HT_CHECK(!nc_cache_dense_piece(16384, 12287));
    HT_CHECK(nc_cache_dense_piece(16384, 12288));
    HT_CHECK(nc_cache_dense_piece(16384, 16400));
}

static void test_restore_threshold(void)
{
    HT_CHECK(!nc_cache_parallel(512u << 20, 0));
    HT_CHECK(!nc_cache_parallel(7u << 20, 7u << 20));
    HT_CHECK(!nc_cache_parallel(8u << 20, (4u << 20) - 1));
    HT_CHECK(nc_cache_parallel(8u << 20, 4u << 20));
}

int main(void)
{
    HT_RUN(test_restore_threshold);
    HT_RUN(test_storage_reserve);
    HT_RUN(test_stored_block_threshold);
    HT_DONE();
}
