// One LVGL indexed image. The phone prepares every pixel, including paint and trim.
// Slots sit immediately BEFORE the boot overlay slots. Never move older snapshots.
#include "tpms_art.h"
#include "boot_overlay_store.h"
#include "vehicle_profiles.h"
#include "esp_heap_caps.h"
#include "esp_partition.h"
#include "esp_rom_crc.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/semphr.h"
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>

#define MAGIC 0x31504D54u // TMP1
#define SECTOR 4096u
typedef struct {
    uint32_t magic, sequence, body, image_crc, header_crc;
} record_t;
_Static_assert(sizeof(record_t) + TPMS_ART_BYTES <= TPMS_ART_SLOT, "TPMS slot too small");

static const esp_partition_t *part;
static size_t base;
static int active = -1;
static record_t saved, incoming;
static uint8_t *current, *staging, *display;
static SemaphoreHandle_t lock;
static atomic_bool ready, committing;
// Only touched by the serialized GATT callbacks.
static uint16_t sender, received;
static bool receiving;

static uint8_t body_id(void)
{
    const vehicle_profile_t *profile = vehicle_profile_get_active();
    if (!profile) return 0;
    return profile->generation == BRZ_ZC6 ? 1 : profile->generation == BRZ_ZD8 ? 2 : 0;
}

static uint32_t crc(const void *p, size_t len)
{
    return esp_rom_crc32_le(0, p, len);
}

static bool read_slots(void)
{
    for (int i = 0; i < 2; ++i) {
        size_t pos = base + i * TPMS_ART_SLOT;
        record_t r;
        if (esp_partition_read(part, pos, &r, sizeof(r)) != ESP_OK) return false;
        if (r.magic != MAGIC || (r.body != 1 && r.body != 2) ||
            r.header_crc != crc(&r, offsetof(record_t, header_crc)) ||
            (active >= 0 && (int32_t)(r.sequence - saved.sequence) <= 0)) continue;
        if (esp_partition_read(part, pos + sizeof(r), staging, TPMS_ART_BYTES) != ESP_OK) return false;
        if (r.image_crc != crc(staging, TPMS_ART_BYTES)) continue;
        active = i;
        saved = r;
        memcpy(current, staging, TPMS_ART_BYTES);
    }
    return true;
}

void tpms_art_init(void)
{
    part = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, 0x82, "bootmedia");
    if (!part || part->size < BOOT_OVERLAY_RESERVED + TPMS_ART_RESERVED + SECTOR) return;
    base = part->size - BOOT_OVERLAY_RESERVED - TPMS_ART_RESERVED;
    current = heap_caps_malloc(3 * TPMS_ART_BYTES, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!current) return;
    staging = current + TPMS_ART_BYTES;
    display = staging + TPMS_ART_BYTES;
    if (!read_slots() || !(lock = xSemaphoreCreateMutex())) {
        free(current);
        return;
    }
    ready = true;
}

// Legacy raw animations can predate the overlay reservation. For manifests
// without a length only claim an erased slot, or a previous TPMS slot.
static bool safe_slot(size_t pos, uint8_t *buf)
{
    if (esp_partition_read(part, 0, buf, SECTOR) != ESP_OK) return false;
    if (buf[0] < 'a' || buf[0] > 'z') return true;
    buf[SECTOR-1] = 0;
    const char *field = strstr((char *)buf, "binary_size=");
    if (field) {
        unsigned long bytes = strtoul(field + strlen("binary_size="), NULL, 10);
        if (bytes) return bytes <= base - SECTOR;
    }
    for (size_t i = 0; i < TPMS_ART_SLOT; i += SECTOR) {
        if (esp_partition_read(part, pos + i, buf, SECTOR) != ESP_OK) return false;
        if (!i && !memcmp(buf, "TMP1", 4)) return true;
        for (size_t j = 0; j < SECTOR; ++j) if (buf[j] != 0xff) return false;
    }
    return true;
}

static bool persist(size_t pos, uint8_t *buf)
{
    if (!safe_slot(pos, buf) || esp_partition_erase_range(part, pos, TPMS_ART_SLOT) != ESP_OK)
        return false;
    for (size_t i = 0; i < TPMS_ART_BYTES; i += SECTOR) {
        size_t n = TPMS_ART_BYTES - i;
        if (n > SECTOR) n = SECTOR;
        size_t dest = pos + sizeof(record_t) + i;
        memcpy(buf, staging + i, n);
        if (esp_partition_write(part, dest, buf, n) != ESP_OK ||
            esp_partition_read(part, dest, buf, n) != ESP_OK ||
            memcmp(buf, staging + i, n)) return false;
    }
    record_t check;
    incoming.header_crc = crc(&incoming, offsetof(record_t, header_crc));
    return esp_partition_write(part, pos, &incoming, sizeof(incoming)) == ESP_OK &&
           esp_partition_read(part, pos, &check, sizeof(check)) == ESP_OK &&
           !memcmp(&incoming, &check, sizeof(check));
}

static void commit_task(void *arg)
{
    (void)arg;
    int slot = active == 0 ? 1 : 0;
    uint8_t *buf = heap_caps_malloc(SECTOR, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
    if (buf && incoming.body == body_id() && crc(staging, TPMS_ART_BYTES) == incoming.image_crc &&
        persist(base + slot * TPMS_ART_SLOT, buf)) {
        xSemaphoreTake(lock, portMAX_DELAY);
        active = slot;
        saved = incoming;
        memcpy(current, staging, TPMS_ART_BYTES);
        xSemaphoreGive(lock);
    }
    free(buf);
    committing = false;
    vTaskDelete(NULL);
}

// Read: version, active body, flags (busy, saved), reserved, saved CRC32, ATT payload.
void tpms_art_status(uint8_t out[10], uint16_t capacity)
{
    memset(out, 0, 10);
    if (!ready) return;
    xSemaphoreTake(lock, portMAX_DELAY);
    out[0] = 1;
    out[1] = body_id();
    out[2] = committing ? 1 : 0;
    if (active >= 0 && saved.body == out[1]) {
        out[2] |= 2;
        memcpy(out + 4, &saved.image_crc, 4);
    }
    memcpy(out + 8, &capacity, 2);
    xSemaphoreGive(lock);
}

// BEGIN [1,body,size16,crc32], DATA [2,body,offset16,pixels...], all little endian.
bool tpms_art_write(uint16_t owner, const uint8_t *p, size_t n)
{
    if (!ready || committing || !p || n < 5 || n > TPMS_ART_MTU_PAYLOAD ||
        !p[1] || p[1] != body_id()) return false;
    uint16_t offset = p[2] | ((uint16_t)p[3] << 8);
    if (p[0] == 1 && n == 8 && offset == TPMS_ART_BYTES) {
        incoming = (record_t){.magic = MAGIC, .body = p[1], .sequence = saved.sequence + 1};
        memcpy(&incoming.image_crc, p + 4, 4);
        receiving = true;
        sender = owner;
        received = 0;
        return true;
    }
    if (!receiving || sender != owner || p[0] != 2 || p[1] != incoming.body ||
        offset != received || n - 4 > TPMS_ART_BYTES - received) return false;
    memcpy(staging + received, p + 4, n - 4);
    received += n - 4;
    if (received != TPMS_ART_BYTES) return true;
    receiving = false;
    if (saved.body == incoming.body && saved.image_crc == incoming.image_crc)
        return !memcmp(staging, current, TPMS_ART_BYTES);
    committing = true;
    if (xTaskCreate(commit_task, "tpms_art", 4096, NULL, 2, NULL) == pdPASS) return true;
    committing = false;
    return false;
}

void tpms_art_disconnect(uint16_t owner)
{
    if (owner == sender) receiving = false;
}

bool tpms_art_refresh(uint8_t body, const uint8_t **pixels)
{
    static uint32_t sequence;
    static uint8_t last_body;
    if (!ready) return false;
    xSemaphoreTake(lock, portMAX_DELAY);
    bool changed = last_body != body || sequence != saved.sequence;
    if (changed) {
        last_body = body;
        sequence = saved.sequence;
        *pixels = NULL;
        if (active >= 0 && saved.body == body) {
            memcpy(display, current, TPMS_ART_BYTES);
            *pixels = display;
        }
    }
    xSemaphoreGive(lock);
    return changed;
}
