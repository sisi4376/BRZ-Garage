"""Exercise the production USB preference/controller with storage faults.

Host tests verify policy and hardware calls, not electrical USB enumeration.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class UsbDataModeTest(unittest.TestCase):
    def run_controller(self, enabled, harness):
        compiler = os.environ.get('HOST_CC') or shutil.which('gcc')
        self.assertIsNotNone(compiler, 'HOST_CC or gcc required')
        headers = {
            'sdkconfig.h': f'#define CONFIG_OBD_BOARD_AMOLED_175 {enabled}\n'
                           '#define CONFIG_IDF_TARGET_ESP32S3 1\n',
            'esp_err.h': '''#pragma once
typedef int esp_err_t;
#define ESP_OK 0
#define ESP_FAIL -1
#define ESP_ERR_INVALID_STATE 2
#define ESP_ERR_NOT_SUPPORTED 3
#define ESP_ERR_NVS_NOT_FOUND 4
''',
            'nvs.h': '''#pragma once
#include <stdint.h>
#include "esp_err.h"
typedef int nvs_handle_t;
#define NVS_READONLY 0
#define NVS_READWRITE 1
esp_err_t nvs_open(const char *, int, nvs_handle_t *);
esp_err_t nvs_get_u8(nvs_handle_t, const char *, uint8_t *);
esp_err_t nvs_set_u8(nvs_handle_t, const char *, uint8_t);
esp_err_t nvs_commit(nvs_handle_t);
void nvs_close(nvs_handle_t);
''',
            'hal/usb_serial_jtag_ll.h': '''#pragma once
#include <stdbool.h>
typedef struct { bool dp_pu, dm_pu, dp_pd, dm_pd; } usb_serial_jtag_pull_override_vals_t;
void usb_serial_jtag_ll_phy_enable_pull_override(const usb_serial_jtag_pull_override_vals_t *);
void usb_serial_jtag_ll_phy_enable_pad(bool);
''',
        }
        env = dict(os.environ, PATH=str(Path(compiler).parent) + os.pathsep + os.environ['PATH'])
        with tempfile.TemporaryDirectory(prefix='usb-mode-host-') as tmp:
            folder = Path(tmp)
            for name, text in headers.items():
                path = folder / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding='utf-8')
            path = folder / 'test.c'
            path.write_text(harness, encoding='utf-8')
            exe = folder / 'test.exe'
            result = subprocess.run([compiler, '-std=c11', '-Wall', '-Wextra', '-Werror',
                                     '-I' + str(folder), '-I' + str(ROOT / 'firmware/main'),
                                     str(path), '-o', str(exe)], env=env, capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            result = subprocess.run([str(exe)], env=env, capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_live_switch_reboot_restore_and_storage_failures(self):
        self.run_controller(1, r'''
#include <assert.h>
#include <string.h>
#include "app_obd_dsp/usb_data_mode.c"
static int opens, closes, sets, commits, applies, pulls;
static int open_error, get_error, set_error, commit_error;
static int present, stored, pending;
static bool pad_enabled, pull_enabled;
esp_err_t nvs_open(const char *ns, int mode, nvs_handle_t *h) {
    assert(!strcmp(ns, "cfg")); assert(mode == NVS_READONLY || mode == NVS_READWRITE);
    opens++; if (open_error) return open_error; *h = 7; return ESP_OK;
}
esp_err_t nvs_get_u8(nvs_handle_t h, const char *key, uint8_t *value) {
    assert(h == 7 && !strcmp(key, "usbdata"));
    if (get_error) return get_error;
    if (!present) return ESP_ERR_NVS_NOT_FOUND;
    *value = stored; return ESP_OK;
}
esp_err_t nvs_set_u8(nvs_handle_t h, const char *key, uint8_t value) {
    assert(h == 7 && !strcmp(key, "usbdata") && value <= 1);
    sets++; if (set_error) return set_error; pending = value; return ESP_OK;
}
esp_err_t nvs_commit(nvs_handle_t h) {
    assert(h == 7); commits++; if (commit_error) return commit_error;
    stored = pending; present = 1; return ESP_OK;
}
void nvs_close(nvs_handle_t h) { assert(h == 7); closes++; }
void usb_serial_jtag_ll_phy_enable_pull_override(const usb_serial_jtag_pull_override_vals_t *p) {
    assert(!p->dp_pd && !p->dm_pd && !p->dm_pu);
    pull_enabled = p->dp_pu; pulls++;
}
void usb_serial_jtag_ll_phy_enable_pad(bool enabled) {
    assert(pulls == applies + 1 && pull_enabled == enabled);
    /* At runtime, preference must already be committed before detach/attach. */
    if (s_initialized) assert(present && stored == (int)enabled);
    pad_enabled = enabled; applies++;
}
static void boot(void) { s_initialized = false; s_enabled = true; }
static void expect(bool enabled) {
    assert(usb_data_mode_is_enabled() == enabled);
    assert(pad_enabled == enabled && pull_enabled == enabled);
}
int main(void) {
    assert(usb_data_mode_set_enabled(false) == ESP_ERR_INVALID_STATE);
    assert(!opens && !applies);
    assert(usb_data_mode_init() == ESP_OK); expect(true);
    assert(opens == 1 && closes == 1 && !sets && !commits);
    assert(usb_data_mode_init() == ESP_OK && opens == 1 && applies == 1);
    assert(usb_data_mode_set_enabled(true) == ESP_OK && !sets);
    assert(usb_data_mode_set_enabled(false) == ESP_OK); expect(false);
    assert(stored == 0 && sets == 1 && commits == 1);
    boot(); assert(usb_data_mode_init() == ESP_OK); expect(false);
    assert(sets == 1); /* Boot restores the preference without rewriting flash. */
    int before = applies;
    open_error = ESP_FAIL;
    assert(usb_data_mode_set_enabled(true) == ESP_FAIL); expect(false);
    open_error = 0; set_error = ESP_FAIL;
    assert(usb_data_mode_set_enabled(true) == ESP_FAIL); expect(false);
    set_error = 0; commit_error = ESP_FAIL;
    assert(usb_data_mode_set_enabled(true) == ESP_FAIL); expect(false);
    assert(applies == before && stored == 0);
    commit_error = 0;
    assert(usb_data_mode_set_enabled(true) == ESP_OK); expect(true);
    boot(); assert(usb_data_mode_init() == ESP_OK); expect(true);
    /* Invalid values, wrong NVS type, read/open failure default to usable USB. */
    stored = 255; boot(); assert(usb_data_mode_init() == ESP_OK); expect(true);
    stored = 0; get_error = ESP_FAIL; boot();
    assert(usb_data_mode_init() == ESP_FAIL); expect(true);
    get_error = 0; open_error = ESP_FAIL; boot();
    assert(usb_data_mode_init() == ESP_FAIL); expect(true);
    open_error = ESP_ERR_NVS_NOT_FOUND; boot();
    assert(usb_data_mode_init() == ESP_OK); expect(true);
    return 0;
}
''')

    def test_legacy_board_does_not_access_native_usb(self):
        self.run_controller(0, r'''
#include <assert.h>
#include "app_obd_dsp/usb_data_mode.c"
int main(void) {
    assert(usb_data_mode_init() == ESP_OK);
    assert(usb_data_mode_is_enabled());
    assert(usb_data_mode_set_enabled(false) == ESP_ERR_NOT_SUPPORTED);
    return 0;
}
''')


if __name__ == '__main__':
    unittest.main()
