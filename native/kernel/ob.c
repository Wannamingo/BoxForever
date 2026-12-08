/*
 * hakuX native core — objects and handles.
 *
 * Objects live in guest memory as on the Xbox: an OBJECT_HEADER
 * (PointerCount, HandleCount, Type, Flags) followed by the body; handles
 * (multiples of 4) map to the body. Type is the VA of the kernel's type
 * object (PsThreadObjectType, ExEventObjectType, ...).
 */
#include "native/kernel/kernel.h"

#define OB_HEADER 0x10u
#define OB_WIN32_NAMED_OBJECTS 0xFFFFFFFCu
#define OB_CASE_INSENSITIVE 0x40u
#define OB_OPEN_IF 0x80u
#define OB_NAMED 1u
#define EVENT_BODY_SIZE 0x10u
#define STATUS_OBJECT_NAME_EXISTS 0x40000000u
#define STATUS_OBJECT_NAME_NOT_FOUND 0xC0000034u
#define STATUS_OBJECT_NAME_COLLISION 0xC0000035u
#define STATUS_OBJECT_PATH_NOT_FOUND 0xC000003Au

/* Body size of each type's objects, for freeing them: file and symbolic-link
 * objects, all one size, whose host state goes with them (nc_io_close). Other
 * types stay: the scheduler, waits and timers keep their addresses. */
static uint32_t g_ob_size[NC_OB_TYPES];

static bool freeable(enum NcObType type)
{
    return type == NC_OB_FILE || type == NC_OB_SYMLINK;
}

static enum NcObType type_of(NcKernel *k, uint32_t object)
{
    const uint32_t tva = nc_vm_rd32(k->vm, object - OB_HEADER + 0x8);
    for (unsigned t = 0; t < NC_OB_TYPES; t++) {
        if (k->type_va[t] == tva) {
            return (enum NcObType)t;
        }
    }
    return NC_OB_TYPES;
}

/* Frees an object no handle or reference holds any more (PointerCount 1 is
 * the one it was created with). */
static void release(NcKernel *k, uint32_t object, enum NcObType type)
{
    const uint32_t hdr = object - OB_HEADER;
    if (type >= NC_OB_TYPES || !freeable(type) || !g_ob_size[type] || g_ob_size[type] == UINT32_MAX ||
        nc_vm_rd32(k->vm, hdr + 0x4) ||
        nc_vm_rd32(k->vm, hdr) > 1) {
        return;
    }
    nc_vm_wr32(k->vm, hdr + 0x8, 0);    /* a stale lookup of it fails the type check */
    k->pool_ob -= OB_HEADER + g_ob_size[type];
    nc_pool_free(k, hdr, OB_HEADER + g_ob_size[type]);
}

void nc_ob_dereference(NcKernel *k, uint32_t object)
{
    const uint32_t hdr = object - OB_HEADER;
    const uint32_t count = nc_vm_rd32(k->vm, hdr);
    if (count) {
        nc_vm_wr32(k->vm, hdr, count - 1);
    }
    release(k, object, type_of(k, object));
}

uint32_t nc_ob_create(NcKernel *k, enum NcObType type, uint32_t body_size)
{
    if (freeable(type) && g_ob_size[type] != UINT32_MAX) {
        if (g_ob_size[type] && g_ob_size[type] != body_size) {
            nc_log("hakuX-native", "ob: type %u objects of %u and %u bytes: not freed", type, g_ob_size[type],
                   body_size);
            g_ob_size[type] = UINT32_MAX;   /* for good: the sizes are mixed */
        } else {
            g_ob_size[type] = body_size;
        }
    }
    uint32_t h = nc_pool_alloc(k, OB_HEADER + body_size);
    if (!h) {
        return 0;
    }
    k->pool_ob += OB_HEADER + body_size;
    nc_vm_wr32(k->vm, h + 0x0, 1);              /* PointerCount */
    nc_vm_wr32(k->vm, h + 0x8, k->type_va[type]); /* Type */
    return h + OB_HEADER;
}

uint32_t nc_ob_handle(NcKernel *k, uint32_t object, enum NcObType type)
{
    for (unsigned i = 1; i < NC_MAX_HANDLES; i++) {
        if (!k->handle_table[i].object) {
            k->handle_table[i] = (NcHandle){object, type};
            uint32_t hdr = object - OB_HEADER;
            nc_vm_wr32(k->vm, hdr + 0x4, nc_vm_rd32(k->vm, hdr + 0x4) + 1); /* HandleCount */
            return i * 4;
        }
    }
    nc_log("hakuX-native", "ob: out of handles");
    return 0;
}

uint32_t nc_ob_lookup(NcKernel *k, uint32_t handle, enum NcObType *type)
{
    uint32_t i = handle / 4;
    if (handle & 3 || !i || i >= NC_MAX_HANDLES || !k->handle_table[i].object) {
        return 0;
    }
    if (type) {
        *type = k->handle_table[i].type;
    }
    return k->handle_table[i].object;
}

static bool mapped_range(NcKernel *k, uint32_t va, uint32_t size)
{
    if (!va || va > UINT32_MAX - (size - 1)) {
        return false;
    }
    const uint32_t lo = nc_vm_phys(k->vm, va);
    const uint32_t hi = nc_vm_phys(k->vm, va + size - 1);
    return lo != UINT32_MAX && hi != UINT32_MAX &&
        !nc_vm_noaccess_has(k->vm, lo) && !nc_vm_noaccess_has(k->vm, hi);
}

/* Xbox names are counted ANSI strings. XAPI uses the Win32 named-objects
 * directory for CreateEvent/OpenEvent. A missing name is a normal lookup result. */
static uint32_t event_name(NcKernel *k, uint32_t attrs, char name[256], uint32_t *flags)
{
    name[0] = 0;
    *flags = 0;
    if (!attrs) {
        return NC_STATUS_SUCCESS;
    }
    if (!mapped_range(k, attrs, 12)) {
        return NC_STATUS_INVALID_PARAMETER;
    }
    const uint32_t root = nc_vm_rd32(k->vm, attrs);
    const uint32_t str = nc_vm_rd32(k->vm, attrs + 4);
    *flags = nc_vm_rd32(k->vm, attrs + 8);
    if (!str) {
        return NC_STATUS_SUCCESS;
    }
    if (!mapped_range(k, str, 8)) {
        return NC_STATUS_INVALID_PARAMETER;
    }
    const uint32_t len = nc_rd16(nc_vm_host(k->vm, str));
    const uint32_t buffer = nc_vm_rd32(k->vm, str + 4);
    if (!len || len >= 256 || !mapped_range(k, buffer, len) ||
        memchr(nc_vm_host(k->vm, buffer), 0, len)) {
        return NC_STATUS_INVALID_PARAMETER;
    }
    if (root != OB_WIN32_NAMED_OBJECTS || memchr(nc_vm_host(k->vm, buffer), '\\', len)) {
        return STATUS_OBJECT_PATH_NOT_FOUND;
    }
    memcpy(name, nc_vm_host(k->vm, buffer), len);
    name[len] = 0;
    return NC_STATUS_SUCCESS;
}

static uint32_t find_event(NcKernel *k, const char *name, uint32_t flags)
{
    for (unsigned i = 1; i < NC_MAX_HANDLES; i++) {
        const NcHandle h = k->handle_table[i];
        if (!h.object || h.type != NC_OB_EVENT ||
            !(nc_vm_rd32(k->vm, h.object - OB_HEADER + 0xC) & OB_NAMED)) {
            continue;
        }
        const char *other = nc_vm_host(k->vm, h.object + EVENT_BODY_SIZE);
        if ((flags & OB_CASE_INSENSITIVE ? strcasecmp(other, name) : strcmp(other, name)) == 0) {
            return h.object;
        }
    }
    return 0;
}

uint32_t nc_ob_event_create(NcKernel *k, uint32_t attrs, uint32_t out, uint32_t *new_object)
{
    char name[256];
    uint32_t flags;
    const uint32_t status = event_name(k, attrs, name, &flags);
    if (status != NC_STATUS_SUCCESS || !mapped_range(k, out, 4)) {
        return status != NC_STATUS_SUCCESS ? status : NC_STATUS_INVALID_PARAMETER;
    }
    uint32_t object = name[0] ? find_event(k, name, flags) : 0;
    const bool exists = object != 0;
    const uint32_t name_size = name[0] ? (uint32_t)strlen(name) + 1 : 0;
    const uint32_t size = EVENT_BODY_SIZE + name_size;
    if (exists && !(flags & OB_OPEN_IF)) {
        return STATUS_OBJECT_NAME_COLLISION;
    }
    if (!exists) {
        object = nc_ob_create(k, NC_OB_EVENT, size);
        if (!object) {
            return NC_STATUS_INSUFFICIENT_RESOURCES;
        }
    }
    const uint32_t handle = nc_ob_handle(k, object, NC_OB_EVENT);
    if (!handle) {
        if (!exists) {
            k->pool_ob -= OB_HEADER + size;
            nc_pool_free(k, object - OB_HEADER, OB_HEADER + size);
        }
        return NC_STATUS_INSUFFICIENT_RESOURCES;
    }
    if (!exists) {
        /* Keep the name with its guest object so existing state chunks carry it. */
        if (name_size) {
            nc_vm_wr32(k->vm, object - OB_HEADER + 0xC, OB_NAMED);
            memcpy(nc_vm_host(k->vm, object + EVENT_BODY_SIZE), name, name_size);
        }
        *new_object = object;
    }
    nc_vm_wr32(k->vm, out, handle);
    return exists ? STATUS_OBJECT_NAME_EXISTS : NC_STATUS_SUCCESS;
}

/* ObOpenObjectByName(ObjectAttributes, ObjectType, ParseContext, Handle). */
static uint64_t ObOpenObjectByName(NcKernel *k, NcFrame *f, const uint32_t *a)
{
    char name[256];
    uint32_t flags;
    const uint32_t status = event_name(k, a[0], name, &flags);
    if (status != NC_STATUS_SUCCESS || !mapped_range(k, a[3], 4)) {
        return status != NC_STATUS_SUCCESS ? status : NC_STATUS_INVALID_PARAMETER;
    }
    const uint32_t object = name[0] ? find_event(k, name, flags) : 0;
    if (!object) {
        return STATUS_OBJECT_NAME_NOT_FOUND;
    }
    if (a[1] && a[1] != k->type_va[NC_OB_EVENT]) {
        return NC_STATUS_OBJECT_TYPE_MISMATCH;
    }
    const uint32_t handle = nc_ob_handle(k, object, NC_OB_EVENT);
    if (!handle) {
        return NC_STATUS_INSUFFICIENT_RESOURCES;
    }
    nc_vm_wr32(k->vm, a[3], handle);
    return NC_STATUS_SUCCESS;
}

/* Closes a handle; a file's host state goes with its last handle. */
bool nc_ob_close(NcKernel *k, uint32_t handle)
{
    uint32_t i = handle / 4;
    if (handle & 3 || !i || i >= NC_MAX_HANDLES || !k->handle_table[i].object) {
        return false;
    }
    const uint32_t object = k->handle_table[i].object;
    const enum NcObType type = k->handle_table[i].type;
    const uint32_t hdr = object - OB_HEADER;
    const uint32_t count = nc_vm_rd32(k->vm, hdr + 0x4) - 1;
    nc_vm_wr32(k->vm, hdr + 0x4, count);
    k->handle_table[i].object = 0;
    if (!count && (type == NC_OB_FILE || type == NC_OB_SYMLINK)) {
        nc_io_close(k, object);
    }
    if (!count) {
        release(k, object, type);
    }
    return true;
}

/* NtClose(Handle): a file or symbolic link goes with its last handle and
 * reference (release). */
static uint64_t NtClose(NcKernel *k, NcFrame *f, const uint32_t *a)
{
    return nc_ob_close(k, a[0]) ? NC_STATUS_SUCCESS : NC_STATUS_INVALID_HANDLE;
}

/* NtDuplicateObject(SourceHandle, TargetHandle, Options): DUPLICATE_CLOSE_SOURCE is 1.
 * NtCurrentThread (-2) duplicates to a real handle of the running thread. */
static uint64_t NtDuplicateObject(NcKernel *k, NcFrame *f, const uint32_t *a)
{
    enum NcObType type = NC_OB_THREAD;
    uint32_t obj = a[0] == 0xFFFFFFFEu && k->current ? k->current->ethread : nc_ob_lookup(k, a[0], &type);
    if (!obj) {
        return NC_STATUS_INVALID_HANDLE;
    }
    uint32_t h = nc_ob_handle(k, obj, type);
    if (!h) {
        return NC_STATUS_INSUFFICIENT_RESOURCES;
    }
    nc_vm_wr32(k->vm, a[1], h);
    if ((a[2] & 1) && a[0] != 0xFFFFFFFEu) {
        nc_ob_close(k, a[0]);
    }
    return NC_STATUS_SUCCESS;
}

void nc_ob_register(NcKernel *k)
{
    nc_kernel_impl(k, "ObOpenObjectByName", ObOpenObjectByName);
    nc_kernel_impl(k, "NtClose", NtClose);
    nc_kernel_impl(k, "NtDuplicateObject", NtDuplicateObject);
}
