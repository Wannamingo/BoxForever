/* Production share access and do_open: real temporary host file, no game resources. */
#include <assert.h>
#include "native/kernel/io.c"

static uint32_t obj_next=0x10000;
uint32_t nc_ob_create(NcKernel *k,enum NcObType type,uint32_t size) {
    (void)k;(void)type;uint32_t v=obj_next;obj_next+=size+0x20;return v;
}
uint32_t nc_ob_handle(NcKernel *k,uint32_t obj,enum NcObType type) {
    for(unsigned i=1;i<NC_MAX_HANDLES;i++)if(!k->handle_table[i].object){k->handle_table[i]=(NcHandle){obj,type};return i*4;}
    return 0;
}
void nc_kernel_trace_trigger(const char *p) { (void)p; }
unsigned test_sharing(NcKernel *k) {
    char dir[]="/data/local/tmp/hakux-share-test-XXXXXX";assert(mkdtemp(dir));nc_io_set_hdd_root(dir);
    char part[512],path[512];snprintf(part,sizeof(part),"%s/Partition1",dir);assert(mkdir(part,0700)==0);
    snprintf(path,sizeof(path),"%s/cache.bin",part);int fd=open(path,O_CREAT|O_WRONLY,0600);assert(fd>=0);
    assert(write(fd,"original",8)==8);close(fd);
    const char *name="\\Device\\Harddisk0\\Partition1\\cache.bin";
    nc_vm_wr32(k->vm,0x800,0);nc_vm_wr32(k->vm,0x804,0x820);
    nc_wr16(nc_vm_host(k->vm,0x820),(uint16_t)strlen(name));nc_vm_wr32(k->vm,0x824,0x840);
    memcpy(nc_vm_host(k->vm,0x840),name,strlen(name));uint32_t h=0,info=0,h2=0;
    assert(do_open(k,0x40000000,0,0x800,FILE_OPEN,FILE_SYNCHRONOUS_IO,&h,&info,DISC_IO_OPEN)==0);
    assert(do_open(k,0x80000000,7,0x800,FILE_OPEN,FILE_SYNCHRONOUS_IO,&h2,&info,DISC_IO_OPEN)==STATUS_SHARING_VIOLATION);
    /* Conflict must be refused before an overwrite can truncate or rename. */
    assert(do_open(k,0x40000000,7,0x800,FILE_OVERWRITE,0,&h2,&info,DISC_IO_CREATE)==STATUS_SHARING_VIOLATION);
    struct stat st;assert(stat(path,&st)==0&&st.st_size==8);
    NcFile *nf=file_of(k,h);assert(nf);close(nf->fd);nf->used=false;
    assert(do_open(k,0x80000000,SHARE_READ,0x800,FILE_OPEN,0,&h,&info,DISC_IO_OPEN)==0);
    assert(do_open(k,0x80000000,SHARE_READ,0x800,FILE_OPEN,0,&h2,&info,DISC_IO_OPEN)==0);
    assert(do_open(k,0x40000000,7,0x800,FILE_OPEN,0,&h2,&info,DISC_IO_OPEN)==STATUS_SHARING_VIOLATION);
    /* Attribute-only access does not participate in data sharing. */
    assert(do_open(k,0x80,0,0x800,FILE_OPEN,0,&h2,&info,DISC_IO_OPEN)==0);
    assert(share_granted(0x10000000)==7);assert(share_granted(0x80)==0);
    for(unsigned i=0;i<MAX_FILES;i++)if(g_files[i].used){if(g_files[i].fd>=0)close(g_files[i].fd);g_files[i].used=false;}
    unlink(path);rmdir(part);rmdir(dir);return 12;
}
/* FILE fixture with a real guest name, saved before the Android root changed. */
void nc_movie_reset(void) {}

static bool reload_files(unsigned version)
{
    NcBuf bytes = {0};
    assert(nc_file_state_save(&bytes) && !bytes.fail);
    /* No directory entries. FILE v2–v4 appended scalar fields at the end of
     * the file record, so remove those suffix fields for older fixtures. */
    size_t length = bytes.len;
    for (unsigned i = 0; i < nc_rec_NcFile.nfields; i++) {
        const NcField *field = &nc_rec_NcFile.fields[i];
        if (field->since > version) length -= (size_t)field->esize * field->count;
    }
    NcRd record = {.p = bytes.p, .len = length};
    const bool restored = nc_file_state_load(&record, version);
    assert(!record.fail && record.pos == length);
    nc_buf_free(&bytes);
    return restored;
}

bool nc_ob_close(NcKernel *k, uint32_t handle)
{
    NcFile *file = file_of(k, handle);
    if (!file) {
        return false;
    }
    file_drop(file);
    k->handle_table[handle / 4] = (NcHandle){0};
    return true;
}

static void dvd_entry(uint8_t *entry, const char *name, uint32_t sector, uint32_t size, uint8_t attr)
{
    nc_wr32(entry + 4, sector);
    nc_wr32(entry + 8, size);
    entry[12] = attr;
    entry[13] = (uint8_t)strlen(name);
    memcpy(entry + 14, name, entry[13]);
}

static void dvd_name(NcVm *vm, uint32_t root, const char *name)
{
    nc_vm_wr32(vm, 0x800, root);
    nc_vm_wr32(vm, 0x804, 0x820);
    nc_wr16(nc_vm_host(vm, 0x820), (uint16_t)strlen(name));
    nc_vm_wr32(vm, 0x824, 0x840);
    memcpy(nc_vm_host(vm, 0x840), name, strlen(name));
}

unsigned test_mvc2_dvd(NcKernel *k)
{
    char image[] = "/data/local/tmp/hakux-mvc2-XXXXXX";
    const int fd = mkstemp(image);
    assert(fd >= 0);
    uint8_t root[NC_XDVDFS_SECTOR] = {0}, media[NC_XDVDFS_SECTOR] = {0};
    dvd_entry(root, "Media", 1, sizeof(media), 0x10);
    dvd_entry(media, "Sounds", 2, 0, 0x20);
    assert(pwrite(fd, root, sizeof(root), 0) == sizeof(root));
    assert(pwrite(fd, media, sizeof(media), sizeof(root)) == sizeof(media));
    NcDisc disc = {.fd = fd, .root_sector = 0, .root_size = sizeof(root)};
    k->disc = &disc;
    nc_disc_mvc2_configure(&disc, 2, 1, false);

    uint32_t handle = 0, info = 0;
    dvd_name(k->vm, 0, "\\Device\\CdRom0\\Media\\Sounds");
    const uint32_t args_attributes[] = {0x800, 0x900};
    uint32_t args_list[] = {0, 0, 0, 0, 0x970, 0xa00, 0x100, 1, 0, 1};
    assert(do_open(k, 0, 7, 0x800, FILE_OPEN, FILE_DIRECTORY_FILE, &handle, &info,
                   DISC_IO_OPEN) == STATUS_NOT_A_DIRECTORY);
    assert(NtQueryFullAttributesFile(k, NULL, args_attributes) == NC_STATUS_SUCCESS);
    assert(!(nc_vm_rd32(k->vm, 0x930) & FILE_ATTRIBUTE_DIRECTORY));
    assert(do_open(k, 0, 7, 0x800, FILE_OPEN, 0, &handle, &info, DISC_IO_OPEN) == NC_STATUS_SUCCESS);
    args_list[0] = handle;
    assert(NtQueryDirectoryFile(k, NULL, args_list) == STATUS_INVALID_DEVICE_REQUEST);
    assert(nc_ob_close(k, handle));

    nc_disc_mvc2_configure(&disc, 2, 1, true);
    assert(NtQueryFullAttributesFile(k, NULL, args_attributes) == NC_STATUS_SUCCESS);
    assert(nc_vm_rd32(k->vm, 0x930) & FILE_ATTRIBUTE_DIRECTORY);
    assert(nc_vm_rd32(k->vm, 0x928) == 0);
    assert(do_open(k, 0, 7, 0x800, FILE_OPEN, FILE_NON_DIRECTORY_FILE, &handle, &info,
                   DISC_IO_OPEN) == STATUS_FILE_IS_A_DIRECTORY);
    assert(do_open(k, 0, 7, 0x800, FILE_OVERWRITE, 0, &handle, &info,
                   DISC_IO_CREATE) == STATUS_MEDIA_WRITE_PROTECTED);

    dvd_name(k->vm, 0, "\\Device\\CdRom0\\Media");
    assert(do_open(k, 0, 7, 0x800, FILE_OPEN, FILE_DIRECTORY_FILE, &handle, &info, DISC_IO_OPEN) == NC_STATUS_SUCCESS);
    const uint32_t parent = handle;
    args_list[0] = parent;
    assert(NtQueryDirectoryFile(k, NULL, args_list) == NC_STATUS_SUCCESS);
    assert(nc_vm_rd32(k->vm, 0xa38) == FILE_ATTRIBUTE_DIRECTORY);
    assert(nc_vm_rd32(k->vm, 0xa3c) == 6 && !memcmp(nc_vm_host(k->vm, 0xa40), "Sounds", 6));

    dvd_name(k->vm, parent, "sOuNdS");
    assert(do_open(k, 0, 7, 0x800, FILE_OPEN_IF, FILE_DIRECTORY_FILE, &handle, &info, DISC_IO_CREATE) == NC_STATUS_SUCCESS);
    assert(info == 1 && file_of(k, handle)->disc.attr == 0x10 && file_of(k, handle)->is_dir);
    args_list[0] = handle;
    assert(NtQueryDirectoryFile(k, NULL, args_list) == STATUS_NO_SUCH_FILE);
    assert(nc_vm_rd32(k->vm, 0x970) == STATUS_NO_SUCH_FILE && nc_vm_rd32(k->vm, 0x974) == 0);
    args_list[9] = 0;
    assert(NtQueryDirectoryFile(k, NULL, args_list) == STATUS_NO_SUCH_FILE);

    NcBuf bytes = {0};
    assert(nc_file_state_save(&bytes) && !bytes.fail);
    NcRd record = {.p = bytes.p, .len = bytes.len};
    assert(nc_file_state_load(&record, 4) && !record.fail && record.pos == record.len);
    nc_buf_free(&bytes);
    assert(file_of(k, handle)->is_dir && file_of(k, handle)->disc.attr == 0x10);
    assert(file_of(k, parent)->nlisting == 1 && file_of(k, parent)->listing[0].dir);
    assert(NtQueryDirectoryFile(k, NULL, args_list) == STATUS_NO_SUCH_FILE);
    assert(nc_ob_close(k, handle) && nc_ob_close(k, parent));

    uint8_t unchanged[NC_XDVDFS_SECTOR];
    assert(pread(fd, unchanged, sizeof(unchanged), sizeof(root)) == sizeof(unchanged));
    assert(!memcmp(media, unchanged, sizeof(media)));
    k->disc = NULL;
    assert(!close(fd) && !unlink(image));
    puts("PASS MvC2 DVD open, attributes, enumeration and FILE round trip");
    return 33;
}

static bool restore_file(const char *saved_host, const char *guest, uint64_t position, unsigned version, int saved_partition)
{
    NcFile *file = file_new();
    assert(file == &g_files[0]);
    file->kind = F_HOST;
    file->partition = saved_partition;
    file->pos = position;
    snprintf(file->path, sizeof(file->path), "%s", guest);
    snprintf(file->host, sizeof(file->host), "%s", saved_host);

    return reload_files(version);
}

static void expect_saved_file(const char *host, char expected)
{
    const NcFile *file = &g_files[0];
    assert(file->fd >= 0 && !strcmp(file->host, host) && file->pos == 2);
    char byte;
    assert(pread(file->fd, &byte, 1, (off_t)file->pos) == 1 && byte == expected);
    file_drop(&g_files[0]);
}

static void write_fixture(const char *path, const char *contents)
{
    const int fd = open(path, O_WRONLY | O_CREAT | O_EXCL, 0600);
    assert(fd >= 0);
    assert(write(fd, contents, strlen(contents)) == (ssize_t)strlen(contents));
    assert(close(fd) == 0);
}

unsigned test_file_reopen(void)
{
    char root[] = "/data/local/tmp/hakux-file-restore-XXXXXX";
    assert(mkdtemp(root));
    char previous[512], current[512], old_partition[512], current_partition[512];
    snprintf(previous, sizeof(previous), "%s/com.old.boxforever", root);
    snprintf(current, sizeof(current), "%s/com.new.boxforever", root);
    snprintf(old_partition, sizeof(old_partition), "%s/Partition4", previous);
    snprintf(current_partition, sizeof(current_partition), "%s/Partition4", current);
    assert(!mkdir(previous, 0700) && !mkdir(current, 0700));
    assert(!mkdir(old_partition, 0700) && !mkdir(current_partition, 0700));

    char old_sounds[512], sounds[512], old_file[512], moved_file[512];
    snprintf(old_sounds, sizeof(old_sounds), "%s/Sounds", old_partition);
    snprintf(sounds, sizeof(sounds), "%s/sOuNdS", current_partition);
    assert(!mkdir(old_sounds, 0700) && !mkdir(sounds, 0700));
    snprintf(old_file, sizeof(old_file), "%s/UI_SOUND.xwb", old_sounds);
    snprintf(moved_file, sizeof(moved_file), "%s/ui_sound.XWB", sounds);
    write_fixture(old_file, "old-source");
    write_fixture(moved_file, "current-hdd");

    const char *guest = "\\Device\\Harddisk0\\Partition4\\Sounds\\UI_SOUND.xwb";
    nc_io_set_hdd_root(previous);
    assert(restore_file(old_file, guest, 2, 4, 4));
    expect_saved_file(old_file, 'd');
    puts("PASS FILE opens the original HDD on the same root");

    nc_io_set_hdd_root(current);
    assert(restore_file(old_file, guest, 2, 1, 4));
    expect_saved_file(moved_file, 'r');
    puts("PASS FILE resolves moved slot on current HDD with FATX case matching");

    assert(!unlink(moved_file));
    assert(!restore_file(old_file, guest, 2, 4, 4));
    assert(g_files[0].fd == -1 && access(old_file, F_OK) == 0 && access(moved_file, F_OK) != 0);
    file_drop(&g_files[0]);
    puts("PASS FILE v4 rejects a missing cache file without using the previous root or creating a placeholder");

    assert(restore_file(old_file, guest, 2, 1, 4));
    struct stat created;
    char placeholder[512];
    snprintf(placeholder, sizeof(placeholder), "%s/UI_SOUND.xwb", sounds);
    assert(g_files[0].del && !strcmp(g_files[0].host, placeholder));
    assert(!fstat(g_files[0].fd, &created) && created.st_size == 0);
    file_drop(&g_files[0]);
    assert(!unlink(placeholder));
    puts("PASS legacy FILE v1 keeps the existing deleted-open cache fallback on the current HDD");

    char part7[512], renamed[512];
    snprintf(part7, sizeof(part7), "%s/Partition7", current);
    assert(!mkdir(part7, 0700));
    snprintf(renamed, sizeof(renamed), "%s/Moved.bin", part7);
    write_fixture(renamed, "file");
    assert(restore_file(old_file, "\\Device\\Harddisk0\\Partition7\\moved.bin", 2, 4, 4));
    expect_saved_file(renamed, 'l');
    puts("PASS FILE accepts the current guest partition after a cross-partition rename");

    NcFile *dir = file_new();
    assert(dir == &g_files[0]);
    dir->kind = F_HOST;
    dir->is_dir = true;
    dir->partition = 7;
    strcpy(dir->path, "\\Device\\Harddisk0\\Partition7\\Missing\\Older");
    snprintf(dir->host, sizeof(dir->host), "%s/Partition7/Missing/Older", previous);
    dir->nlisting = dir->dir_next = 1;
    dir->listing = calloc(1, sizeof(*dir->listing));
    assert(dir->listing);
    strcpy(dir->listing[0].name, "saved-entry");
    assert(reload_files(4));
    char restored_dir[512];
    snprintf(restored_dir, sizeof(restored_dir), "%s/Missing/Older", part7);
    assert(dir->is_dir && dir->fd < 0 && !strcmp(dir->host, restored_dir));
    assert(dir->nlisting == 1 && dir->dir_next == 1 && !strcmp(dir->listing[0].name, "saved-entry"));
    assert(access(restored_dir, F_OK) != 0);
    file_drop(dir);
    puts("PASS FILE restores cached directory listing with a missing parent");

    assert(!unlink(renamed) && !rmdir(part7));
    assert(!unlink(old_file) && !rmdir(old_sounds) && !rmdir(sounds));
    assert(!rmdir(old_partition) && !rmdir(current_partition));
    assert(!rmdir(previous) && !rmdir(current) && !rmdir(root));
    return 6;
}
