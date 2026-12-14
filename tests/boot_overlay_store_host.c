#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "app_obd_dsp/boot_overlay_store.h"

#define ESP_OK 0
#define ESP_PARTITION_TYPE_DATA 1
#define ESP_PARTITION_MMAP_DATA 0
#define MALLOC_CAP_INTERNAL 1
#define MALLOC_CAP_SPIRAM 2
#define MALLOC_CAP_8BIT 4
#define heap_caps_malloc(n, caps) malloc(n)
#define heap_caps_aligned_alloc(alignment, n, caps) malloc(n)
typedef struct { size_t size; } esp_partition_t;
typedef uint32_t esp_partition_mmap_handle_t;
static uint8_t flash[0x9e0000];
static const esp_partition_t part = {sizeof(flash)};
static int fail_at, writes, reads, maps, decodes;
static const esp_partition_t *esp_partition_find_first(int type, int sub, const char *name) {
    assert(type == 1 && sub == 0x82 && !strcmp(name, "bootmedia"));
    return &part;
}
static int esp_partition_read(const esp_partition_t *p, size_t off, void *dst, size_t n) {
    assert(off + n <= p->size);
    ++reads;
    memcpy(dst, flash + off, n);
    return 0;
}
static int esp_partition_mmap(const esp_partition_t *p, size_t off, size_t n, int type,
                              const void **ptr, esp_partition_mmap_handle_t *handle) {
    assert(off + n <= p->size && !type && maps == 0);
    *ptr = flash + off;
    *handle = ++maps;
    return 0;
}
static void esp_partition_munmap(esp_partition_mmap_handle_t handle) {
    assert(handle == 1 && maps == 1);
    --maps;
}
static int esp_partition_write(const esp_partition_t *p, size_t off, const void *src, size_t n) {
    assert(off + n <= p->size && n && n <= 4096);
    int torn = ++writes == fail_at;
    memcpy(flash + off, src, torn ? n / 2 : n);
    return torn;
}
static int esp_partition_erase_range(const esp_partition_t *p, size_t off, size_t n) {
    assert(off + n <= p->size && off % 4096 == 0 && n % 4096 == 0);
    if (++writes == fail_at) return 1;
    memset(flash + off, 0xff, n);
    return 0;
}
static uint32_t esp_rom_crc32_le(uint32_t seed, const uint8_t *data, size_t n) {
    uint32_t x = ~seed;
    while (n--) {
        x ^= *data++;
        for (int bit = 0; bit < 8; ++bit) x = (x >> 1) ^ ((x & 1) ? 0xedb88320u : 0);
    }
    return ~x;
}

#include "app_obd_dsp/boot_overlay_store.c"

bool boot_overlay_decode(const uint8_t *data, size_t len, void *out) {
    ++decodes;
    return out && len >= 5 && data[2] != 0xee;
}

static void reboot(int expected) {
    boot_overlay_close();
    s_selection = -1;
    reads = 0;
    boot_overlay_store_init();
    assert(boot_overlay_selection() == expected && reads == 2);
}

static uint8_t package[BOOT_OVERLAY_PACKAGE_MAX + 1];
static size_t make_package(int kind, uint32_t ms, uint32_t count, uint32_t bytes) {
    uint32_t hdr[] = {kind, ms, count, 320};
    memcpy(package, "BRZJ", 4);
    memcpy(package + 4, hdr, 16);
    size_t pos = 20;
    for (unsigned i = 0; i < count; ++i) {
        memcpy(package + pos, &bytes, 4);
        pos += 4;
        package[pos] = 0xff;
        package[pos + 1] = 0xd8;
        package[pos + 2] = i;
        package[pos + bytes - 2] = 0xff;
        package[pos + bytes - 1] = 0xd9;
        pos += bytes;
    }
    return pos;
}

int main(void) {
    memset(flash, 0xff, sizeof(flash));
    reboot(-1);
    boot_overlay_info_t info;
    assert(!boot_overlay_open(&info));
    size_t n = make_package(1, 2000, 1, 8);
    assert(boot_overlay_install(package, n));
    reboot(1);
    assert(boot_overlay_open(&info) && info.frame_count == 1);

    writes = 0;
    n = make_package(2, 10001, 100, 8);
    assert(!boot_overlay_install(package, n));
    n = make_package(2, 200, 1, 8);
    assert(!boot_overlay_install(package, n));
    n = make_package(1, 2000, 1, BOOT_OVERLAY_FRAME_MAX + 1);
    assert(!boot_overlay_install(package, n));
    n = make_package(2, 101, 2, 8);
    assert(!boot_overlay_install(package, n - 1));
    assert(!boot_overlay_install(package, n + 1));
    assert(!boot_overlay_install(package, sizeof(package)));
    package[n - 6] = 0xee;
    assert(!boot_overlay_install(package, n)); // bad second JPEG
    assert(!writes);

    // Fail both erases and tear each of data, index and final commit writes.
    n = make_package(2, 101, 2, 8);
    for (fail_at = 1; fail_at <= 5; ++fail_at) {
        writes = 0;
        assert(!boot_overlay_install(package, n));
        reboot(1);
        assert(boot_overlay_open(&info) && info.kind == 1);
    }
    fail_at = decodes = 0;
    n = make_package(2, 10000, 100, 26210);
    assert(boot_overlay_install(package, n) && decodes == 100);
    reboot(2);
    assert(boot_overlay_open(&info) && info.frame_count == 100);
    uint8_t dst[26210];
    size_t size;
    assert(!boot_overlay_read_frame(&info, 100, dst, sizeof(dst), &size));
    assert(!boot_overlay_read_frame(&info, 0, dst, 4, &size));
    // Direct skip to the last frame, no further partition reads or decoding.
    assert(boot_overlay_read_frame(&info, 99, dst, sizeof(dst), &size));
    assert(size == sizeof(dst) && dst[2] == 99 && reads == 2 && decodes == 100);
    flash[slot_base(&part, 0) + SECTOR + info.frames[99].offset + 7] ^= 1;
    assert(!boot_overlay_read_frame(&info, 99, dst, sizeof(dst), &size));
    flash[slot_base(&part, 0) + sizeof(commit_t)] ^= 1;
    assert(!boot_overlay_open(&info));
    assert(boot_overlay_restore_default());
    reboot(0);
    assert(!boot_overlay_open(&info) && !maps);
    return 0;
}
