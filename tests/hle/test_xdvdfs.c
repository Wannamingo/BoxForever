#include "native/core/xdvdfs.h"
#include "hle_test.h"
#include <stdlib.h>
#include <unistd.h>

void nc_log(const char *tag, const char *fmt, ...)
{
    (void)tag;
    (void)fmt;
}

static void put_entry(uint8_t *entry, const char *name, uint32_t sector, uint8_t attr,
                      uint16_t left)
{
    nc_wr16(entry, left);
    nc_wr32(entry + 4, sector);
    nc_wr32(entry + 8, attr & 0x10 ? NC_XDVDFS_SECTOR : 1);
    entry[12] = attr;
    entry[13] = (uint8_t)strlen(name);
    memcpy(entry + 14, name, entry[13]);
}

static void test_tournament_file_lookup(int fd)
{
    static const char full[] = "loadscreen_career_tournament_DetMuscle.xbck";
    static const char tail[] = "loadscreen_career_tournament_DetMuscle.xbc";
    static const char stem[] = "loadscreen_career_tournament_DetMuscl.xbck";
    static const char path[] = "FLASH/loadscreen_career_tournament_DetMuscle.xbck";
    uint8_t root[NC_XDVDFS_SECTOR] = {0};
    uint8_t folder[NC_XDVDFS_SECTOR] = {0};
    const NcDisc disc = {.fd = fd, .root_sector = 0, .root_size = sizeof(root)};
    NcDiscFile file;

    put_entry(root, "flash", 1, 0x10, 0);
    HT_CHECK(pwrite(fd, root, sizeof(root), 0) == sizeof(root));
    put_entry(folder, tail, 2, 0, 0);
    HT_CHECK(pwrite(fd, folder, sizeof(folder), sizeof(root)) == sizeof(folder));
    HT_CHECK(nc_disc_find(&disc, path, &file) && file.sector == 2);

    memset(folder, 0, sizeof(folder));
    put_entry(folder, stem, 3, 0, 0);
    HT_CHECK(pwrite(fd, folder, sizeof(folder), sizeof(root)) == sizeof(folder));
    HT_CHECK(nc_disc_find(&disc, path, &file) && file.sector == 3);

    put_entry(folder, stem, 3, 0, 16);
    put_entry(folder + 64, tail, 2, 0, 0);
    HT_CHECK(pwrite(fd, folder, sizeof(folder), sizeof(root)) == sizeof(folder));
    HT_CHECK(!nc_disc_find(&disc, path, &file));

    put_entry(folder + 64, tail, 2, 0, 32);
    put_entry(folder + 128, full, 4, 0, 0);
    HT_CHECK(pwrite(fd, folder, sizeof(folder), sizeof(root)) == sizeof(folder));
    HT_CHECK(nc_disc_find(&disc, path, &file) && file.sector == 4);
    HT_CHECK(!nc_disc_find(&disc, "flash/loadscreen_career_tournament_DetMuscle2.xbck", &file));
}

int main(int argc, char **argv)
{
    if (argc != 2) {
        fputs("usage: test_xdvdfs scratch-image\n", stderr);
        return 2;
    }
    const int fd = mkstemp(argv[1]);
    HT_CHECK(fd >= 0);
    if (fd >= 0) {
        test_tournament_file_lookup(fd);
        close(fd);
        unlink(argv[1]);
    }
    HT_DONE();
}
