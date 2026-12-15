#include <libchdr/chd.h>
#include <stdio.h>
#include <string.h>

/* A V5 header with no codecs and one 4096-byte hunk. The header-only API
   checks the source size before any compressed map is read or allocated. */
static const uint8_t dvd_header[CHD_V5_HEADER_SIZE] = {
    'M', 'C', 'o', 'm', 'p', 'r', 'H', 'D',
    [11] = CHD_V5_HEADER_SIZE,
    [15] = 5,
    [38] = 0x10,
    [58] = 0x10,
    [62] = 0x08,
};

struct source {
    uint8_t header[sizeof(dvd_header)];
    uint64_t size;
    size_t position;
    unsigned size_calls;
};

static uint64_t source_size(void *opaque)
{
    struct source *source = opaque;
    source->size_calls++;
    return source->size;
}

static size_t read_header(void *dest, size_t width, size_t count, void *opaque)
{
    struct source *source = opaque;
    if (!width || source->position >= sizeof(source->header))
        return 0;
    const size_t available = (sizeof(source->header) - source->position) / width;
    if (available < count)
        count = available;
    const size_t bytes = count * width;
    memcpy(dest, source->header + source->position, bytes);
    source->position += bytes;
    return count;
}

static int close_header(void *opaque)
{
    (void)opaque;
    return 0;
}

static int seek_header(void *opaque, int64_t offset, int whence)
{
    struct source *source = opaque;
    if (whence != SEEK_SET || offset < 0 || (uint64_t)offset > sizeof(source->header))
        return -1;
    source->position = (size_t)offset;
    return 0;
}

static const core_file_callbacks callbacks = {source_size, read_header, close_header, seek_header};

static int check_case(const char *label, struct source *source, chd_error expected)
{
    chd_header header;
    const chd_error actual = chd_read_header_core_file_callbacks(&callbacks, source, &header);
    if (source->size_calls != 1 || actual != expected) {
        fprintf(stderr, "%s: size calls %u, expected one. Header status %d, expected %d.\n",
                label, source->size_calls, actual, expected);
        return 1;
    }
    return 0;
}

int main(void)
{
    struct source valid = {.size = sizeof(dvd_header)};
    memcpy(valid.header, dvd_header, sizeof(dvd_header));
    struct source map_too_large = valid;
    /* 4096 hunks cannot fit a map in a source of 124 bytes. */
    map_too_large.header[36] = 1;
    map_too_large.header[38] = 0;
    struct source unsized = valid;
    unsized.size = UINT64_MAX;

    int failed = check_case("valid header", &valid, CHDERR_NONE);
    failed |= check_case("oversized map", &map_too_large, CHDERR_INVALID_DATA);
    failed |= check_case("failed file size lookup", &unsized, CHDERR_INVALID_FILE);
    if (!failed)
        puts("PASS: header-only validation uses the source size and rejects an oversized map");
    return failed;
}
