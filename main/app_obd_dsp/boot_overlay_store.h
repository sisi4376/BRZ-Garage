#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define BOOT_OVERLAY_SIDE         320u
#define BOOT_OVERLAY_FRAME_MS     100u
#define BOOT_OVERLAY_FRAME_MAX    131072u
#define BOOT_OVERLAY_FRAMES       100u
#define BOOT_OVERLAY_HEADER_SIZE  20u
#define BOOT_OVERLAY_PACKAGE_MAX  0x280000u
#define BOOT_OVERLAY_RESERVED     (2u * (0x1000u + BOOT_OVERLAY_PACKAGE_MAX))

typedef struct {
    uint32_t offset, size, crc;
} boot_overlay_frame_t;

typedef struct {
    uint32_t kind, duration_ms, frame_count;
    boot_overlay_frame_t frames[BOOT_OVERLAY_FRAMES];
} boot_overlay_info_t;

// Called once on the internal LVGL stack. The decoder only accesses mapped bytes.
void boot_overlay_store_init(void);
int boot_overlay_selection(void); // -1 legacy, 0 built-in logo, 1 still, 2 animation
bool boot_overlay_open(boot_overlay_info_t *info);
bool boot_overlay_read_frame(const boot_overlay_info_t *info, uint32_t index,
                             uint8_t *dst, size_t capacity, size_t *out_size);
void boot_overlay_close(void);

// OTA mode only. The old slot remains valid until the final commit record.
bool boot_overlay_install(const uint8_t *package, size_t size);
bool boot_overlay_restore_default(void);
