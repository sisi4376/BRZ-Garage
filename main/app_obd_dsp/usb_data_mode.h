#pragma once
#include <stdbool.h>
#include "esp_err.h"

/* Call once after NVS initialization, before the UI starts. Missing/corrupt
 * preferences keep USB enabled. Never changes eFuses or download-mode USB. */
esp_err_t usb_data_mode_init(void);
bool usb_data_mode_is_enabled(void);

/* UI-task only. Commit the preference before changing the live connection.
 * No reboot, host wait, recorder lock, or USB clock gating is performed. */
esp_err_t usb_data_mode_set_enabled(bool enabled);
