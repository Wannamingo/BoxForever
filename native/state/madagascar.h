/* Restore quirk for Madagascar (4156003B.5). See tools/fex-p0/madagascar-hxs.md. */
#ifndef NATIVE_STATE_MADAGASCAR_H
#define NATIVE_STATE_MADAGASCAR_H

#include "native/core/vm.h"
#include "native/state/state.h"

/* A 3.2.6 menu snapshot can retain a failed header-only read. Load Game
 * then offers to delete even a good HDD save without reopening it. Forget
 * only the latched error so the title reads and validates the current file.
 * Called once, with the guest paused, after a successful state restore. */
static inline bool nc_madagascar_retry_save_read(NcVm *vm, const NcStateInfo *info)
{
    /* nc_state_identity stores the header CRC32 and image size here. */
    static const uint8_t image[20] = {0x90, 0x2f, 0x28, 0xb8, 0x00, 0x50, 0x29, 0x00};
    if (info->title_id != 0x4156003b || memcmp(info->xbe_sha1, image, sizeof(image)) ||
        (strcmp(info->core_version, "3.2.6") && strcmp(info->core_version, "3.2.6-ZeroFG-QA"))) {
        return false;
    }

    /* Translate guest VAs through the restored page table. Never follow
     * pointers from the guest object or assume a contiguous guest layout. */
    const uint32_t card_pa = nc_vm_phys(vm, 0x262000);
    const uint32_t names_pa = nc_vm_phys(vm, 0x20b000);
    const uint32_t io_pa = nc_vm_phys(vm, 0x27c000);
    if (vm->ram_size < NC_PAGE || card_pa > vm->ram_size - NC_PAGE ||
        names_pa > vm->ram_size - NC_PAGE || io_pa > vm->ram_size - NC_PAGE ||
        card_pa == names_pa || card_pa == io_pa || names_pa == io_pa) {
        return false;
    }
    uint8_t *card = vm->phys + card_pa + 0x65c;
    const uint8_t *names = vm->phys + names_pa;
    const uint8_t *io = vm->phys + io_pa;
    if (nc_rd32(card) != 0x20b1a8 || nc_rd32(card + 4) != UINT32_MAX ||
        nc_rd32(card + 8) != 7 || nc_rd32(card + 12) != 0x20be78 ||
        memcmp(names + 0x1a8, "MemCard", sizeof("MemCard")) ||
        memcmp(names + 0xe78, "SaveGames", sizeof("SaveGames"))) {
        return false;
    }

    /* 24-byte header consumed, 8400-byte payload not read. The title
     * can clear both buffer fields after the delete prompt is dismissed. */
    const uint32_t buffer = nc_rd32(io + 0xea8);
    const uint32_t length = nc_rd32(io + 0xeac);
    if (!((buffer == 0x278dd8 && length == 8400) || (buffer == 0 && length == 0))) {
        return false;
    }
    if (nc_rd32(io + 0xdf8) != 8424 || nc_rd32(io + 0xe14) != 24 || nc_rd32(io + 0xe18) != 0 ||
        nc_rd32(io + 0xeb0) != 3 || nc_rd32(io + 0xeb4) != 1 || nc_rd32(io + 0xeb8) != 24) {
        return false;
    }
    nc_wr32(card + 8, 0);
    return true;
}

#endif
