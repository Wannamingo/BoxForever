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

static void test_mvc2_sounds_entry(int fd, const char *host)
{
    uint8_t root[NC_XDVDFS_SECTOR] = {0}, media[NC_XDVDFS_SECTOR] = {0};
    NcDisc disc = {.fd = fd, .root_sector = 0, .root_size = sizeof(root)};
    NcDiscFile file;
    put_entry(root, "Media", 1, 0x10, 0);
    put_entry(media, "Sounds", 2, 0x20, 0);
    nc_wr32(media + 8, 0);
    HT_CHECK(pwrite(fd, root, sizeof(root), 0) == sizeof(root));
    HT_CHECK(pwrite(fd, media, sizeof(media), sizeof(root)) == sizeof(media));
    HT_CHECK(nc_disc_find(&disc, NC_MVC2_SOUNDS_PATH, &file));
    nc_disc_mvc2_configure(&disc, 2, 4, true);
    nc_disc_guest_entry(&disc, NC_MVC2_SOUNDS_PATH, &file);
    HT_CHECK(file.attr == 0x20);
    nc_disc_mvc2_configure(&disc, 1, 1, true);
    nc_disc_guest_entry(&disc, NC_MVC2_SOUNDS_PATH, &file);
    HT_CHECK(file.attr == 0x20);
    nc_disc_mvc2_configure(&disc, 2, 1, false);
    nc_disc_guest_entry(&disc, NC_MVC2_SOUNDS_PATH, &file);
    HT_CHECK(file.attr == 0x20);
    nc_disc_mvc2_configure(&disc, 2, 1, true);
    nc_disc_guest_entry(&disc, "\\Media\\Sounds2", &file);
    HT_CHECK(file.attr == 0x20);
    nc_disc_guest_entry(&disc, "\\mEdIa\\sOuNdS", &file);
    HT_CHECK(file.attr == 0x10 && file.size == 0 && file.sector == 2);
    HT_CHECK(nc_disc_find_orig(&disc, NC_MVC2_SOUNDS_PATH, &file) && file.attr == 0x20);
    HT_CHECK(nc_disc_find(&disc, NC_MVC2_SOUNDS_PATH, &file) && file.attr == 0x20);
    HT_CHECK(!nc_disc_find(&disc, "\\Media\\Sounds\\Child", &file));

    nc_wr32(media + 8, 1);
    HT_CHECK(pwrite(fd, media, sizeof(media), sizeof(root)) == sizeof(media));
    nc_disc_mvc2_configure(&disc, 2, 1, true);
    HT_CHECK(!disc.mvc2_sounds_fix);
    nc_wr32(media + 8, 0);
    media[12] = 0x10;
    HT_CHECK(pwrite(fd, media, sizeof(media), sizeof(root)) == sizeof(media));
    nc_disc_mvc2_configure(&disc, 2, 1, true);
    HT_CHECK(!disc.mvc2_sounds_fix);
    HT_CHECK(nc_disc_find(&disc, NC_MVC2_SOUNDS_PATH, &file) && file.attr == 0x10);

    media[12] = 0x20;
    HT_CHECK(pwrite(fd, media, sizeof(media), sizeof(root)) == sizeof(media));
    HT_CHECK(nc_disc_overlay_file(&disc, "media/sounds2/file", host));
    nc_disc_mvc2_configure(&disc, 2, 1, true);
    HT_CHECK(disc.mvc2_sounds_fix);
    HT_CHECK(nc_disc_overlay_file(&disc, "media/sounds/file", host));
    nc_disc_overlay_seal(&disc);
    nc_disc_mvc2_configure(&disc, 2, 1, true);
    HT_CHECK(!disc.mvc2_sounds_fix);
}

static void test_read_stats(int fd)
{
    const NcDisc disc = {.fd = fd};
    const NcDiscFile file = {.sector = 0, .size = 32768};
    uint8_t bytes[32768] = {0};
    HT_CHECK(pwrite(fd, bytes, sizeof(bytes), 0) == sizeof(bytes));
    const NcDiscStats bg = nc_disc_stats(false);
    HT_CHECK(nc_disc_read_file(&disc, &file, 0, bytes, 2048));
    HT_CHECK(nc_disc_stats(false).ops == bg.ops + 1);
    nc_disc_mark_vcpu();
    HT_CHECK(nc_disc_read_file(&disc, &file, 0, bytes, 0));
    HT_CHECK(!nc_disc_read_file(&disc, &file, 1, bytes, sizeof(bytes)));
    HT_CHECK(nc_disc_stats(true).ops == 0);
    HT_CHECK(nc_disc_read_orig(&disc, &file, 0, bytes, 2048));
    HT_CHECK(nc_disc_read_file(&disc, &file, 0, bytes, sizeof(bytes)));
    const NcDiscStats s = nc_disc_stats(true);
    HT_CHECK(s.ops == 2 && s.bytes == 34816 && s.small == 1 && s.errors == 0);
    HT_CHECK(s.small_ns <= s.ns && s.small_slow == (s.small_ns > 2000000u));
    const NcDisc bad = {.fd = -1};
    HT_CHECK(!nc_disc_read_file(&bad, &file, 0, bytes, 1));
    HT_CHECK(nc_disc_stats(true).errors == 1 && nc_disc_stats(true).bytes == s.bytes);
    HT_CHECK(nc_disc_stats(false).ops == bg.ops + 1);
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
        test_mvc2_sounds_entry(fd, argv[1]);
        test_read_stats(fd);
        close(fd);
        unlink(argv[1]);
    }
    HT_DONE();
}
