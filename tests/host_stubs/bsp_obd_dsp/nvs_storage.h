#pragma once
#include <stdint.h>
#include <stdbool.h>
#include "app_obd_dsp/fuel_estimator.h"
void nvs_stat_update_speed(uint8_t speed, uint32_t dt_ms);
void nvs_fuel_update(const fuel_sample_t *sample, uint32_t dt);
int nvs_fuel_save(void);
#ifndef TEST_OTA_CHECKPOINT
static inline bool nvs_ota_checkpoint_clean(void) { return true; }
#else
bool nvs_ota_checkpoint_clean(void);
#endif
static inline void nvs_refuel_observe_fuel_level(uint16_t raw_x100, int16_t median_x100,
                                   bool new_window, bool update_anchor)
{ (void)raw_x100; (void)median_x100; (void)new_window; (void)update_anchor; }
