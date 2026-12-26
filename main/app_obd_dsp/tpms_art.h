#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define TPMS_ART_BYTES (1024u + 132u * 276u)
#define TPMS_ART_SLOT 0xA000u
#define TPMS_ART_RESERVED (2u * TPMS_ART_SLOT)
#define TPMS_ART_MTU_PAYLOAD 244u

void tpms_art_init(void);
void tpms_art_status(uint8_t out[10], uint16_t capacity);
bool tpms_art_write(uint16_t owner, const uint8_t *packet, size_t size);
void tpms_art_disconnect(uint16_t owner);
// Called only by LVGL. Returns true on a change, including a switch to factory art.
bool tpms_art_refresh(uint8_t body, const uint8_t **pixels);
