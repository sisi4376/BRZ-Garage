// The tail of bootmedia holds two alternating snapshots. Each starts with one
// sector containing a commit record and a checked frame index. Only the most
// recent committed snapshot is visible, including a restore-to-logo record.
#include "boot_overlay_store.h"
#include "boot_overlay.h"

#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include "esp_heap_caps.h"
#include "esp_partition.h"
#include "esp_rom_crc.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

#define SECTOR 0x1000u
#define SLOT_SIZE (SECTOR + BOOT_OVERLAY_PACKAGE_MAX)
#define COMMIT_MAGIC 0x314A5242u // BRJ1

typedef struct {
    uint32_t magic, generation, kind, size, index_crc, crc;
} commit_t;
_Static_assert(sizeof(commit_t) + sizeof(boot_overlay_info_t) <= SECTOR, "boot index must fit");

static atomic_int s_selection = -1; // also read by the independent GATT task
static const uint8_t *s_mapping;
static esp_partition_mmap_handle_t s_handle;
static commit_t s_commit;

static uint32_t crc32(const void *p, size_t n)
{
    return esp_rom_crc32_le(0, p, n);
}

static const esp_partition_t *partition(void)
{
    const esp_partition_t *p = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, 0x82, "bootmedia");
    return p && p->size >= BOOT_OVERLAY_RESERVED ? p : NULL;
}

static size_t slot_base(const esp_partition_t *p, unsigned slot)
{
    return p->size - BOOT_OVERLAY_RESERVED + slot * SLOT_SIZE;
}

// Treat read errors differently from blank/invalid records. In particular
// an OTA operation must never erase a slot that we failed to inspect.
static bool latest(const esp_partition_t *p, int *slot, commit_t *record)
{
    *slot = -1;
    for (int i = 0; i < 2; ++i) {
        commit_t candidate;
        if (esp_partition_read(p, slot_base(p, i), &candidate, sizeof(candidate)) != ESP_OK)
            return false;
        if (candidate.magic != COMMIT_MAGIC ||
            candidate.crc != crc32(&candidate, offsetof(commit_t, crc)) ||
            candidate.kind > 2 || candidate.size > BOOT_OVERLAY_PACKAGE_MAX ||
            (candidate.kind == 0 ? candidate.size != 0 : candidate.size <= BOOT_OVERLAY_HEADER_SIZE))
            continue;
        if (*slot < 0 || (int32_t)(candidate.generation - record->generation) > 0) {
            *record = candidate;
            *slot = i;
        }
    }
    return true;
}

void boot_overlay_store_init(void)
{
    const esp_partition_t *p = partition();
    int slot;
    if (!p || !latest(p, &slot, &s_commit) || slot < 0) return;
    s_selection = (int)s_commit.kind;
    if (!s_selection) return;
    const void *map;
    if (esp_partition_mmap(p, slot_base(p, slot), SECTOR + s_commit.size,
                           ESP_PARTITION_MMAP_DATA, &map, &s_handle) == ESP_OK)
        s_mapping = map;
    else
        s_selection = 0;
}

int boot_overlay_selection(void) { return s_selection; }

void boot_overlay_close(void)
{
    if (s_mapping) {
        esp_partition_munmap(s_handle);
        s_mapping = NULL;
    }
}

static bool valid_timing(const boot_overlay_info_t *info)
{
    if (info->kind == 1) return info->duration_ms == 2000 && info->frame_count == 1;
    return info->kind == 2 && info->duration_ms > 0 && info->duration_ms <= 10000 &&
           info->frame_count == (info->duration_ms + BOOT_OVERLAY_FRAME_MS - 1) / BOOT_OVERLAY_FRAME_MS;
}

bool boot_overlay_open(boot_overlay_info_t *info)
{
    if (!s_mapping || !info) return false;
    memcpy(info, s_mapping + sizeof(commit_t), sizeof(*info));
    return crc32(info, sizeof(*info)) == s_commit.index_crc &&
           info->kind == s_commit.kind && valid_timing(info);
}

bool boot_overlay_read_frame(const boot_overlay_info_t *info, uint32_t index,
                             uint8_t *dst, size_t capacity, size_t *out_size)
{
    if (!s_mapping || !info || !dst || !out_size ||
        index >= info->frame_count || index >= BOOT_OVERLAY_FRAMES) return false;
    const boot_overlay_frame_t *f = &info->frames[index];
    if (!f->size || f->size > capacity || f->size > BOOT_OVERLAY_FRAME_MAX ||
        f->offset > s_commit.size || f->size > s_commit.size - f->offset) return false;
    memcpy(dst, s_mapping + SECTOR + f->offset, f->size);
    if (crc32(dst, f->size) != f->crc) return false;
    *out_size = f->size;
    return true;
}

static uint32_t le32(const uint8_t *p)
{
    return p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24;
}

// BRZJ, kind, duration_ms, frame_count, side, then repeated [length, JPEG].
// Validate every frame with the playback decoder before touching flash.
static bool build_index(boot_overlay_info_t *info, const uint8_t *data, size_t size)
{
    if (!data || size <= BOOT_OVERLAY_HEADER_SIZE || size > BOOT_OVERLAY_PACKAGE_MAX ||
        memcmp(data, "BRZJ", 4) || le32(data + 16) != BOOT_OVERLAY_SIDE) return false;
    info->kind = le32(data + 4);
    info->duration_ms = le32(data + 8);
    info->frame_count = le32(data + 12);
    if (!valid_timing(info)) return false;

    size_t pos = BOOT_OVERLAY_HEADER_SIZE;
    for (uint32_t i = 0; i < info->frame_count; ++i) {
        if (size - pos < 4) return false;
        uint32_t n = le32(data + pos);
        pos += 4;
        if (n < 4 || n > BOOT_OVERLAY_FRAME_MAX || n > size - pos ||
            data[pos] != 0xff || data[pos + 1] != 0xd8 ||
            data[pos + n - 2] != 0xff || data[pos + n - 1] != 0xd9) return false;
        info->frames[i] = (boot_overlay_frame_t){pos, n, crc32(data + pos, n)};
        pos += n;
    }
    if (pos != size) return false;
    void *pixels = heap_caps_aligned_alloc(16, BOOT_OVERLAY_SIDE * BOOT_OVERLAY_SIDE * 2,
                                           MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!pixels) return false;
    bool valid = true;
    for (uint32_t i = 0; valid && i < info->frame_count; ++i) {
        const boot_overlay_frame_t *f = &info->frames[i];
        valid = boot_overlay_decode(data + f->offset, f->size, pixels);
        if ((i & 3u) == 3u) vTaskDelay(1);
    }
    free(pixels);
    return valid;
}

// Internal-RAM bounce buffer. Give Wi-Fi a chance to run between erase blocks.
static bool write_checked(const esp_partition_t *p, size_t off, const void *source,
                          size_t size, uint8_t *scratch)
{
    const uint8_t *data = source;
    while (size) {
        size_t n = size < SECTOR ? size : SECTOR;
        memcpy(scratch, data, n);
        if (esp_partition_write(p, off, scratch, n) != ESP_OK ||
            esp_partition_read(p, off, scratch, n) != ESP_OK || memcmp(scratch, data, n))
            return false;
        off += n;
        data += n;
        size -= n;
    }
    return true;
}

static bool commit(const boot_overlay_info_t *info, const uint8_t *data, size_t size)
{
    const esp_partition_t *p = partition();
    int active;
    commit_t previous = {0};
    if (!p || !latest(p, &active, &previous)) return false;
    size_t base = slot_base(p, active == 1 ? 0 : 1);
    // First migration starts in the last slot. Preserve the old raw video
    // until commit even on a device with an unusually large legacy stream.
    if (active < 0) {
        char manifest[1025];
        if (esp_partition_read(p, 0, manifest, sizeof(manifest) - 1) != ESP_OK) return false;
        manifest[sizeof(manifest) - 1] = 0;
        if (manifest[0] >= 'a' && manifest[0] <= 'z') {
            const char *field = strstr(manifest, "binary_size=");
            if (field && strtoul(field + strlen("binary_size="), NULL, 10) > base - SECTOR)
                return false;
        }
    }
    commit_t record = {
        .magic = COMMIT_MAGIC, .generation = previous.generation + 1,
        .kind = info ? info->kind : 0, .size = size,
        .index_crc = info ? crc32(info, sizeof(*info)) : 0,
    };
    record.crc = crc32(&record, offsetof(commit_t, crc));
    uint8_t *scratch = heap_caps_malloc(SECTOR, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
    if (!scratch) return false;
    bool ok = esp_partition_erase_range(p, base, SECTOR) == ESP_OK;
    for (size_t pos = 0; ok && pos < size;) {
        size_t n = size - pos;
        if (n > 65536) n = 65536;
        size_t off = base + SECTOR + pos;
        size_t erase = (n + SECTOR - 1) & ~(SECTOR - 1);
        ok = esp_partition_erase_range(p, off, erase) == ESP_OK &&
             write_checked(p, off, data + pos, n, scratch);
        pos += n;
        vTaskDelay(1);
    }
    if (ok && info)
        ok = write_checked(p, base + sizeof(record), info, sizeof(*info), scratch);
    if (ok) ok = write_checked(p, base, &record, sizeof(record), scratch);
    free(scratch);
    return ok;
}

bool boot_overlay_install(const uint8_t *data, size_t size)
{
    boot_overlay_info_t *info = calloc(1, sizeof(*info));
    bool ok = info && build_index(info, data, size) && commit(info, data, size);
    free(info);
    return ok;
}

bool boot_overlay_restore_default(void)
{
    return commit(NULL, NULL, 0);
}
