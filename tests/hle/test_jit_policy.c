#include "native/cpu/jit_policy.h"
#include "hle_test.h"

static void test_clean_start(void)
{
    HT_CHECK(!strcmp(nc_jit_limit(NULL, ""), "1024"));
    HT_CHECK(!strcmp(nc_jit_limit("0", "1024"), "1024"));
    HT_CHECK(!strcmp(nc_jit_limit(NULL, "2048"), "2048"));
    HT_CHECK(!strcmp(nc_jit_limit(NULL, "5000"), "5000"));
}

static void test_invalid_and_stock(void)
{
    HT_CHECK(!nc_jit_limit("1", "2048"));
    HT_CHECK(!strcmp(nc_jit_limit(NULL, "5000x"), "1024"));
    HT_CHECK(!strcmp(nc_jit_limit(NULL, "-1"), "1024"));
}

int main(void)
{
    HT_RUN(test_clean_start);
    HT_RUN(test_invalid_and_stock);
    HT_DONE();
}
