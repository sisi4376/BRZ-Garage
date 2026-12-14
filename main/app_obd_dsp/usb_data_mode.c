#include "usb_data_mode.h"
#include "sdkconfig.h"

#if CONFIG_OBD_BOARD_AMOLED_175 && CONFIG_IDF_TARGET_ESP32S3
#include "nvs.h"
#include "hal/usb_serial_jtag_ll.h"

/* Separate key: no changes to the phone protocol or legacy config layout.
 * Old firmware ignores this key and restores its usual USB behavior. */
#define USB_MODE_NAMESPACE "cfg"
#define USB_MODE_KEY "usbdata"

static bool s_enabled = true;
static bool s_initialized;

static void apply_connection(bool enabled)
{
    const usb_serial_jtag_pull_override_vals_t pulls = {
        .dp_pu = enabled, .dp_pd = false, .dm_pu = false, .dm_pd = false,
    };
    /* Remove D+ attachment signaling as well as the data pads. Keep the
     * peripheral clock on: IDF's console/tick hook still reads its registers.
     * Re-enabling the pull-up lets the host enumerate the original interface. */
    usb_serial_jtag_ll_phy_enable_pull_override(&pulls);
    usb_serial_jtag_ll_phy_enable_pad(enabled);
    s_enabled = enabled;
}

esp_err_t usb_data_mode_init(void)
{
    if (s_initialized) return ESP_OK;
    nvs_handle_t handle;
    uint8_t stored = 1;
    esp_err_t err = nvs_open(USB_MODE_NAMESPACE, NVS_READONLY, &handle);
    if (err == ESP_OK) {
        err = nvs_get_u8(handle, USB_MODE_KEY, &stored);
        nvs_close(handle);
    }
    /* A missing key/namespace is the normal first boot, not an error. */
    if (err == ESP_ERR_NVS_NOT_FOUND) err = ESP_OK;
    apply_connection(err == ESP_OK && stored == 0 ? false : true);
    s_initialized = true;
    return err;
}

bool usb_data_mode_is_enabled(void)
{
    return s_enabled;
}

esp_err_t usb_data_mode_set_enabled(bool enabled)
{
    if (!s_initialized) return ESP_ERR_INVALID_STATE;
    if (enabled == s_enabled) return ESP_OK;
    nvs_handle_t handle;
    esp_err_t err = nvs_open(USB_MODE_NAMESPACE, NVS_READWRITE, &handle);
    if (err != ESP_OK) return err;
    err = nvs_set_u8(handle, USB_MODE_KEY, enabled ? 1 : 0);
    if (err == ESP_OK) err = nvs_commit(handle);
    nvs_close(handle);
    if (err != ESP_OK) return err;
    apply_connection(enabled);
    return ESP_OK;
}
#else
esp_err_t usb_data_mode_init(void) { return ESP_OK; }
bool usb_data_mode_is_enabled(void) { return true; }
esp_err_t usb_data_mode_set_enabled(bool enabled)
{
    (void)enabled;
    return ESP_ERR_NOT_SUPPORTED;
}
#endif
