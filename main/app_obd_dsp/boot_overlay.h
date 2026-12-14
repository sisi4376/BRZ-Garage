#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

// Shared with the installer. Output is a 16-byte-aligned 320x320 RGB565 buffer.
bool boot_overlay_decode(const uint8_t *data, size_t len, void *out_rgb565);

// One-shot, called from the UI at boot. The first-frame callback runs on the LVGL task.
void boot_overlay_start(void (*on_shown)(void));
