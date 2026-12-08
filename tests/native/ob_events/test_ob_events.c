#include "native/kernel/kernel.h"
#include <assert.h>
#include <stdio.h>

static NcKernel kernel;
static uint8_t ram[NC_PAGE * 4];
static uint32_t pages[1u << 20];
static uint32_t pool = 2 * NC_PAGE;
static NcKFn open_by_name;

void nc_kernel_impl(NcKernel *k, const char *name, NcKFn fn)
{
    if (!strcmp(name, "ObOpenObjectByName")) {
        open_by_name = fn;
    }
}

uint32_t nc_pool_alloc(NcKernel *k, uint32_t size)
{
    const uint32_t addr = pool;
    pool += nc_align_up(size, 16);
    assert(pool <= sizeof(ram));
    return addr;
}

void nc_pool_free(NcKernel *k, uint32_t addr, uint32_t size)
{
    assert(addr >= 2 * NC_PAGE && addr + size <= pool);
}

void nc_io_close(NcKernel *k, uint32_t object) {}
void nc_log(const char *tag, const char *fmt, ...) {}
bool nc_vm_noaccess_has(NcVm *vm, uint32_t pa) { return false; }

static void set_name(const char *name, uint32_t flags)
{
    nc_wr32(ram + 0x100, 0xFFFFFFFCu);
    nc_wr32(ram + 0x104, 0x120);
    nc_wr32(ram + 0x108, flags);
    nc_wr32(ram + 0x120, (uint32_t)strlen(name));
    nc_wr32(ram + 0x124, 0x140);
    memcpy(ram + 0x140, name, strlen(name));
}

int main(void)
{
    NcVm vm = { .base = ram, .pte = pages };
    for (unsigned i = 0; i < sizeof(ram) / NC_PAGE; i++) {
        pages[i] = i * NC_PAGE | NC_PTE_VALID;
    }
    kernel.vm = &vm;
    kernel.type_va[NC_OB_EVENT] = 0x80012400;
    nc_ob_register(&kernel);
    assert(open_by_name);

    uint32_t args[] = { 0x100, kernel.type_va[NC_OB_EVENT], 0, 0x190 };
    set_name("GameKillEvent", 0);
    assert(open_by_name(&kernel, NULL, args) == 0xC0000034u);

    uint32_t created = 0;
    assert(nc_ob_event_create(&kernel, args[0], 0x180, &created) == NC_STATUS_SUCCESS);
    const uint32_t creator = nc_rd32(ram + 0x180);
    assert(created && nc_ob_lookup(&kernel, creator, NULL) == created);
    set_name("gamekillevent", 0);
    assert(open_by_name(&kernel, NULL, args) == 0xC0000034u);
    set_name("gamekillevent", 0x40);
    assert(open_by_name(&kernel, NULL, args) == NC_STATUS_SUCCESS);
    const uint32_t opened = nc_rd32(ram + 0x190);
    assert(opened != creator && nc_ob_lookup(&kernel, opened, NULL) == created);

    args[1] = 1;
    assert(open_by_name(&kernel, NULL, args) == NC_STATUS_OBJECT_TYPE_MISMATCH);
    args[1] = kernel.type_va[NC_OB_EVENT];
    uint32_t duplicate = 0;
    assert(nc_ob_event_create(&kernel, args[0], 0x184, &duplicate) == 0xC0000035u);
    set_name("gamekillevent", 0xC0);
    assert(nc_ob_event_create(&kernel, args[0], 0x184, &duplicate) == 0x40000000u);
    assert(!duplicate && nc_ob_lookup(&kernel, nc_rd32(ram + 0x184), NULL) == created);
    assert(nc_ob_close(&kernel, creator));
    assert(nc_ob_close(&kernel, opened));
    assert(nc_ob_close(&kernel, nc_rd32(ram + 0x184)));
    assert(open_by_name(&kernel, NULL, args) == 0xC0000034u);

    args[0] = 0xFFFFFFFCu;
    assert(open_by_name(&kernel, NULL, args) == NC_STATUS_INVALID_PARAMETER);
    assert(nc_ob_event_create(&kernel, 0, 0x180, &created) == NC_STATUS_SUCCESS);
    assert(nc_ob_lookup(&kernel, nc_rd32(ram + 0x180), NULL) == created);
    puts("Named-event checks passed");
    return 0;
}
