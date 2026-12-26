#include "elm327_ble_client.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "esp_bt.h"
#include "esp_bt_main.h"
#include "esp_gap_ble_api.h"
#include "esp_gattc_api.h"
#include "esp_gatt_common_api.h"
#include "esp_bt_defs.h"
#include "esp_log.h"
#include "esp_heap_caps.h"
#include "esp_timer.h"
#include "nvs_flash.h"
#include "app_obd_dsp/obd_data_cache.h"
#include "app_obd_dsp/vehicle_profiles.h"
#include "app_obd_dsp/vehicle_custom_config.h"
#include "app_obd_dsp/zc6_pid.h"
#include "app_obd_dsp/obd_group.h"
#include "racechrono_ble_diy.h"
#include "ble_adv_util.h"
#include "esp_task_wdt.h"
#include <string.h>
#include <stdlib.h>
#include <ctype.h>
#include <stdio.h>
#include "nvs_storage.h"

// UUID constants
#define UUID16_OBD_SERVICE      0xFFF0  // common ELM327 BLE adapters (FFF1 write / FFF2 notify)
#define UUID16_OBD_SERVICE_18F0  0x18F0  // IOS-Vlink / Vlink (2AF1 write / 2AF0 notify)
#define UUID16_OBD_SERVICE_FF12  0xFF12  // config service of some adapters (e.g. Viecar) (FF15 write / FF14 notify)
#define UUID16_OBD_WRITE_CHAR    0xFFF1
#define UUID16_CCCD              0x2902

static const char *TAG = "elm327_ble";

static esp_gatt_if_t s_gattc_if = ESP_GATT_IF_NONE;   // 0 is a valid real interface number; NONE distinguishes "not registered yet"
static uint16_t s_conn_id = 0xFFFF;
static esp_bd_addr_t s_peer_bda = {0};
static volatile bool s_connected = false;
static int64_t s_obd_connected_us;
static bool s_first_rpm_logged;
static bool s_first_prompt_logged;
static bool s_have_service = false;
static uint16_t s_service_start = 0x0001, s_service_end = 0xFFFF; // default: full range
static uint16_t s_all_attr_end = 0xFFFF; // tracks highest seen end handle
static bool s_have_18f0 = false;          // 0x18F0 service (the real OBD communication service of IOS-Vlink)
static uint16_t s_18f0_start = 0, s_18f0_end = 0;
static bool s_have_ff12 = false;          // 0xFF12 service (fallback)
static uint16_t s_ff12_start = 0, s_ff12_end = 0;
static uint16_t s_char_write_handle = 0; // FFF1
static uint16_t s_char_notify_handle = 0; // prefer FFF2, fall back to FFF1 if absent
static uint16_t s_cccd_handle = 0;
static esp_gatt_write_type_t s_write_type = ESP_GATT_WRITE_TYPE_RSP; // write type, auto-selected from characteristic properties
static elm327_ble_callbacks_t s_cbs = {0};
static char s_target_name[32] = "OBDII";
// Exact MAC match: once set, match_device_target accepts only this address and ignores the name (prevents misconnecting to same-named devices)
static esp_bd_addr_t s_target_bda = {0};
static bool s_target_bda_valid = false;

// ---- Scan mode related ----
static bool s_scan_only_mode = false;  // true=scan only, no connect
static ble_scan_found_cb_t s_scan_cb = NULL;
static ble_scan_result_t s_scan_list[BLE_SCAN_MAX_DEVICES];
static int s_scan_count = 0;
static bool s_ble_inited = false;  // whether the BLE stack has been initialized
static volatile bool s_scan_params_ready = false;
enum { OBD_POLL_IDLE, OBD_POLL_STARTING, OBD_POLL_STARTED, OBD_POLL_FAILED };
static unsigned s_poll_task_state;
static volatile bool s_ota_paused = false; // during WiFi OTA: suppress auto-reconnect + polling so BLE stops competing for the radio
static TaskHandle_t s_poll_task_handle = NULL; // poll task handle, used for task-notification wakeup
static volatile bool s_notify_ready = false;   // set only after CCCD notify subscription completes; init/poll proceed based on this (prevents losing handshake responses)
static volatile int64_t s_last_obd_valid_us = 0; // time of the last valid OBD data; a timeout without data triggers self-heal re-init
static volatile bool s_got_valid_data = false;   // whether a genuinely valid frame has been parsed since the last poll round; set only by the parse path (not by do_elm_init), lets the poll task clear the self-heal counter
static uint8_t s_oil_query_mode = 0;     // current query mode index (0-2)

// Called when valid OBD data is parsed: refreshes the "valid data" timestamp and sets the flag.
// do_elm_init only sets the timestamp and does NOT go through here — just having initialized does not mean "data is flowing". Otherwise heal_attempts
// would be cleared right after every re-init, and "3 consecutive self-heals escalate to forced reconnect" could never be reached.
static inline void mark_obd_data_valid(void) {
    s_last_obd_valid_us = esp_timer_get_time();
    s_got_valid_data = true;
}

bool elm327_ble_send_ascii_blocking(const char *ascii_cmd);

static bool send_rpm_request(const char *site)
{
    bool ok = elm327_ble_send_ascii_blocking("01 0C\r");
    if (!ok) {
        ESP_LOGW(TAG, "[RPM][REQ:%s] send failed", site);
    }
    return ok;
}

// ---- Data-driven override state ----
static const vehicle_override_t *s_ov = NULL;  // override config of the current vehicle profile
static const oil_formula_t *s_oil_formula_pri = NULL;   // primary oil-temp formula
static const oil_formula_t *s_oil_formula_sec = NULL;   // secondary oil-temp formula
static bool s_oil_use_override = false;  // true=use override formulas, false=use the legacy enum
static uint8_t s_oil_override_idx = 0;   // 0=primary, 1=secondary
static uint8_t s_oil_override_fail = 0;  // consecutive failure count of the current formula
#define OIL_OVERRIDE_FAIL_MAX 5
// ---- Vehicle-profile-based oil-temp query strategy ----
static oil_temp_query_mode_t s_oil_mode_priority[4] = {
    OIL_TEMP_MODE_PID_5C,
    OIL_TEMP_MODE_UDS_22_10_17,
    OIL_TEMP_MODE_TOYOTA_21_01,
};  // default priority, updated from the vehicle profile config after boot
static uint32_t s_oil_mode_fail_count[12] = {0};  // consecutive failure count per mode (poll idx 0~11)
#define OIL_MODE_FAIL_THRESHOLD 5  // switch to the next mode only after a mode fails this many times
#define OBD_POLL_SLOT_GAP_MS   30  // idle gap between poll slots (ms); was 100, lowered to raise refresh rate — too small overwhelms clone adapters
static bool s_vehicle_profile_inited = false;
static const vehicle_profile_t *volatile s_elm_profile;
static uint8_t s_group_pids[6];
static volatile unsigned s_group_count;
static volatile bool s_group_session;
static unsigned s_tpms_inflight;
static volatile unsigned s_group_failures[2];
static volatile bool s_accept_obd_responses;
static volatile bool s_zc6_request; // tag outstanding request, independent of UI selection
static volatile bool s_profile_transition;

// Independent of the self-heal timer: initialization and reply headers must
// never make the display claim that vehicle measurements are arriving.
static portMUX_TYPE s_signal_mux = portMUX_INITIALIZER_UNLOCKED;
static int64_t s_last_sample_us = -1;

static void reset_obd_signal(void)
{
    portENTER_CRITICAL(&s_signal_mux);
    s_last_sample_us = -1;
    portEXIT_CRITICAL(&s_signal_mux);
}

static void mark_obd_sample_received(void)
{
    int64_t now = esp_timer_get_time();
    portENTER_CRITICAL(&s_signal_mux);
    s_last_sample_us = now;
    portEXIT_CRITICAL(&s_signal_mux);
}

bool elm327_ble_has_valid_data(void)
{
    if (!s_connected || !s_notify_ready || !s_accept_obd_responses ||
        s_profile_transition || s_ota_paused) return false;
    portENTER_CRITICAL(&s_signal_mux);
    int64_t last = s_last_sample_us;
    portEXIT_CRITICAL(&s_signal_mux);
    int64_t age = esp_timer_get_time() - last;
    return last >= 0 && age >= 0 && age < 5000000;
}

static bool zc6_response_guarded(void)
{
    return s_group_count || s_group_session || s_zc6_request || s_profile_transition ||
           __atomic_load_n(&s_tpms_inflight, __ATOMIC_ACQUIRE) ||
           (s_elm_profile && s_elm_profile != vehicle_profile_get_active());
}

// Oil-temp diagnostic stats
static struct {
    uint32_t mode0_ok;  // 01 5C success count
    uint32_t mode1_ok;  // 22 10 17 success count
    uint32_t mode2_ok;  // 21 01 success count
    uint32_t mode3_ok;  // 22 11 1F (Mazda) success count
    uint32_t mode4_ok;  // 22 13 10 (Mazda) success count
    uint32_t mode5_ok;  // reserved
    uint32_t mode6_ok;  // 22 58 22 (MINI/BMW) success count
    uint32_t mode7_ok;  // 22 44 02 (BMW F-series) success count
    uint32_t mode8_ok;  // 22 03 F3 (BMW G-series) success count
    uint32_t mode9_ok;  // 22 44 02 G formula (BMW G-series) success count
    uint32_t mode10_ok; // 22 D0 02 (BMW G-series) success count
    uint32_t mode11_ok; // 22 11 1F (BMW, A-50) success count
    uint32_t mode0_fail;
    uint32_t mode1_fail;
    uint32_t mode2_fail;
    uint32_t mode3_fail;
    uint32_t mode4_fail;
    uint32_t mode5_fail;
    uint32_t mode6_fail;
    uint32_t mode7_fail;
    uint32_t mode8_fail;
    uint32_t mode9_fail;
    uint32_t mode10_fail;
    uint32_t mode11_fail;
    int16_t last_raw_temp; // raw temperature (unfiltered)
    int16_t last_filtered_temp; // median after calibration
} s_oil_diag = {0};

static int8_t s_oil_temp_offset = 0;  // user calibration offset, in °C
static volatile int64_t s_can_oil_last_us = 0;      // last CAN oil-temp sample time
static volatile int64_t s_can_coolant_last_us = 0;  // last CAN coolant-temp sample time

// Global ready flag
static volatile bool s_elm_ready = true; // initially true so the first ATZ can be sent
static volatile bool s_expect_mode21 = false; // true=last command was 21 01, waiting for a 61 01 response
// ---- CAN continuous monitor mode (ATMA, parse each frame as it arrives) ----
static volatile bool s_zc6_can_monitor_active = false;
static bool s_zc_can_obd_phase = false;          // true=running the standard OBD poll
static bool s_zc_can_obd_round_started = false;  // false=just entered OBD phase, true=already consumed slot0 if needed
#define ZC6_CAN_MONITOR_BUF_SIZE 160
static char s_zc6_can_monitor_buf[ZC6_CAN_MONITOR_BUF_SIZE];
static size_t s_zc6_can_monitor_len = 0;
static int64_t s_zc6_can_monitor_entered_us = 0;   // time the monitor was entered
static uint32_t s_zc6_can_monitor_obd_cycle = 0;   // OBD query cycle counter while monitoring
#define ZC6_CAN_OBD_INTERVAL 50                     // exit ATMA every 50 cycles (~6s) to query OBD PIDs once
#define ZC6_CAN_TEMP_PROBE_INTERVAL_US 500000LL     // brief CAN-temp probe every 0.5s
#define ZC6_CAN_TEMP_PROBE_WINDOW_MS 120u           // shorter window to reduce RPM disturbance
#define ZC6_CAN_TEMP_STALE_US 15000000LL            // CAN temp channels stale after 15s without fresh frames
static int64_t s_zc6_can_temp_probe_last_us = 0;    // last time we briefly entered ATMA to refresh ZC6 CAN temps
#include "app_obd_dsp/obd_poll_health.h"
#include "app_obd_dsp/perf_monitor.h"
static int8_t s_standard_gear_pid_support = -1;     // -1=unknown, 0=unsupported, 1=PID 01 A4 advertised
static uint8_t s_gear_support_probes;
static uint8_t s_gear_unanswered;
static int64_t s_gear_poll_us;
static int8_t s_odometer_pid_support = -1;          // -1=unknown, 0=unsupported, 1=PID 01 A6 advertised
static uint8_t s_a4_candidate_gear = 0;
static uint8_t s_a4_candidate_count = 0;
static int8_t s_fuel_status_pid_support = -1;
static uint8_t s_fuel_status_probes = 0;

// Slow channels share one slot, rotating once per completed OBD round.
static uint8_t s_slow_poll_index;

#if defined(CONFIG_OBD_EXPERIMENTAL_GEAR_POLL) && CONFIG_OBD_EXPERIMENTAL_GEAR_POLL
static bool poll_interval_due(int64_t now_us, int64_t *last_poll_us, int64_t interval_us)
{
    if (*last_poll_us != 0 && now_us >= *last_poll_us &&
        now_us - *last_poll_us < interval_us) {
        return false;
    }
    *last_poll_us = now_us;
    return true;
}
#endif

static void send_fuel_status_request(void)
{
    if (s_fuel_status_pid_support == 0) return;
    if (s_fuel_status_pid_support < 0 && s_fuel_status_probes++ >= 3) {
        s_fuel_status_pid_support = 0;
        obd_data_set_fuel_status(0);
        return;
    }
    elm327_ble_send_ascii_blocking("01 03\r");
}
static inline void send_standard_gear_request(int64_t now_us)
{
#if defined(CONFIG_OBD_EXPERIMENTAL_GEAR_POLL) && CONFIG_OBD_EXPERIMENTAL_GEAR_POLL
    const vehicle_profile_t *vp = vehicle_profile_get_active();
    if (!vp || !vp->obd_standard_gear_pid || s_standard_gear_pid_support == 0) return;
    int64_t interval = s_standard_gear_pid_support < 0 ? 5000000LL : 2000000LL;
    if (!poll_interval_due(now_us, &s_gear_poll_us, interval)) return;
    if (s_standard_gear_pid_support < 0) {
        if (s_gear_support_probes >= 3) { s_standard_gear_pid_support = 0; return; }
        ++s_gear_support_probes;
        elm327_ble_send_ascii_blocking("01 A0\r");
    } else {
        if (s_gear_unanswered >= 3) { s_standard_gear_pid_support = 0; return; }
        ++s_gear_unanswered;
        elm327_ble_send_ascii_blocking("01 A4\r");
    }
#else
    // v4.0.0 left this slot empty. Unverified optional queries must not
    // delay ordinary acquisition on adapters that do not handle them well.
    (void)now_us;
#endif
}
bool elm327_ble_send_ascii_blocking(const char *ascii_cmd);
static bool can_rules_have_channel(const vehicle_override_t *ov, uint8_t channel);

// Accumulation buffer for multi-packet responses (21 01 responses span multiple BLE packets)
#define ACCUM_BUF_SIZE 512
static char s_accum_buf[ACCUM_BUF_SIZE];
static size_t s_accum_len = 0;
static int64_t s_accum_start_us = 0; // accumulation start time (us)
static bool s_accum_discard; // overflow/timeout: drain through prompt, never parse a prefix

static const char *const s_zc6_can_monitor_enter_cmds_plain[] = {
    "ATE0\r", "ATL0\r", "ATS1\r", "ATH1\r", "ATMA\r",
};

// ---- Auto protocol detection ----
static volatile int s_protocol_detect_idx = -1;  // -1=not detecting, 0-10=protocol number being tried
static volatile bool s_protocol_detect_got_response = false;  // whether a valid response was received
static volatile int32_t s_protocol_detect_rpm = -1;  // detected RPM value (-1=none)

// ---- Oil-temp query mode conversion ----
// Convert oil_temp_query_mode_t to poll index (0-2)
static inline uint8_t oil_mode_to_poll_idx(oil_temp_query_mode_t mode) {
    switch (mode) {
        case OIL_TEMP_MODE_PID_5C: return 0;
        case OIL_TEMP_MODE_UDS_22_10_17: return 1;
        case OIL_TEMP_MODE_TOYOTA_21_01: return 2;
        case OIL_TEMP_MODE_MAZDA_22_111F: return 3;
        case OIL_TEMP_MODE_MAZDA_22_1310: return 4;
        case OIL_TEMP_MODE_MINI_22_5822: return 5;
        case OIL_TEMP_MODE_BMW_22_4402: return 6;
        case OIL_TEMP_MODE_BMW_22_03F3: return 7;
        case OIL_TEMP_MODE_BMW_G_22_4402: return 8;
        case OIL_TEMP_MODE_BMW_22_D002: return 9;
        case OIL_TEMP_MODE_BMW_22_111F: return 10;
        default: return 0;
    }
}

static const char *get_vehicle_fixed_header_cmd(void) {
    const vehicle_profile_t *vp = vehicle_profile_get_active();
    if (vp && vp->obd_functional_addr) {
        // 29-bit CAN functional broadcast (Honda Integra/Civic 11th gen and similar vehicles)
        if (vp->obd_29bit_functional) {
            return "ATSH18DB33F1\r";
        }
        // 11-bit functional addressing (vehicle-wide broadcast), same as phone apps; BMW needs this
        return "ATSH7DF\r";
    }
    return "ATSH7E0\r";     // physical addressing to the engine ECU; Subaru/default
}

// Initialize the oil-temp query strategy (reads the primary/secondary/tertiary priority chain from the vehicle profile config)
static void init_oil_temp_strategy(void) {
    // Take the profile's full priority chain: after the primary fails consecutively (threshold times), fall back to secondary, tertiary.
    const oil_temp_strategy_t *st = vehicle_profile_get_oil_temp_strategy();
    s_oil_mode_priority[0] = st ? st->primary    : OIL_TEMP_MODE_PID_5C;
    s_oil_mode_priority[1] = st ? st->secondary  : OIL_TEMP_MODE_NONE;
    s_oil_mode_priority[2] = st ? st->tertiary   : OIL_TEMP_MODE_NONE;
    s_oil_mode_priority[3] = st ? st->quaternary : OIL_TEMP_MODE_NONE;

    // ---- Data-driven override init ----
    s_ov = vehicle_profile_get_override();
    s_oil_formula_pri = s_ov ? s_ov->oil_primary : NULL;
    s_oil_formula_sec = s_ov ? s_ov->oil_secondary : NULL;
    s_oil_use_override = (s_oil_formula_pri != NULL);
    s_oil_override_idx = 0;
    s_oil_override_fail = 0;

    // Reset failure counts
    memset(s_oil_mode_fail_count, 0, sizeof(s_oil_mode_fail_count));
    s_oil_query_mode = 0;
    s_vehicle_profile_inited = true;

    const vehicle_profile_t *profile = vehicle_profile_get_active();
    ESP_LOGD(TAG, "Oil temp strategy for [%s]: Primary=%d",
             profile ? profile->name : "UNKNOWN", s_oil_mode_priority[0]);
}

// Select the next query mode based on the current strategy
static oil_temp_query_mode_t get_next_oil_query_mode(uint8_t *poll_idx) {
    if (!s_vehicle_profile_inited) {
        init_oil_temp_strategy();
    }
    
    // Walk the priority list and find the first valid mode that hasn't failed too much
    for (int i = 0; i < 4; i++) {
        oil_temp_query_mode_t mode = s_oil_mode_priority[i];
        if (mode == OIL_TEMP_MODE_NONE) continue;
        
        uint8_t idx = oil_mode_to_poll_idx(mode);
        // Use this mode if its failure count is below the threshold
        if (s_oil_mode_fail_count[idx] < OIL_MODE_FAIL_THRESHOLD) {
            *poll_idx = idx;
            return mode;
        }
    }
    
    // All modes have failed too much; reset failure counts and use the primary mode
    memset(s_oil_mode_fail_count, 0, sizeof(s_oil_mode_fail_count));
    *poll_idx = oil_mode_to_poll_idx(s_oil_mode_priority[0]);
    return s_oil_mode_priority[0];
}

// Record oil-temp query success/failure (internal use)
static void record_oil_temp_success(oil_temp_query_mode_t mode) {
    uint8_t idx = oil_mode_to_poll_idx(mode);
    s_oil_mode_fail_count[idx] = 0;  // success, clear the failure count

    // Update diagnostic stats
    switch (mode) {
        case OIL_TEMP_MODE_PID_5C:
            s_oil_diag.mode0_ok++;
            break;
        case OIL_TEMP_MODE_UDS_22_10_17:
            s_oil_diag.mode1_ok++;
            break;
        case OIL_TEMP_MODE_TOYOTA_21_01:
            s_oil_diag.mode2_ok++;
            break;
        case OIL_TEMP_MODE_MAZDA_22_111F:
            s_oil_diag.mode3_ok++;
            break;
        case OIL_TEMP_MODE_MAZDA_22_1310:
            s_oil_diag.mode4_ok++;
            break;
        case OIL_TEMP_MODE_MINI_22_5822:
            s_oil_diag.mode6_ok++;
            break;
        case OIL_TEMP_MODE_BMW_22_4402:
            s_oil_diag.mode7_ok++;
            break;
        case OIL_TEMP_MODE_BMW_22_03F3:
            s_oil_diag.mode8_ok++;
            break;
        case OIL_TEMP_MODE_BMW_G_22_4402:
            s_oil_diag.mode9_ok++;
            break;
        case OIL_TEMP_MODE_BMW_22_D002:
            s_oil_diag.mode10_ok++;
            break;
        case OIL_TEMP_MODE_BMW_22_111F:
            s_oil_diag.mode11_ok++;
            break;
        default:
            break;
    }
}

static void record_oil_temp_failure(oil_temp_query_mode_t mode) {
    uint8_t idx = oil_mode_to_poll_idx(mode);
    s_oil_mode_fail_count[idx]++;

    // Update diagnostic stats
    switch (mode) {
        case OIL_TEMP_MODE_PID_5C:
            s_oil_diag.mode0_fail++;
            break;
        case OIL_TEMP_MODE_UDS_22_10_17:
            s_oil_diag.mode1_fail++;
            break;
        case OIL_TEMP_MODE_TOYOTA_21_01:
            s_oil_diag.mode2_fail++;
            break;
        case OIL_TEMP_MODE_MAZDA_22_111F:
            s_oil_diag.mode3_fail++;
            break;
        case OIL_TEMP_MODE_MAZDA_22_1310:
            s_oil_diag.mode4_fail++;
            break;
        case OIL_TEMP_MODE_MINI_22_5822:
            s_oil_diag.mode6_fail++;
            break;
        case OIL_TEMP_MODE_BMW_22_4402:
            s_oil_diag.mode7_fail++;
            break;
        case OIL_TEMP_MODE_BMW_22_03F3:
            s_oil_diag.mode8_fail++;
            break;
        case OIL_TEMP_MODE_BMW_G_22_4402:
            s_oil_diag.mode9_fail++;
            break;
        case OIL_TEMP_MODE_BMW_22_D002:
            s_oil_diag.mode10_fail++;
            break;
        case OIL_TEMP_MODE_BMW_22_111F:
            s_oil_diag.mode11_fail++;
            break;
        default:
            break;
    }
}

// Default callbacks and poll task (optional)
static void default_on_connected(void) {
    obd_data_set_maf_x100(0); // wait for a fresh MAF frame before integrating fuel
    obd_data_reset_fuel_inputs();
    obd_data_set_fuel_rate_unavailable();
    obd_data_reset_gear();
    ESP_LOGD(TAG, "OBD BLE connected");
}
static void default_on_disconnected(void) {
    obd_data_reset_fuel_inputs();
    obd_data_set_maf_x100(0); // stale MAF must not keep accumulating after signal loss
    obd_data_set_fuel_rate_unavailable();
    obd_data_reset_gear();
    ESP_LOGD(TAG, "OBD BLE disconnected");
}
static void default_on_raw_notify(const uint8_t *data, size_t len) {
    // Preserve released ZD8 prompt-driven wake-up timing. Only ZC6 and a
    // model transition defer release until the old response is fully handled.
    if (zc6_response_guarded()) return;
    for (size_t i = 0; i < len; ++i) {
        if (data[i] == '>') {
            s_elm_ready = true;
            if (s_poll_task_handle) xTaskNotify(s_poll_task_handle, 0, eNoAction);
            break;
        }
    }
}

static void finish_elm_response(bool guarded)
{
    s_accum_len = 0;
    s_accum_buf[0] = '\0';
    s_accum_discard = false;
    if (guarded) {
        s_elm_ready = true;
        if (s_poll_task_handle) xTaskNotify(s_poll_task_handle, 0, eNoAction);
    }
}

// ---- Protocol auto-detection ----
// Try all protocols (1-11); send 01 0C (read RPM) to check whether the protocol is valid
static int elm327_auto_detect_protocol(void) {
    ESP_LOGD(TAG, "=== Starting protocol auto-detect ===");

    // Send generic init commands first (no protocol selection involved)
    const char *init_cmds[] = {
        "ATZ\r",        // reset
        "ATE0\r",       // Echo off
        "ATAT1\r",      // adaptive timing
        "ATST 19\r",    // set timeout
    };

    for (size_t i = 0; i < sizeof(init_cmds) / sizeof(init_cmds[0]); ++i) {
        if (!s_connected) { ESP_LOGW(TAG, "[DETECT] BLE disconnected, aborting"); s_protocol_detect_idx = -1; return 0; }
        elm327_ble_send_ascii_blocking(init_cmds[i]);
        vTaskDelay(pdMS_TO_TICKS(30));
    }

    vTaskDelay(pdMS_TO_TICKS(200));

    // Try protocols 1-11
    for (int proto = 1; proto <= 11; proto++) {
        // Abort immediately on BLE disconnect — without this check, a disconnect mid-detect
        // would blindly cycle 11 protocols × 2s = up to 22s without feeding the watchdog → TWDT reboot.
        if (!s_connected) { ESP_LOGW(TAG, "[DETECT] BLE disconnected, aborting"); s_protocol_detect_idx = -1; return 0; }
        esp_task_wdt_reset();  // feed watchdog between protocols (the 2s wait below also feeds)
        ESP_LOGD(TAG, "[DETECT] Trying protocol %d...", proto);

        // Set the protocol
        char atsp_cmd[16];
        snprintf(atsp_cmd, sizeof(atsp_cmd), "ATSP%d\r", proto);
        elm327_ble_send_ascii_blocking(atsp_cmd);
        vTaskDelay(pdMS_TO_TICKS(50));

        // Init detection state
        s_protocol_detect_idx = proto;
        s_protocol_detect_got_response = false;
        s_protocol_detect_rpm = -1;

        // Send test command 01 0C (read RPM)
        elm327_ble_send_ascii_blocking("01 0C\r");
        esp_log_level_t prev_level = esp_log_level_get(TAG);
        esp_log_level_set(TAG, ESP_LOG_INFO);
        ESP_LOGD(TAG, "[DETECT] Sent 01 0C, waiting...");
        esp_log_level_set(TAG, prev_level);

        // Wait for a response, up to 2 seconds
        uint32_t wait_ms = 0;
        while (wait_ms < 2000) {
            if (!s_connected) { ESP_LOGW(TAG, "[DETECT] BLE disconnected, aborting"); s_protocol_detect_idx = -1; return 0; }
            esp_task_wdt_reset();  // feed the watchdog in the 2s wait loop (11 protocols × 2s could otherwise exceed TWDT)
            vTaskDelay(pdMS_TO_TICKS(50));
            wait_ms += 50;

            if (s_protocol_detect_got_response) {
                // Success!
                s_protocol_detect_idx = -1;  // exit detection mode
                ESP_LOGD(TAG, "[DETECT] Protocol %d: SUCCESS! (RPM=%ld)", proto, s_protocol_detect_rpm);
                return proto;
            }
        }

        ESP_LOGW(TAG, "[DETECT] Protocol %d: No valid response (timeout)", proto);
    }

    s_protocol_detect_idx = -1;  // exit detection mode
    ESP_LOGW(TAG, "=== Protocol auto-detect FAILED ===");
    return 0;  // 0 means detection failed; the default protocol 6 will be used
}

static void default_on_parsed_rpm(uint16_t rpm) {
    mark_obd_sample_received();
    uint32_t start = perf_now();
    obd_data_set_rpm(rpm);
    perf_emit(PERF_RPM, 0, start, perf_now() - start);
}
static void default_on_parsed_speed(uint8_t kmh) {
    mark_obd_sample_received();
    uint32_t start = perf_now();
    const vehicle_profile_t *p = vehicle_profile_get_active();
    float sc = (p && p->speed_scale > 0.0f) ? p->speed_scale : 1.0f;
    int32_t v = (int32_t)((float)kmh * sc + 0.5f);
    if (v > 255) v = 255;
    if (p && p->can_broadcast_mode && obd_data_get_rpm() < 800)
        v = 0;
    // Preserve reported crawl speeds for display and distance integration.
    obd_data_set_speed((uint8_t)v);
    perf_emit(PERF_SPEED, 0, start, perf_now() - start);
}
static void default_on_parsed_coolant_temp(uint32_t coolant_temp) {
    if ((int32_t)coolant_temp >= -40 && (int32_t)coolant_temp <= 215) mark_obd_sample_received();
    const vehicle_profile_t *profile = vehicle_profile_get_active();
    const vehicle_override_t *ov = vehicle_profile_get_override();
    if (profile && profile->can_broadcast_mode && can_rules_have_channel(ov, CH_COOLANT)) {
        s_can_coolant_last_us = esp_timer_get_time();
    }
    obd_data_set_coolant_temp((int16_t)coolant_temp);
}
static void default_on_parsed_intake_temp(uint32_t intake_temp) {
    if ((int32_t)intake_temp >= -40 && (int32_t)intake_temp <= 215) mark_obd_sample_received();
    obd_data_set_intake_temp((int16_t)intake_temp);
}

static void default_on_parsed_oil_temp(uint32_t oil_temp)
{
    // PID decoders pass signed degrees through the common uint32_t callback.
    int32_t raw = (int32_t)oil_temp;
    if (raw < -40 || raw > 215) return;
    mark_obd_sample_received();
    const vehicle_profile_t *profile = vehicle_profile_get_active();
    if (profile && profile->can_broadcast_mode &&
        can_rules_have_channel(vehicle_profile_get_override(), CH_OIL_TEMP)) {
        s_can_oil_last_us = esp_timer_get_time();
    }

    s_oil_diag.last_raw_temp = raw;
    s_oil_diag.last_filtered_temp = obd_data_set_local_oil_temp((int16_t)raw, s_oil_temp_offset);
}

static void default_on_parsed_load_pct(uint32_t load_pct) {
    if (load_pct <= 100) mark_obd_sample_received();
    obd_data_set_load_pct((int16_t)load_pct);
}
static void default_on_parsed_control_module_voltage(uint32_t bat_mv) {
    if (bat_mv <= 65535) mark_obd_sample_received();
    obd_data_set_bat_mv((int32_t)bat_mv);
}
static void default_on_parsed_throttle_position(uint32_t tps_pct) {
    if (tps_pct <= 100) mark_obd_sample_received();
    obd_data_set_tps((int16_t)tps_pct);
}
static void default_on_parsed_gear(int8_t gear) {
    if (gear >= 3 && gear <= 12) mark_obd_sample_received();
    // Direct gear decode when available, raw value -> UI gear:
    //   3→R, 4→N, 5→1, 6→2, …  (0-2 reserved/Park etc.)
    if (gear == 3) {
        obd_data_set_gear_source(-1, OBD_GEAR_SOURCE_CAN);  // R
    } else if (gear == 4) {
        obd_data_set_gear_source(GEAR_NEUTRAL, OBD_GEAR_SOURCE_CAN);  // N/P
    } else if (gear >= 5 && gear <= 12) {
        obd_data_set_gear_source((int8_t)(gear - 4), OBD_GEAR_SOURCE_CAN);  // 5→1, 6→2, ...
    } else {
        obd_data_set_gear_source(127, OBD_GEAR_SOURCE_CAN);  // invalid/unknown
    }
}
// MAP(kPa) → turbo gauge pressure (0.1bar): gauge = (MAP - atmospheric ≈100kPa), 10kPa = 0.1bar
static void default_on_parsed_manifold_pressure(uint32_t map_kpa) {
    if (map_kpa <= 255) mark_obd_sample_received();
    int16_t boost_x10 = (int16_t)(((int32_t)map_kpa - 100) / 10);
    if (boost_x10 < 0) boost_x10 = 0; // don't display negative pressure (vacuum), floor at 0
    obd_data_set_boost_x10(boost_x10);
}

static void can_expire_stale_temp_channels(void)
{
    const vehicle_profile_t *profile = vehicle_profile_get_active();
    const vehicle_override_t *ov = vehicle_profile_get_override();
    int64_t now_us;

    if (!profile || !profile->can_broadcast_mode || !ov || !ov->can_rules || ov->can_rule_count == 0) {
        return;
    }

    now_us = esp_timer_get_time();

    if (can_rules_have_channel(ov, CH_OIL_TEMP) && s_can_oil_last_us > 0 &&
        (now_us - s_can_oil_last_us) > ZC6_CAN_TEMP_STALE_US) {
        obd_data_set_oil_temp_invalid();
        s_oil_diag.last_raw_temp = -100;
        s_oil_diag.last_filtered_temp = -100;
        s_can_oil_last_us = 0;
    }

    if (can_rules_have_channel(ov, CH_COOLANT) && s_can_coolant_last_us > 0 &&
        (now_us - s_can_coolant_last_us) > ZC6_CAN_TEMP_STALE_US) {
        obd_data_set_coolant_temp(-40);
        s_can_coolant_last_us = 0;
    }
}

// PID 01 44: Commanded Equivalence Ratio (λ), formula: (A*256+B)/32768, range 0~<2
// λ=1.0 stoichiometric AFR (gasoline ~14.7:1), λ<1 rich, λ>1 lean
// Conversion: AFR = λ × 14.7, stored ×100 (1470 = 14.70:1)
static void default_on_parsed_afr(uint32_t afr_x100) {
    if (afr_x100 > 0 && afr_x100 < 2940) mark_obd_sample_received();
    obd_data_set_afr_x100((int16_t)afr_x100);
}
static void default_on_parsed_maf(uint32_t maf_x100) {
    if (maf_x100 <= 65535) mark_obd_sample_received();
    obd_data_set_maf_x100((uint16_t)maf_x100);
}
static void default_on_parsed_fuel_rate(uint32_t fuel_rate_ml_h) {
    if (fuel_rate_ml_h <= 3276750) mark_obd_sample_received();
    obd_data_set_fuel_rate_ml_h(fuel_rate_ml_h);
}

static void default_on_parsed_fuel_status(uint8_t status) {
    if (status == 1 || status == 2 || status == 4 || status == 8 || status == 16) mark_obd_sample_received();
    obd_data_set_fuel_status(status);
}
// Mode 22 oil pressure (4436=B58, 586F=N55): absolute hPa → 0.1 bar (x10), setter clamps to [0, 200]
static void default_on_parsed_oil_pressure(uint32_t oil_pressure_hpa) {
    if (oil_pressure_hpa <= 20000) mark_obd_sample_received();
    int32_t x10 = (int32_t)oil_pressure_hpa / 100;   // 100 hPa = 0.1 bar
    if (x10 < 0) x10 = 0;
    if (x10 > 200) x10 = 200;
    obd_data_set_oil_pressure_x10((int16_t)x10);
}
// Mode 22 gear (BMW 22 D0 31, ZF 8HP "BMW_GEAR_V2"): 0x00=N, 0x01..0x08=1..8; anything else invalid → ratio-calc fallback
static void default_on_parsed_obd_gear(uint8_t raw_gear) {
    if (raw_gear <= 0x08) {
        mark_obd_sample_received();
        obd_data_set_gear_source((int8_t)raw_gear, OBD_GEAR_SOURCE_OEM_DID); // 0=N, 1..8=forward
    } else {
        obd_data_set_gear_source(127, OBD_GEAR_SOURCE_OEM_DID);
    }
}

// SAE J1979 PID 01 A4 reports the actual transmission ratio in C,D as x1000.
// Match it against the active profile while moving; an unmatched/slipping value
// is rejected so the UI can safely fall back to RPM/speed inference.
static void default_on_parsed_standard_gear_ratio(uint16_t ratio_x1000) {
    const vehicle_profile_t *profile = vehicle_profile_get_active();
    if (!profile || !profile->obd_standard_gear_pid || obd_data_get_speed() < 3 ||
        ratio_x1000 == 0 || profile->gear_count == 0) {
        obd_data_set_gear_source(127, OBD_GEAR_SOURCE_PID_A4);
        return;
    }

    float reported = (float)ratio_x1000 / 1000.0f;
    float best_error = 1000.0f;
    uint8_t best_gear = 0;
    for (uint8_t gear = 1; gear <= profile->gear_count && gear < VEHICLE_MAX_GEARS; ++gear) {
        float expected = profile->gear_ratios[gear];
        if (expected <= 0.0f) continue;
        float diff = reported >= expected ? reported - expected : expected - reported;
        float relative_error = diff / expected;
        if (relative_error < best_error) {
            best_error = relative_error;
            best_gear = gear;
        }
    }

    // A4 is optional and some ECUs advertise it without returning a stable,
    // useful ratio. Accept it only after two consecutive tightly matching
    // samples; clutch slip and placeholder values then fall back cleanly.
    float a4_tolerance = profile->gear_tolerance;
    if (a4_tolerance <= 0.0f || a4_tolerance > 0.08f) a4_tolerance = 0.08f;
    if (best_gear > 0 && best_error <= a4_tolerance) {
        if (s_a4_candidate_gear == best_gear) {
            if (s_a4_candidate_count < 3) s_a4_candidate_count++;
        } else {
            s_a4_candidate_gear = best_gear;
            s_a4_candidate_count = 1;
        }
        if (s_a4_candidate_count >= 2) {
            obd_data_set_gear_source((int8_t)best_gear, OBD_GEAR_SOURCE_PID_A4);
        } else {
            obd_data_set_gear_source(127, OBD_GEAR_SOURCE_PID_A4);
        }
    } else {
        s_a4_candidate_gear = 0;
        s_a4_candidate_count = 0;
        obd_data_set_gear_source(127, OBD_GEAR_SOURCE_PID_A4);
    }
}

// ---- CAN continuous monitor: enter/exit/byte-wise feed/line-wise parse ----

static void zc6_can_monitor_enter(void)
{
    const char *const *cmds = s_zc6_can_monitor_enter_cmds_plain;
    size_t cmd_count = sizeof(s_zc6_can_monitor_enter_cmds_plain) / sizeof(s_zc6_can_monitor_enter_cmds_plain[0]);
    s_zc6_can_monitor_active = false;
    s_zc6_can_monitor_len = 0;
    s_zc6_can_monitor_buf[0] = '\0';
    s_zc6_can_monitor_entered_us = 0;
    s_accum_len = 0;
    s_accum_buf[0] = '\0';

    for (size_t i = 0; i < cmd_count; i++) {
        elm327_ble_send_ascii_blocking(cmds[i]);
        vTaskDelay(pdMS_TO_TICKS(i + 1 == cmd_count ? 80 : 30));
    }
    s_zc6_can_monitor_active = true;
    s_zc6_can_monitor_entered_us = esp_timer_get_time();
}

static void zc6_can_monitor_exit(void)
{
    s_zc6_can_monitor_active = false;
    s_elm_ready = true;
    uint8_t stop = '\r';
    elm327_ble_send_command(&stop, 1);
    vTaskDelay(pdMS_TO_TICKS(80));
    // Restore CAN filtering to the adapter default before normal OBD polling resumes.
    elm327_ble_send_ascii_blocking("ATCRA\r");
    s_accum_len = 0;
    s_accum_buf[0] = '\0';
    // Light restore: clear filter + headers off, no full ATZ reset (saves ~500ms)
    elm327_ble_send_ascii_blocking("AT AR\r");
    elm327_ble_send_ascii_blocking("AT H0\r");
}

static void zc6_can_monitor_probe_window(uint32_t window_ms)
{
    if (window_ms == 0) return;
    zc6_can_monitor_enter();
    vTaskDelay(pdMS_TO_TICKS(window_ms));
    zc6_can_monitor_exit();
}

static bool can_monitor_parse_hex_token(const char **cursor, uint32_t *value_out)
{
    const char *p = (cursor != NULL) ? *cursor : NULL;
    uint32_t value = 0;
    bool saw_digit = false;

    if (!p || !value_out) return false;

    if (p[0] == '0' && (p[1] == 'x' || p[1] == 'X')) {
        p += 2;
    }

    while (*p && isxdigit((unsigned char)*p)) {
        uint8_t nibble;
        if (*p >= '0' && *p <= '9') {
            nibble = (uint8_t)(*p - '0');
        } else if (*p >= 'A' && *p <= 'F') {
            nibble = (uint8_t)(*p - 'A' + 10);
        } else {
            nibble = (uint8_t)(*p - 'a' + 10);
        }
        value = (value << 4) | nibble;
        saw_digit = true;
        ++p;
    }

    if (!saw_digit) return false;
    *cursor = p;
    *value_out = value;
    return true;
}

static bool can_monitor_parse_line_fast(const char *line, uint16_t *can_id_out,
                                        uint8_t data[8], uint8_t *data_len_out)
{
    const char *p = line;
    uint32_t token = 0;
    uint32_t tokens[9] = {0};
    uint8_t count = 0;
    uint8_t start = 0;

    if (!line || !can_id_out || !data || !data_len_out) return false;

    while (*p && !isxdigit((unsigned char)*p)) {
        if (*p == '>' || *p == '\r' || *p == '\n') return false;
        ++p;
    }

    if (!can_monitor_parse_hex_token(&p, &token)) return false;
    if (*p == ':' && token <= 0xFFu) {
        ++p;
        while (*p && !isxdigit((unsigned char)*p)) {
            if (*p == '>' || *p == '\r' || *p == '\n') return false;
            ++p;
        }
        if (!can_monitor_parse_hex_token(&p, &token)) return false;
    }
    if (token > 0x7FFu) return false;
    *can_id_out = (uint16_t)token;

    while (*p && count < 9) {
        while (*p && !isxdigit((unsigned char)*p)) {
            if (*p == '>' || *p == '\r' || *p == '\n') goto out;
            ++p;
        }
        if (!*p) break;

        if (!can_monitor_parse_hex_token(&p, &token) || token > 0xFFu) return false;
        tokens[count++] = token;
    }

    if (count == 9 && tokens[0] <= 8u) {
        start = 1;
    }
    for (uint8_t i = start; i < count && (i - start) < 8; ++i) {
        data[i - start] = (uint8_t)tokens[i];
    }

out:
    *data_len_out = (uint8_t)(count - start);
    return *data_len_out > 0;
}

static bool can_rules_have_channel(const vehicle_override_t *ov, uint8_t channel)
{
    if (!ov || !ov->can_rules || ov->can_rule_count == 0) return false;
    for (uint8_t i = 0; i < ov->can_rule_count; ++i) {
        if (ov->can_rules[i].channel == channel) return true;
    }
    return false;
}

// Line-wise parse: generic rule tables; skipped automatically if the frame is not on the bus
static bool zc6_can_monitor_parse_line(const char *line)
{
    // Generic CAN frame parse: extract CAN ID + data from the ATMA line and apply the override rules
    const vehicle_override_t *ov = vehicle_profile_get_override();
    if (!ov || !ov->can_rules || ov->can_rule_count == 0) {
        return false;
    }

    // Parse the CAN ID and payload once. Most adapters emit a plain "<ID> <D0> <D1> ..." monitor line;
    // the fast path handles that without `sscanf`, and the slow path below keeps compatibility with odd adapters.
    uint16_t line_id = 0;
    uint8_t data[8] = {0};
    uint8_t data_len = 0;
    bool parsed_fast = can_monitor_parse_line_fast(line, &line_id, data, &data_len);

    bool id_watched = false;
    for (uint8_t i = 0; i < ov->can_rule_count; i++) {
        if (ov->can_rules[i].can_id == line_id) { id_watched = true; break; }
    }
    if (!id_watched) return false;

    if (!parsed_fast) {
        int vals = sscanf(line, "%hx %hhx %hhx %hhx %hhx %hhx %hhx %hhx %hhx",
                          &line_id,
                          &data[0],&data[1],&data[2],&data[3],
                          &data[4],&data[5],&data[6],&data[7]);
        if (vals < 2 || line_id == 0) return false;
        data_len = (uint8_t)(vals - 1);
    }

    float channels[CH_COUNT];
    for (int c = 0; c < CH_COUNT; c++) channels[c] = -32768.0f;
    can_apply_rules(ov->can_rules, ov->can_rule_count, line_id, data, channels);

    if (channels[CH_RPM] >= 0 && s_cbs.on_parsed_rpm)
        s_cbs.on_parsed_rpm((uint16_t)channels[CH_RPM]);
    if (channels[CH_SPEED] >= 0 && s_cbs.on_parsed_speed_kmh)
        s_cbs.on_parsed_speed_kmh((uint8_t)channels[CH_SPEED]);
    if (channels[CH_OIL_TEMP] > -40 && channels[CH_OIL_TEMP] <= 215 && s_cbs.on_parsed_oil_temp)
        s_cbs.on_parsed_oil_temp((uint32_t)(int16_t)channels[CH_OIL_TEMP]);
    if (channels[CH_COOLANT] > -40 && channels[CH_COOLANT] <= 215 && s_cbs.on_parsed_coolant_temp)
        s_cbs.on_parsed_coolant_temp((uint32_t)(int16_t)channels[CH_COOLANT]);
    if (channels[CH_TPS] >= 0 && s_cbs.on_parsed_throttle_position)
        s_cbs.on_parsed_throttle_position((uint32_t)channels[CH_TPS]);
    if (channels[CH_GEAR] > 0 && channels[CH_GEAR] < 127 && s_cbs.on_parsed_gear)
        s_cbs.on_parsed_gear((int8_t)channels[CH_GEAR]);

    mark_obd_data_valid();
    return true;
}

// Byte-wise feed: split into lines on \r\n and call parse_line for each line
static void zc6_can_monitor_feed(const uint8_t *data, size_t len)
{
    for (size_t i = 0; i < len; i++) {
        char ch = (char)data[i];
        if (ch == '>') { s_elm_ready = true; continue; }
        if (ch == '\r' || ch == '\n') {
            if (s_zc6_can_monitor_len > 0) {
                s_zc6_can_monitor_buf[s_zc6_can_monitor_len] = '\0';
                zc6_can_monitor_parse_line(s_zc6_can_monitor_buf);
                s_zc6_can_monitor_len = 0;
            }
            continue;
        }
        if ((unsigned char)ch < 0x20 || (unsigned char)ch > 0x7E) continue;
        if (s_zc6_can_monitor_len + 1 >= ZC6_CAN_MONITOR_BUF_SIZE)
            s_zc6_can_monitor_len = 0;
        s_zc6_can_monitor_buf[s_zc6_can_monitor_len++] = ch;
    }
}

// The poll task owns the command sequence. The BLE callback only stages a
// reply. Publish all four wheels together after restoring the engine address.
static tpms_cache_t s_tpms_cache;
static bool s_tpms_suspended;
static char s_engine_timeout[12];
static unsigned s_pressure_candidate;
static unsigned s_tpms_ticket;
static tpms_reply_t s_tpms_reply, s_tpms_expected;
static tpms_raw_t s_tpms_raw;
static bool s_tpms_use_raw[TPMS_2116 + 1];
static int64_t s_tpms_due_us[2];
static tpms_wheels_t s_tpms_staged;

tpms_view_t elm327_ble_get_tpms(void)
{
    const vehicle_profile_t *vp = vehicle_profile_get_active();
    if (!vp || (vp->generation != BRZ_ZD8 && vp->generation != BRZ_ZC6))
        return (tpms_view_t){.status = TPMS_UNSUPPORTED};
    if (!s_connected || s_ota_paused) return (tpms_view_t){.status = TPMS_OFFLINE};
    if (!elm327_ble_has_valid_data() || s_elm_profile != vp)
        return (tpms_view_t){.status = TPMS_WAITING};
    portENTER_CRITICAL(&s_signal_mux);
    tpms_cache_t cache = s_tpms_cache;
    bool suspended = s_tpms_suspended;
    portEXIT_CRITICAL(&s_signal_mux);
    if (suspended) return (tpms_view_t){.status = TPMS_NO_DATA, .temp_status = TPMS_NO_DATA};
    return tpms_view(&cache, esp_timer_get_time());
}

static bool tpms_wait_prompt(void)
{
    int64_t until = esp_timer_get_time() + 1200000;
    while (!s_elm_ready && s_connected && esp_timer_get_time() < until)
        ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(10));
    return s_elm_ready && s_connected && s_notify_ready && !s_ota_paused &&
           s_accept_obd_responses && s_elm_profile == vehicle_profile_get_active();
}

// Called only from the GATT task. A delayed response can arrive after an
// early prompt. Stage only the active request's reply, never a later slot's.
static void tpms_receive(const char *buf)
{
    portENTER_CRITICAL(&s_signal_mux);
    unsigned ticket = __atomic_load_n(&s_tpms_inflight, __ATOMIC_RELAXED);
    tpms_raw_t raw = s_tpms_raw;
    tpms_reply_t expected = s_tpms_expected;
    portEXIT_CRITICAL(&s_signal_mux);
    if (!ticket) return;

    tpms_wheels_t wheels = {0};
    tpms_reply_t reply = raw.did ? tpms_parse_raw(buf, &raw, &wheels)
                                : tpms_parse_reply(buf, &wheels);
    if (reply != expected && reply != TPMS_FIRST) {
        // Only a definite rejection can be unwound as an unapplied AT
        // setting. A stray data prompt leaves the adapter state unknown.
        const char *p = buf + strspn(buf, " \t\r\n");
        reply = expected == TPMS_OK && *p != '?' ? TPMS_IO_ERROR : TPMS_REJECTED;
    }
    portENTER_CRITICAL(&s_signal_mux);
    if (__atomic_load_n(&s_tpms_inflight, __ATOMIC_RELAXED) == ticket &&
        s_tpms_reply != expected && s_tpms_reply != TPMS_FIRST) {
        s_tpms_staged = wheels;
        s_tpms_raw = raw;
        s_tpms_reply = reply;
    }
    portEXIT_CRITICAL(&s_signal_mux);
}

static tpms_reply_t tpms_exchange(const char *command, tpms_reply_t expected,
                                  tpms_wheels_t *out, tpms_raw_t *raw)
{
    if (!tpms_wait_prompt()) return TPMS_IO_ERROR;
    portENTER_CRITICAL(&s_signal_mux);
    s_tpms_expected = expected;
    s_tpms_reply = TPMS_IO_ERROR;
    s_tpms_raw = raw ? *raw : (tpms_raw_t){0};
    if (!++s_tpms_ticket) ++s_tpms_ticket;
    __atomic_store_n(&s_tpms_inflight, s_tpms_ticket, __ATOMIC_RELEASE);
    portEXIT_CRITICAL(&s_signal_mux);
    esp_task_wdt_reset();
    // On the ZD8 capture 6116 and 6138 arrived ~436-440 ms after TX,
    // despite earlier prompts. Keep the receive context installed through
    // that window after an unmatched reply. Never delay a required FC.
    const int64_t settle_until = esp_timer_get_time() + 700000;
    bool complete = elm327_ble_send_ascii_blocking(command) && tpms_wait_prompt();
    while (complete && expected != TPMS_OK && esp_timer_get_time() < settle_until) {
        portENTER_CRITICAL(&s_signal_mux);
        bool rejected = s_tpms_reply == TPMS_REJECTED;
        portEXIT_CRITICAL(&s_signal_mux);
        if (!rejected) break;
        ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(10));
        complete = tpms_wait_prompt();
    }
    portENTER_CRITICAL(&s_signal_mux);
    __atomic_store_n(&s_tpms_inflight, 0, __ATOMIC_RELEASE);
    tpms_reply_t reply = complete ? s_tpms_reply : TPMS_IO_ERROR;
    if (reply == TPMS_FIRST && raw) *raw = s_tpms_raw;
    if (reply == expected && reply != TPMS_OK) *out = s_tpms_staged;
    portEXIT_CRITICAL(&s_signal_mux);
    return reply;
}

static bool poll_tpms(bool zd8, bool temperature)
{
    portENTER_CRITICAL(&s_signal_mux);
    bool suspended = s_tpms_suspended;
    portEXIT_CRITICAL(&s_signal_mux);
    // Drain group B before installing the TPMS receive context. Skip a busy
    // adapter instead of forcing a header change into an unfinished reply.
    if (suspended || esp_timer_get_time() < s_tpms_due_us[temperature] || !tpms_wait_prompt())
        return true;
    tpms_wheels_t wheels;
    // Retry a different pressure candidate only in the next pressure slot.
    static const tpms_reply_t pressure[] = {TPMS_221022, TPMS_2115, TPMS_2130};
    unsigned first = zd8 ? 0 : 1;
    unsigned candidates = sizeof(pressure) / sizeof(pressure[0]) - first;
    tpms_reply_t request = temperature ? TPMS_2116 : pressure[first + s_pressure_candidate % candidates];
    bool raw_mode = s_tpms_use_raw[request];
    tpms_reply_t reply = tpms_query(tpms_exchange, get_vehicle_fixed_header_cmd(),
                                    s_engine_timeout, request, raw_mode, &wheels);
    bool restored = reply != TPMS_IO_ERROR;
    int64_t now = esp_timer_get_time();
    portENTER_CRITICAL(&s_signal_mux);
    if (restored && s_connected) {
        tpms_sample_t *sample = temperature ? &s_tpms_cache.temperature : &s_tpms_cache.pressure;
        tpms_record(sample, now, wheels);
        // Keep the fast engine groups running between probes. Each extended
        // DID learns independently; a failed probe rotates only on a later turn.
        s_tpms_due_us[temperature] = now + 8000000;
        if (request != TPMS_221022 && reply == TPMS_REJECTED)
            s_tpms_use_raw[request] = !raw_mode;
        if (!temperature && reply == TPMS_REJECTED)
            s_pressure_candidate = (s_pressure_candidate + 1) % candidates;
    } else s_tpms_suspended = s_connected;
    portEXIT_CRITICAL(&s_signal_mux);
    if (!restored) ESP_LOGW(TAG, "TPMS exchange interrupted, reinitializing ELM");
    return restored;
}

// ELM327 init sequence (protocol selection + AT config + bus warm-up + oil-temp strategy).
// Called on every (re)connect and only after the notify subscription is ready, so handshake responses aren't lost before subscribing.
static void do_elm_init(void) {
    const int64_t init_start_us = esp_timer_get_time();
    s_accept_obd_responses = false;
    s_group_session = false;
    reset_obd_signal();
    s_elm_profile = vehicle_profile_get_active();
    ESP_LOGI(TAG, "OBD init start: profile=%s", s_elm_profile->name);
    char atsp_cmd[16];
    const nvs_user_cfg_t *cfg = nvs_cfg_get();
    s_standard_gear_pid_support = -1;
    s_gear_support_probes = 0;
    s_gear_unanswered = 0;
    s_gear_poll_us = 0;
    s_odometer_pid_support = -1;
    s_a4_candidate_gear = 0;
    s_a4_candidate_count = 0;
    s_fuel_status_pid_support = -1;
    s_fuel_status_probes = 0;
    s_slow_poll_index = 0;
    s_pressure_candidate = 0;
    memset(s_tpms_use_raw, 0, sizeof(s_tpms_use_raw));
    memset(s_tpms_due_us, 0, sizeof(s_tpms_due_us));
    portENTER_CRITICAL(&s_signal_mux);
    s_tpms_cache = (tpms_cache_t){0};
    portEXIT_CRITICAL(&s_signal_mux);
    s_group_failures[0] = s_group_failures[1] = 0;
    obd_data_reset_fuel_inputs();
    obd_data_reset_factory_odometer();
    obd_data_set_fuel_rate_unavailable();
    obd_data_reset_gear();

    // ---- Protocol selection ----
    uint8_t protocol_to_use = cfg->protocol;
    // Vehicle-forced protocol takes priority (some ECUs/adapters are unstable with auto-detect; skip detection when a profile sets one)
    const vehicle_profile_t *vp_proto = vehicle_profile_get_active();
    if (vp_proto && vp_proto->forced_protocol != 0) {
        protocol_to_use = vp_proto->forced_protocol;
        ESP_LOGD(TAG, "Vehicle '%s' forces protocol %d (skip auto-detect)", vp_proto->name, protocol_to_use);
    } else if (protocol_to_use == 0) {
        // Auto protocol detection — abort immediately if BLE dropped during detection
        ESP_LOGD(TAG, "Protocol auto-detect enabled (current NVS: 0-auto)");
        int detected_proto = elm327_auto_detect_protocol();
        if (!s_connected) {
            ESP_LOGW(TAG, "BLE disconnected during protocol auto-detect, aborting init");
            return;
        }
        if (detected_proto > 0) {
            protocol_to_use = (uint8_t)detected_proto;
            nvs_user_cfg_t new_cfg = *cfg;
            new_cfg.protocol = protocol_to_use;
            nvs_cfg_set(&new_cfg);
            ESP_LOGD(TAG, "Protocol auto-detect SUCCESS! Saving protocol %d to NVS", protocol_to_use);
        } else {
            protocol_to_use = 6;
            ESP_LOGW(TAG, "Protocol auto-detect FAILED, using fallback protocol 6");
        }
    }

    snprintf(atsp_cmd, sizeof(atsp_cmd), "ATSP%d\r", protocol_to_use);
    const char *fixed_header_cmd = get_vehicle_fixed_header_cmd();
    // Timeout command: prefer the override's obd_timeout first, then the profile's obd_timeout, default 0x19
    const vehicle_override_t *vp_ov = vehicle_profile_get_override();
    uint8_t timeout_val = (vp_ov && vp_ov->obd_timeout) ? vp_ov->obd_timeout
                          : ((vp_proto && vp_proto->obd_timeout) ? vp_proto->obd_timeout : 0x19);
    snprintf(s_engine_timeout, sizeof(s_engine_timeout), "ATST %02X\r", timeout_val);
    const char *init_cmds[] = {
        "ATZ\r", "ATE0\r", "ATL0\r", "ATS1\r", "ATH0\r", "ATAT1\r", s_engine_timeout,
        atsp_cmd, fixed_header_cmd,
    };
    for (size_t i = 0; i < (sizeof(init_cmds) / sizeof(init_cmds[0])); ++i) {
        if (!s_connected) { ESP_LOGW(TAG, "BLE disconnected during ELM init seq, aborting"); return; }
        elm327_ble_send_ascii_blocking(init_cmds[i]);
        vTaskDelay(pdMS_TO_TICKS(30));
    }
    // Bus warm-up: send 01 00 a few extra times to give the vehicle CAN/ELM protocol time to handshake (the bus may not be awake on a cold start)
    for (int probe = 0; probe < 3; ++probe) {
        if (!s_connected) { ESP_LOGW(TAG, "BLE disconnected during bus warm-up, aborting"); return; }
        elm327_ble_send_ascii_blocking("01 00\r");
        vTaskDelay(pdMS_TO_TICKS(150));
    }

    s_expect_mode21 = false;
    // ---- Init the oil-temp query strategy (based on vehicle profile config) ----
    init_oil_temp_strategy();
    obd_data_reset_temp_cache();
    s_zc_can_obd_phase = false;
    s_zc_can_obd_round_started = false;
    s_zc6_can_temp_probe_last_us = 0;
    s_last_obd_valid_us = esp_timer_get_time();   // give a fresh "valid data" baseline so self-heal doesn't trigger right after init
    s_accept_obd_responses = (s_elm_profile == vehicle_profile_get_active());
    if (s_accept_obd_responses) s_profile_transition = false;
    ESP_LOGI(TAG, "OBD init complete: elapsed_ms=%lld accept=%u",
             (long long)((esp_timer_get_time() - init_start_us) / 1000),
             (unsigned)s_accept_obd_responses);
}

static bool poll_pid_group(bool group_b, bool toyota_oil, bool zd8)
{
    // Module requests replace the sixth PID, one per B turn on both generations.
    enum { SLOW_PRESSURE = 0x100, SLOW_TEMPERATURE };
    static const unsigned slow_items[] = {0x0F, 0x05, 0x5C, 0x42, 0x2F, 0x5E, 0x40,
                                          SLOW_PRESSURE, SLOW_TEMPERATURE};
    uint8_t pids[] = {0x0C, 0x0D, 0x10, 0x11, 0x04, 0x03};
    unsigned count = sizeof(pids);
    const char *extra = NULL;
    unsigned tpms = 0;
    if (group_b) {
        pids[3] = 0x44;
        pids[4] = 0x0E;
        unsigned slots = sizeof(slow_items) / sizeof(slow_items[0]);
        unsigned slow = slow_items[s_slow_poll_index];
        s_slow_poll_index = (s_slow_poll_index + 1) % slots;
        if (slow >= SLOW_PRESSURE) tpms = slow;
        else if (slow == 0x40) extra = "0140\r";
        else if (slow == 0x5C && toyota_oil) extra = "2101\r";
        else pids[5] = (uint8_t)slow;
        if (extra || tpms) --count;
    } else if (s_fuel_status_pid_support == 0) {
        pids[5] = 0x44;
    }

    if (s_group_failures[group_b] >= 2) {
        for (unsigned i = 0; i < count; ++i) {
            char command[6];
            snprintf(command, sizeof(command), "01%02X\r", pids[i]);
            elm327_ble_send_ascii_blocking(command);
        }
    } else {
        char command[16] = "01";
        for (unsigned i = 0; i < count; ++i)
            snprintf(command + 2 + i * 2, 4, "%02X\r", pids[i]);
        elm327_ble_send_ascii_blocking(command);
    }
    if (extra) elm327_ble_send_ascii_blocking(extra);
    return !tpms || poll_tpms(zd8, tpms == SLOW_TEMPERATURE);
}

static void obd_poll_task(void *arg) {
    s_poll_task_handle = xTaskGetCurrentTaskHandle();
    esp_task_wdt_add(NULL);  // register with the watchdog
    uint32_t tick_count = 0;
    bool inited = false;
    uint8_t heal_attempts = 0;   // consecutive self-heal count; escalates to a forced reconnect if resending ATZ a few times still yields no data

    // Legacy profiles use the 6-slot poll: 0=MAF/Oil pressure, 1=Load, 2=TPS, 3=Fuel status/Boost,
    // 4=AFR, 5=rotating IAT/CLT/OIL/BAT/LEVEL/5E/40.
    // Each slot appends RPM (even) or speed (odd); no standalone duplicates.
    while (1)
    {
        esp_task_wdt_reset();  // feed the watchdog
        // Showroom mode: pause OBD polling to avoid overwriting the dummy data
        extern bool ui_showroom_is_active(void);
        if (ui_showroom_is_active()) {
            vTaskDelay(pdMS_TO_TICKS(500));
            continue;
        }
        // WiFi OTA: keep the ELM327 polling quiet so BLE stops competing for the radio.
        if (s_ota_paused) {
            vTaskDelay(pdMS_TO_TICKS(200));
            continue;
        }
        // Not connected or notify subscription not ready → mark for re-init and wait
        if (!s_connected || !s_notify_ready) {
            inited = false;
            ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(300));
            continue;
        }
        // Init only after the notify subscription is ready following a (re)connect; re-runs on every reconnect (fixes "must disconnect/reconnect to get readings")
        if (!inited) {
            do_elm_init();
            // do_elm_init may have aborted early due to disconnect; don't mark inited in that case
            if (!s_connected) continue;
            inited = true;
            tick_count = 0;
            continue;
        }
        // Both supported profiles use this same serial loop. Rebuild cached
        // oil strategy/capabilities on a model change, before any new polling.
        // do_elm_init drains the outstanding reply through the normal sender;
        // receive-side profile checks discard replies from the old model.
        if (s_elm_profile != vehicle_profile_get_active()) {
            s_profile_transition = true;
            s_accept_obd_responses = false;
            inited = false;
            continue;
        }
        // Real valid data is flowing (any frame parsed since the last round) → clear the self-heal counter.
        // Must NOT judge by timestamp: do_elm_init also refreshes the timestamp; if that counted as "data flowing",
        // heal_attempts would be cleared right after every re-init and the "3 consecutive self-heals → forced reconnect" escalation could never run.
        if (s_got_valid_data) {
            s_got_valid_data = false;
            heal_attempts = 0;
        }
        // Self-heal: no valid data for >10s straight (covers no response / SEARCHING / UNABLE TO CONNECT / NO DATA).
        if ((esp_timer_get_time() - s_last_obd_valid_us) > 10000000) {
            s_last_obd_valid_us = esp_timer_get_time();
            heal_attempts++;
            if (heal_attempts >= 3) {
                // Retried ATZ a few times with still no data → force-close BLE; the DISCONNECT callback auto-reconnects,
                // equivalent to automatically doing a "manual disconnect/reconnect" (re-subscribe notify + re-run init; by then the bus is usually awake).
                ESP_LOGW(TAG, "Self-heal escalate: force BLE reconnect (re-init didn't help)");
                heal_attempts = 0;
                inited = false;
                esp_ble_gattc_close(s_gattc_if, s_conn_id);
                vTaskDelay(pdMS_TO_TICKS(300));
                continue;
            }
            ESP_LOGW(TAG, "No valid OBD data >10s, re-init ELM (self-heal #%u)...", heal_attempts);
            inited = false;
            continue;
        }
        // ---- Mixed CAN/OBD mode ----
        //  - Frozen legacy mixed profiles keep OBD as the main loop and open short ATMA probe windows only
        //    when we need to refresh CAN temps/TPS.
        const vehicle_profile_t *vp_poll = vehicle_profile_get_active();
        const vehicle_override_t *ov_poll = vehicle_profile_get_override();
        bool can_broadcast = vp_poll && vp_poll->can_broadcast_mode;
        bool can_has_rpm = can_rules_have_channel(ov_poll, CH_RPM);
        bool can_has_coolant = can_rules_have_channel(ov_poll, CH_COOLANT);
        bool can_has_tps = can_rules_have_channel(ov_poll, CH_TPS);
        bool can_has_oil = can_rules_have_channel(ov_poll, CH_OIL_TEMP);
        bool can_has_gear = can_rules_have_channel(ov_poll, CH_GEAR);
        bool can_needs_monitor_probe = can_has_coolant || can_has_tps || can_has_oil || can_has_gear;
        bool can_obd_primary = can_broadcast && !can_has_rpm;
        uint32_t can_obd_interval = can_has_rpm ? ZC6_CAN_OBD_INTERVAL : 1;
        uint32_t can_atma_delay_ms = can_has_rpm ? 120u : 30u;
        can_expire_stale_temp_channels();

        if (!can_obd_primary && can_broadcast && !s_zc_can_obd_phase) {
            // ---- ATMA phase: receive CAN broadcast frames ----
            if (!s_zc6_can_monitor_active) {
                zc6_can_monitor_enter();
                s_zc6_can_monitor_obd_cycle = 0;
            }
            // Self-heal
            if (s_zc6_can_monitor_entered_us > 0 &&
                (esp_timer_get_time() - s_last_obd_valid_us) > 10000000) {
                zc6_can_monitor_exit();
                zc6_can_monitor_enter();
                s_zc6_can_monitor_obd_cycle = 0;
                vTaskDelay(pdMS_TO_TICKS(can_atma_delay_ms));
                continue;
            }
            s_zc6_can_monitor_obd_cycle++;
            if (s_zc6_can_monitor_obd_cycle >= can_obd_interval) {
                // Switch to the OBD phase
                zc6_can_monitor_exit();
                s_zc_can_obd_phase = true;
                s_zc_can_obd_round_started = can_has_rpm;
                tick_count = can_has_rpm ? 1 : 0;
            }
            vTaskDelay(pdMS_TO_TICKS(can_atma_delay_ms));
            continue;
        }

        // ---- Standard OBD polling (ZC/N6 CAN's OBD phase, or non-CAN profiles) ----
        // Fully reuses the switch(tick_count) below, identical to regular ZC/N6
        if (!can_obd_primary && can_broadcast && s_zc_can_obd_phase && tick_count == 0) {
            if (!s_zc_can_obd_round_started) {
                s_zc_can_obd_round_started = true;
            } else {
                // One standard OBD round done, return to the ATMA phase
                s_zc_can_obd_phase = false;
                s_zc_can_obd_round_started = false;
                zc6_can_monitor_enter();
                s_zc6_can_monitor_obd_cycle = 0;
                vTaskDelay(pdMS_TO_TICKS(can_atma_delay_ms));
                continue;
            }
        }

        bool grouped = !can_broadcast && vp_poll &&
            vp_poll->generation != BRZ_NONE;
        bool completed_obd_round = grouped ? tick_count == 1 : tick_count == 5;
        if (grouped) {
            if (!poll_pid_group(tick_count == 1, vehicle_profile_is_zc6_pid(vp_poll),
                                vp_poll->generation == BRZ_ZD8)) {
                s_accept_obd_responses = false;
                inited = false;
                continue;
            }
            tick_count ^= 1u;
        } else {
        switch(tick_count)
        {
            case 0:// Engine oil pressure (Mode 22 DID, per-profile: 4436=B58, 586F=N55) — physical header, only for OBD-oil-pressure profiles
                {
                    const vehicle_profile_t *vp = vehicle_profile_get_active();
                    if (vp && vp->obd_oil_pressure_did != 0) {
                        const vehicle_override_t *ov = vehicle_profile_get_override();
                        const char *phys_hdr = (ov && ov->uds_header_cmd) ? ov->uds_header_cmd : "ATSH7E0\r";
                        char cmd[16];
                        elm327_ble_send_ascii_blocking(phys_hdr);
                        snprintf(cmd, sizeof(cmd), "22 %02X %02X\r",
                                 (vp->obd_oil_pressure_did >> 8) & 0xFF, vp->obd_oil_pressure_did & 0xFF);
                        elm327_ble_send_ascii_blocking(cmd);
                        elm327_ble_send_ascii_blocking(get_vehicle_fixed_header_cmd());
                    } else {
                        elm327_ble_send_ascii_blocking("01 10\r"); // reuse unused oil-pressure slot for MAF
                    }
                }
                break;
            case 1: // Engine load, once per round without a time gate.
                elm327_ble_send_ascii_blocking("01 04\r");
                break;
            case 2: // Throttle position, once per round.
                if (!(can_broadcast && can_has_tps))
                    elm327_ble_send_ascii_blocking("01 11\r");
                break;
            case 3:// Boost pressure: intake manifold absolute pressure (0x0B, kPa), queried only for turbo profiles
                {
                    const vehicle_profile_t *vp = vehicle_profile_get_active();
                    if (vp && vp->has_boost) {
                        elm327_ble_send_ascii_blocking("01 0B\r");
                    } else {
                        send_fuel_status_request(); // reuse ZD8's unused boost slot
                    }
                }
                break;
            case 4: // Commanded air-fuel ratio, once per round.
                elm327_ble_send_ascii_blocking("01 44\r");
                break;
            case 5: // One slow channel per round; no fixed time gate.
                {
                    uint8_t slow = s_slow_poll_index;
                    s_slow_poll_index = (s_slow_poll_index + 1u) % 7u;
                    if (slow == 0) {
                        elm327_ble_send_ascii_blocking("01 0F\r");
                    } else if (slow == 1) {
                        if (!(can_broadcast && can_has_coolant))
                            elm327_ble_send_ascii_blocking("01 05\r");
                    } else if (slow == 2) {
                        if (can_broadcast && can_has_oil) break;
                        {
                            const oil_formula_t *oil_f = NULL;
                            if (s_oil_use_override) {
                                oil_f = (s_oil_override_idx == 0) ? s_oil_formula_pri : s_oil_formula_sec;
                            }

                            if (oil_f && oil_f->type != OIL_SPECIAL) {
                                char cmd_buf[24];
                                const char *uds_hdr = (s_ov && s_ov->uds_header_cmd) ? s_ov->uds_header_cmd : NULL;
                                bool need_phys = !uds_hdr && s_ov && s_ov->functional_addr && oil_f->type == OIL_UDS_22;
                                if (uds_hdr) elm327_ble_send_ascii_blocking(uds_hdr);
                                else if (need_phys) elm327_ble_send_ascii_blocking("ATSH7E0\r");
                                if (oil_formula_build_cmd(oil_f, cmd_buf, sizeof(cmd_buf))) {
                                    elm327_ble_send_ascii_blocking(cmd_buf);
                                }
                                if (uds_hdr) elm327_ble_send_ascii_blocking(get_vehicle_fixed_header_cmd());
                                else if (need_phys) elm327_ble_send_ascii_blocking("ATSH7DF\r");
                            } else if (oil_f && oil_f->type == OIL_SPECIAL && oil_f->special_id == 0) {
                                elm327_ble_send_ascii_blocking("21 01\r");
                            } else {
                                uint8_t poll_idx = 0;
                                oil_temp_query_mode_t mode = get_next_oil_query_mode(&poll_idx);
                                if (mode == OIL_TEMP_MODE_PID_5C)
                                    elm327_ble_send_ascii_blocking("01 5C\r");
                                else if (mode == OIL_TEMP_MODE_TOYOTA_21_01)
                                    elm327_ble_send_ascii_blocking("21 01\r");
                                else {
                                    char cmd_buf[24];
                                    oil_formula_t legacy_f = {0};
                                    legacy_f.type = OIL_UDS_22;
                                    legacy_f.pid_len = 2;
                                    switch (mode) {
                                        case OIL_TEMP_MODE_UDS_22_10_17: legacy_f.pid[0]=0x10; legacy_f.pid[1]=0x17; break;
                                        case OIL_TEMP_MODE_MAZDA_22_111F: legacy_f.pid[0]=0x11; legacy_f.pid[1]=0x1F; break;
                                        case OIL_TEMP_MODE_MAZDA_22_1310: legacy_f.pid[0]=0x13; legacy_f.pid[1]=0x10; break;
                                        case OIL_TEMP_MODE_MINI_22_5822: legacy_f.pid[0]=0x58; legacy_f.pid[1]=0x22; break;
                                        case OIL_TEMP_MODE_BMW_22_4402:
                                        case OIL_TEMP_MODE_BMW_G_22_4402: legacy_f.pid[0]=0x44; legacy_f.pid[1]=0x02; break;
                                        case OIL_TEMP_MODE_BMW_22_03F3: legacy_f.pid[0]=0x03; legacy_f.pid[1]=0xF3; break;
                                        case OIL_TEMP_MODE_BMW_22_D002: legacy_f.pid[0]=0xD0; legacy_f.pid[1]=0x02; break;
                                        case OIL_TEMP_MODE_BMW_22_111F: legacy_f.pid[0]=0x11; legacy_f.pid[1]=0x1F; break;
                                        default: legacy_f.type = OIL_STD_PID; legacy_f.pid[0]=0x5C; legacy_f.pid_len=1; break;
                                    }
                                    bool need_phys = (mode == OIL_TEMP_MODE_BMW_22_03F3 ||
                                                      mode == OIL_TEMP_MODE_BMW_G_22_4402 ||
                                                      mode == OIL_TEMP_MODE_BMW_22_D002 ||
                                                      mode == OIL_TEMP_MODE_BMW_22_111F);
                                    if (need_phys) elm327_ble_send_ascii_blocking("ATSH7E0\r");
                                    if (oil_formula_build_cmd(&legacy_f, cmd_buf, sizeof(cmd_buf)))
                                        elm327_ble_send_ascii_blocking(cmd_buf);
                                    if (need_phys) elm327_ble_send_ascii_blocking("ATSH7DF\r");
                                }
                                s_oil_query_mode = poll_idx;
                            }
                        }
                    } else if (slow == 3) {
                        elm327_ble_send_ascii_blocking("01 42\r");
                    } else if (slow == 4) {
                        elm327_ble_send_ascii_blocking("01 2F\r");
                    } else if (slow == 5) {
                        elm327_ble_send_ascii_blocking("01 5E\r");
                    } else {
                        elm327_ble_send_ascii_blocking("01 40\r");
                    }
                }
                break;
            default:
                break;
        }

        if (!can_broadcast || can_obd_primary) {
            // Only appended samples: three RPM and three speed requests per
            // round. Alternating samples remain spread across all six slots.
            if ((tick_count % 2u) != 0u) {
                elm327_ble_send_ascii_blocking("01 0D\r");
            } else {
                send_rpm_request("dup");
            }
        }

        tick_count++;
        if(tick_count >= 6)
        {
            tick_count = 0;
        }
        } // end standard OBD poll block

        if (can_obd_primary && can_needs_monitor_probe && completed_obd_round) {
            int64_t now_us = esp_timer_get_time();
            if (s_zc6_can_temp_probe_last_us == 0 ||
                (now_us - s_zc6_can_temp_probe_last_us) >= ZC6_CAN_TEMP_PROBE_INTERVAL_US) {
                zc6_can_monitor_probe_window(ZC6_CAN_TEMP_PROBE_WINDOW_MS);
                s_zc6_can_temp_probe_last_us = esp_timer_get_time();
            }
        }

        // Inter-slot idle gap: prefer the override's poll_gap_ms first, then the profile's poll_gap_ms (e.g. ZC/N6, MX-5 ND use 1ms); fall back to the global default 30ms.
        // Too small overwhelms cheap BLE adapters; profiles with fast CAN-bus response can safely go smaller.
        // If the user sets poll_gap_ms = 0, skip vTaskDelay and move on directly.
        {
            const vehicle_override_t *ov_gap = vehicle_profile_get_override();
            const vehicle_profile_t *vp_gap = vehicle_profile_get_active();
            uint32_t gap = (ov_gap && ov_gap->poll_gap_ms > 0)
                           ? ov_gap->poll_gap_ms
                           : ((vp_gap && vp_gap->poll_gap_ms > 0)
                              ? vp_gap->poll_gap_ms : OBD_POLL_SLOT_GAP_MS);
            if (gap > 0) vTaskDelay(pdMS_TO_TICKS(gap));
        }
    }
}

static void start_scan(void) {
    esp_ble_gap_start_scanning(10); // 10s
}

static bool match_device_target(const esp_ble_gap_cb_param_t *pr, const char *target_name,
                                char *found_name, size_t found_name_len) {
    if (!pr) return false;
    ble_adv_extract_name(pr->scan_rst.ble_adv, pr->scan_rst.adv_data_len, pr->scan_rst.scan_rsp_len,
                     found_name, found_name_len);
    (void)target_name;

    // Only exact MAC matches: never auto-connect when no MAC is bound (no fuzzy name matching,
    // to prevent connecting to a nearby same-named adapter that yields no data). The user must manually select and bind a MAC on the BLE SCAN page.
    if (!s_target_bda_valid) return false;
    return memcmp(pr->scan_rst.bda, s_target_bda, sizeof(esp_bd_addr_t)) == 0;
}

static void request_discovery(void) {
    // NULL = discover all services, to stay compatible with ELM327 adapters using different UUIDs
    esp_ble_gattc_search_service(s_gattc_if, s_conn_id, NULL);
}

static void enable_notify_if_ready(void) {
    if (s_cccd_handle) {
        uint8_t notify_en[2] = {0x01, 0x00};
        esp_ble_gattc_write_char_descr(s_gattc_if, s_conn_id, s_cccd_handle,
                                       sizeof(notify_en), notify_en,
                                       ESP_GATT_WRITE_TYPE_RSP, ESP_GATT_AUTH_REQ_NONE);
    }
}

static void gattc_event_handler(esp_gattc_cb_event_t event, esp_gatt_if_t gattc_if, esp_ble_gattc_cb_param_t *param);
static void gap_event_handler(esp_gap_ble_cb_event_t event, esp_ble_gap_cb_param_t *param);

void elm327_ble_init_and_start(const char *target_name, const elm327_ble_callbacks_t *cbs) {
    if (cbs) s_cbs = *cbs;
    if (target_name && target_name[0]) {
        strncpy(s_target_name, target_name, sizeof(s_target_name)-1);
        s_target_name[sizeof(s_target_name)-1] = '\0';
    }

    // Boot initializes the shared stack before binding the OBD target. Reuse
    // that registration; a second GATT client can duplicate link/setup events.
    if (s_ble_inited) {
        if (s_scan_params_ready && s_target_bda_valid && !s_scan_only_mode &&
            !s_connected && !s_ota_paused) {
            start_scan();
        }
        // If registration is pending, scan-parameter completion starts scanning.
        return;
    }

    esp_bt_controller_config_t bt_cfg = BT_CONTROLLER_INIT_CONFIG_DEFAULT();
    esp_bt_controller_mem_release(ESP_BT_MODE_CLASSIC_BT);
    if (esp_bt_controller_get_status() == ESP_BT_CONTROLLER_STATUS_IDLE) {
        ESP_ERROR_CHECK(esp_bt_controller_init(&bt_cfg));
    }
    if (esp_bt_controller_get_status() != ESP_BT_CONTROLLER_STATUS_ENABLED) {
        ESP_ERROR_CHECK(esp_bt_controller_enable(ESP_BT_MODE_BLE));
    }
    if (!esp_bluedroid_get_status()) {
        // Raise the local ATT MTU from the 23-byte default: the phone OTA app requests
        // 517 and the negotiated MTU is min(both). 23 bytes would cripple OTA throughput
        // (20-byte writes) and force long-read fragmentation for the manifest.
        esp_ble_gatt_set_local_mtu(517);
        ESP_ERROR_CHECK(esp_bluedroid_init());
        ESP_ERROR_CHECK(esp_bluedroid_enable());
    } else if (esp_bluedroid_get_status() != ESP_BLUEDROID_STATUS_ENABLED) {
        ESP_ERROR_CHECK(esp_bluedroid_enable());
    }

    ESP_ERROR_CHECK(esp_ble_gap_register_callback(gap_event_handler));
    ESP_ERROR_CHECK(esp_ble_gattc_register_callback(gattc_event_handler));
    ESP_ERROR_CHECK(esp_ble_gattc_app_register(0));
    s_ble_inited = true;
}

bool elm327_ble_send_command(const uint8_t *data, size_t len) {
    if (!s_connected || s_char_write_handle == 0) {
        s_elm_ready = true; // restore the flag when unable to send, to prevent a permanent timeout
        return false;
    }
    if (len == 0 || data == NULL) { s_elm_ready = true; return false; }
    perf_request(data, len);
    esp_err_t err = esp_ble_gattc_write_char(s_gattc_if, s_conn_id, s_char_write_handle,
                                             len, (uint8_t *)data,
                                             s_write_type, ESP_GATT_AUTH_REQ_NONE);
    if (err != ESP_OK) {
        perf_emit(PERF_CANCEL, PERF_SEND_FAIL, perf_now(), 0);
        s_elm_ready = true; // also restore on send failure
    }
    return err == ESP_OK;
}

// Block until the previous response ends ('>' received) before sending.
// Uses FreeRTOS task notifications instead of 10ms polling: xTaskNotify wakes immediately on '>', zero wait overhead.
bool elm327_ble_send_ascii_blocking(const char *ascii_cmd)
{
    // Fast-exit when disconnected: no point waiting for a '>' that will never arrive.
    // Prevents up to 3s of pointless blocking per command after a BLE drop.
    if (!s_connected) {
        s_elm_ready = true;
        return false;
    }
    if (!s_elm_ready) {
        uint32_t waited_ms = 0;
        while (!s_elm_ready && waited_ms < 3000) {
            // Disconnect mid-wait → abort immediately instead of waiting up to 3s
            if (!s_connected) { s_elm_ready = true; return false; }
            // Wait at most 10ms (as a fallback); xTaskNotify wakes early when '>' arrives
            ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(10));
            waited_ms += 10;
            // Feed the watchdog: this wait loop itself can run close to 3s (adapter unresponsive / protocol detection timing out repeatedly).
            // The TWDT timeout is only 5s; without feeding here, a few consecutive protocol-detect timeouts would
            // trip the obd_poll task's watchdog and reboot (reproduced in testing).
            esp_task_wdt_reset();
        }
        if (!s_elm_ready) {
            perf_emit(PERF_CANCEL, PERF_TIMEOUT, perf_now(), 0);
            ESP_LOGW(TAG, "Timeout (>3s) waiting previous response, forcing send: %s", ascii_cmd);
            // The next prompt may terminate the abandoned reply. Drain it;
            // never combine its prefix with a new request's response.
            if (s_group_count) {
                unsigned group = s_group_pids[3] == 0x44;
                if (s_group_failures[group] < 2) ++s_group_failures[group];
            }
            if (zc6_response_guarded()) s_accum_discard = true;
            s_elm_ready = true;
        }
    }
    s_elm_ready = false;
    uint8_t buf[32];
    size_t n = elm327_ble_ascii_cmd_to_bytes(ascii_cmd, buf, sizeof(buf));
    if (n) {
        // Set context after waiting for the PREVIOUS reply, before submitting
        // the new write. This also clears an unanswered Mode21 on timeout.
        s_group_count = 0;
        if (n >= 7 && n <= 15 && n % 2 && buf[0] == '0' && buf[1] == '1') {
            unsigned count = (n - 3) / 2;
            for (unsigned i = 0; i < count; ++i)
                s_group_pids[i] = (uint8_t)(16 * group_digit(buf[2 + 2*i]) + group_digit(buf[3 + 2*i]));
            s_group_session = true;
            s_group_count = count;
        }
        s_zc6_request = vehicle_profile_is_zc6_pid(vehicle_profile_get_active());
        s_expect_mode21 = s_zc6_request && n == 5 && memcmp(buf, "2101\r", 5) == 0;
        bool sent = elm327_ble_send_command(buf, n);
        if (sent) obd_poll_health_request(buf, n);
        if (!sent) s_expect_mode21 = false;
        return sent;
    }
    else {
        s_elm_ready = true;
        return false;
    }
}

// Copy an ASCII command (e.g. "01 0C\r") into the output buffer, stripping whitespace while keeping the ASCII format the ELM327 expects
size_t elm327_ble_ascii_cmd_to_bytes(const char *ascii, uint8_t *out_buf, size_t out_buf_len) {
    size_t out = 0;
    const char *p = ascii;
    while (*p && out < out_buf_len) {
        if (*p == ' ' || *p == '\t') {
            p++;                // skip whitespace
            continue;
        }
        out_buf[out++] = (uint8_t)(*p++); // copy the ASCII byte directly
    }
    return out;
}

static void dispatch_mode01(unsigned pid, uint32_t *d, int dc)
{
    if (s_protocol_detect_idx < 0)
        obd_poll_health_response((uint8_t)pid, d, (size_t)dc);
    switch (pid) {
        case 0x00: // Supported PIDs 01-20: PID 03 is byte A bit 5
            if (dc >= 4) {
                s_fuel_status_pid_support = (d[0] & 0x20u) ? 1 : 0;
                ESP_LOGI(TAG, "[FUEL_CAP] PID0103=%s mask=%02X%02X%02X%02X",
                         s_fuel_status_pid_support ? "supported" : "unsupported",
                         d[0], d[1], d[2], d[3]);
                if (!s_fuel_status_pid_support) obd_data_set_fuel_status(0);
            }
            break;
        case 0x03: // Status 4 is load enrichment OR decel cut; not a direct cutoff bit
            if (dc >= 2 && s_cbs.on_parsed_fuel_status) {
                s_fuel_status_pid_support = 1;
                s_cbs.on_parsed_fuel_status((uint8_t)d[0]);
            }
            break;
        case 0x40: // Low-rate capability observation, not a polling gate.
            if (dc >= 4 && s_protocol_detect_idx < 0) {
                bool supported = (d[3] & 0x04u) != 0;
                ESP_LOGI(TAG, "[FUEL_CAP] PID015E=%s mask=%02X%02X%02X%02X",
                         supported ? "supported" : "unsupported",
                         d[0], d[1], d[2], d[3]);
                if (!supported) obd_data_set_fuel_rate_unavailable();
            }
            break;
        case 0xA0: // Supported PIDs A1-C0; A4=byte A bit4, A6=byte A bit2
            if (dc >= 4 && s_protocol_detect_idx < 0) {
                s_standard_gear_pid_support = (d[0] & 0x10u) ? 1 : 0;
                s_odometer_pid_support = (d[0] & 0x04u) ? 1 : 0;
                ESP_LOGI(TAG, "[ODO_CAP] PID01A6=%s mask=%02X%02X%02X%02X",
                         s_odometer_pid_support ? "supported" : "unsupported",
                         d[0], d[1], d[2], d[3]);
            }
            break;
        case 0x04: // Engine load (0~100%)
            if (dc >= 1 && s_cbs.on_parsed_load_pct && s_protocol_detect_idx < 0)
                s_cbs.on_parsed_load_pct((uint32_t)d[0] * 100 / 255);
            break;
        case 0x05: // Coolant temp
            if (dc >= 1 && s_cbs.on_parsed_coolant_temp && s_protocol_detect_idx < 0)
                s_cbs.on_parsed_coolant_temp((uint32_t)((int32_t)d[0] - 40));
            break;
        case 0x0C: // RPM
            if (dc >= 2) {
                uint16_t rpm_val = (uint16_t)(((d[0] << 8) | d[1]) / 4);

                if (s_protocol_detect_idx >= 0) {
                    // Protocol detection mode
                    s_protocol_detect_rpm = (int32_t)rpm_val;
                    s_protocol_detect_got_response = true;
                } else {
                    // Normal mode
                    if (s_cbs.on_parsed_rpm)
                        s_cbs.on_parsed_rpm(rpm_val);
                    if (!s_first_rpm_logged) {
                        s_first_rpm_logged = true;
                        ESP_LOGI(TAG, "OBD first RPM: connected_ms=%lld rpm=%u",
                                 (long long)((esp_timer_get_time() - s_obd_connected_us) / 1000),
                                 (unsigned)rpm_val);
                    }
                }
            }
            break;
        case 0x0D: // Vehicle speed
            if (dc >= 1 && s_cbs.on_parsed_speed_kmh && s_protocol_detect_idx < 0)
                s_cbs.on_parsed_speed_kmh((uint8_t)d[0]);
            break;
        case 0x0E:
            if (dc == 1 && d[0] <= 255 && s_protocol_detect_idx < 0)
                obd_data_set_ignition_x2((int16_t)d[0] - 128);
            break;
        case 0x0F: // Intake air temp
            if (dc >= 1 && s_cbs.on_parsed_intake_temp && s_protocol_detect_idx < 0)
                s_cbs.on_parsed_intake_temp((uint32_t)((int32_t)d[0] - 40));
            break;
        case 0x10: // Mass air flow: raw value is g/s x100
            if (dc >= 2 && s_cbs.on_parsed_maf && s_protocol_detect_idx < 0)
                s_cbs.on_parsed_maf((d[0] << 8) | d[1]);
            break;
        case 0x2F: // Fuel tank level, A * 100 / 255 percent
            if (dc >= 1 && s_protocol_detect_idx < 0) {
                obd_data_set_fuel_level_x100((uint16_t)((d[0] * 10000UL + 127) / 255));
            }
            break;
        case 0x11: // Throttle position TPS (0~100%)
            if (dc >= 1 && s_cbs.on_parsed_throttle_position && s_protocol_detect_idx < 0)
                s_cbs.on_parsed_throttle_position((uint32_t)d[0] * 100 / 255);
            break;
        case 0x0B: // Intake manifold absolute pressure MAP (kPa) → boost gauge pressure
            if (dc >= 1 && s_cbs.on_parsed_manifold_pressure && s_protocol_detect_idx < 0)
                s_cbs.on_parsed_manifold_pressure((uint32_t)d[0]);
            break;
        case 0x5C: // Oil temp PID (standard, used for ZD8)
            if (dc >= 1 && s_cbs.on_parsed_oil_temp && s_protocol_detect_idx < 0) {
                int32_t oil_temp = (int32_t)d[0] - 40;
                // Validate range: -40 to 215°C
                if (oil_temp >= -40 && oil_temp <= 215) {
                    record_oil_temp_success(OIL_TEMP_MODE_PID_5C);
                    s_cbs.on_parsed_oil_temp((uint32_t)oil_temp);
                } else {
                    record_oil_temp_failure(OIL_TEMP_MODE_PID_5C);
                }
            }
            break;
        case 0x42: // Battery voltage (mV)
            if (dc >= 2 && s_cbs.on_parsed_control_module_voltage && s_protocol_detect_idx < 0)
                s_cbs.on_parsed_control_module_voltage((d[0] << 8) | d[1]);
            break;
        case 0x44: // Air-fuel ratio AFR - Commanded Equivalence Ratio (λ)
            // λ = (A*256+B)/32768, range 0~<2
            // AFR = λ × 14.7, stored ×100: 1470 = 14.70:1
            if (dc >= 2 && s_cbs.on_parsed_afr && s_protocol_detect_idx < 0) {
                uint32_t raw = (d[0] << 8) | d[1];
                // λ = raw / 32768, AFR×100 = λ × 1470
                uint32_t afr_x100 = (raw * 1470UL) / 32768UL;
                if (afr_x100 >= 800 && afr_x100 <= 2200) {
                    s_cbs.on_parsed_afr(afr_x100);
                } else {
                    s_cbs.on_parsed_afr(0); // invalidate instead of keeping an old mixture
                }
            }
            break;
        case 0x5E: // Engine fuel rate: raw * 0.05 L/h = raw * 50 ml/h
            if (dc >= 2 && s_cbs.on_parsed_fuel_rate && s_protocol_detect_idx < 0) {
                uint32_t raw = (d[0] << 8) | d[1];
                s_cbs.on_parsed_fuel_rate(raw * 50UL);
            }
            break;
        case 0xA4: // Transmission actual gear: A=support, B=status, C,D=ratio x1000
            {
                if (dc >= 4) s_gear_unanswered = 0;
                const vehicle_profile_t *vp = vehicle_profile_get_active();
                if (dc >= 4 && vp && vp->obd_standard_gear_pid &&
                    s_cbs.on_parsed_standard_gear_ratio && s_protocol_detect_idx < 0) {
                    // A bit 1 advertises the ratio field. A reply can
                    // pass self-check while its ratio is unavailable.
                    uint16_t ratio_x1000 = (d[0] & 0x02u)
                        ? (uint16_t)((d[2] << 8) | d[3]) : 0;
                    s_cbs.on_parsed_standard_gear_ratio(ratio_x1000);
                }
            }
            break;
        case 0xA6: // Odometer: unsigned 32-bit big-endian, 0.1 km/count
            if (dc >= 4 && s_protocol_detect_idx < 0) {
                uint32_t raw = ((uint32_t)d[0] << 24) | ((uint32_t)d[1] << 16) |
                               ((uint32_t)d[2] << 8) | (uint32_t)d[3];
                // 0xFFFFFFFF is a common unavailable/sentinel payload. Zero is
                // valid for a new ECU and therefore must not be discarded.
                if (raw != UINT32_MAX) {
                    s_odometer_pid_support = 1;
                    obd_data_set_factory_odometer_x10_km(raw);
                }
            }
            break;
        default:
            break;
    }
}

static void gap_event_handler(esp_gap_ble_cb_event_t event, esp_ble_gap_cb_param_t *param) {
    racechrono_ble_diy_handle_gap_event(event, param);

    switch (event) {
    case ESP_GAP_BLE_SCAN_PARAM_SET_COMPLETE_EVT: {
        s_scan_params_ready = param->scan_param_cmpl.status == ESP_BT_STATUS_SUCCESS;
        if (!s_scan_params_ready) {
            ESP_LOGE(TAG, "OBD scan parameters failed: status=%d", param->scan_param_cmpl.status);
            break;
        }
        // Only auto-start scanning when a target MAC is actually bound. Stack-only inits
        // (no OBD device bound) must not scan: scanning duty-cycles the radio and degrades
        // the SkyGauge pairing advert on MASTER devices.
        if (s_target_bda_valid && !s_scan_only_mode && !s_connected && !s_ota_paused) {
            start_scan();
        }
        break;
    }
    case ESP_GAP_BLE_SCAN_RESULT_EVT: {
        esp_ble_gap_cb_param_t *pr = param;
        if (pr->scan_rst.search_evt == ESP_GAP_SEARCH_INQ_RES_EVT) {
            char dev_name[32] = {0};
            ble_adv_extract_name(pr->scan_rst.ble_adv, pr->scan_rst.adv_data_len,
                             pr->scan_rst.scan_rsp_len, dev_name, sizeof(dev_name));

            if (s_scan_only_mode) {
                // Scan mode: collect the device list
                if (dev_name[0] != '\0' && s_scan_count < BLE_SCAN_MAX_DEVICES) {
                    // Check if it already exists
                    bool exists = false;
                    for (int i = 0; i < s_scan_count; i++) {
                        if (strcmp(s_scan_list[i].name, dev_name) == 0) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) {
                        strncpy(s_scan_list[s_scan_count].name, dev_name, 31);
                        memcpy(s_scan_list[s_scan_count].addr, pr->scan_rst.bda, 6);
                        s_scan_list[s_scan_count].rssi = pr->scan_rst.rssi;
                        s_scan_count++;
                        ESP_LOGD(TAG, "Scan found [%d]: %s (RSSI %d)", s_scan_count, dev_name, pr->scan_rst.rssi);
                        if (s_scan_cb) s_scan_cb(&s_scan_list[s_scan_count - 1], s_scan_count);
                    }
                }
            } else {
                // Normal mode: connect after matching
                bool matched = match_device_target(pr, s_target_name, dev_name, sizeof(dev_name));
                ESP_LOGD(TAG, "Scan: name=%s rssi=%d target=%s match=%d",
                         dev_name[0] ? dev_name : "<no-name>", pr->scan_rst.rssi,
                         s_target_name, matched);
                if (matched) {
                    ESP_LOGI(TAG, "Found target %s (dev=%s), connecting...",
                             s_target_name, dev_name[0] ? dev_name : "<no-name>");
                    esp_ble_gap_stop_scanning();
                    esp_ble_gattc_open(s_gattc_if, pr->scan_rst.bda, pr->scan_rst.ble_addr_type, true);
                }
            }
        } else if (pr->scan_rst.search_evt == ESP_GAP_SEARCH_INQ_CMPL_EVT) {
            // Scan window expired without a connection: keep auto-reconnect alive.
            if (!s_scan_only_mode && s_target_bda_valid && !s_connected && !s_ota_paused) {
                start_scan();
            }
        }
        break;
    }
    case ESP_GAP_BLE_SCAN_START_COMPLETE_EVT:
        ESP_LOGI(TAG, "BLE scan started: status=%d", param->scan_start_cmpl.status);
        break;
    case ESP_GAP_BLE_SCAN_STOP_COMPLETE_EVT:
    default:
        break;
    }
}

// Locate a CAN ID's frame-header token in the multi-line accumulation buffer; only accept matches "at the line start".
// Must not strstr the whole buffer directly: if some frame's data-byte text happens to equal another monitored ID
// (e.g. oil-temp byte =0x40 while the profile also monitors 0x040), it false-matches inside the data segment and mislabels the frame.
static const char *find_can_id_token(const char *buf, uint16_t id) {
    char upper[8], lower[8];
    snprintf(upper, sizeof(upper), "%X ", id);
    snprintf(lower, sizeof(lower), "%x ", id);
    for (int pass = 0; pass < 2; pass++) {
        const char *needle = (pass == 0) ? upper : lower;
        const char *scan = buf;
        while ((scan = strstr(scan, needle)) != NULL) {
            if (scan == buf || scan[-1] == '\r' || scan[-1] == '\n') return scan;
            scan += 1; // coincidental match inside data bytes; skip it and keep looking for a real line start
        }
    }
    return NULL;
}

static void gattc_event_handler(esp_gattc_cb_event_t event, esp_gatt_if_t gattc_if, esp_ble_gattc_cb_param_t *param) {
    // Other GATT clients share this callback chain. Only consume our interface
    // (or stack-wide broadcasts); registration is routed by application ID.
    if (event != ESP_GATTC_REG_EVT &&
        gattc_if != ESP_GATT_IF_NONE && gattc_if != s_gattc_if) {
        return;
    }
    switch (event) {
    case ESP_GATTC_REG_EVT: {
        if (param->reg.app_id != 0) break;
        if (param->reg.status != ESP_GATT_OK) {
            ESP_LOGE(TAG, "OBD GATT registration failed: status=%d", param->reg.status);
            break;
        }
        s_gattc_if = gattc_if;
        ESP_LOGI(TAG, "OBD GATT client registered: if=%u", (unsigned)gattc_if);
        esp_ble_scan_params_t scan_params = {
            .scan_type              = BLE_SCAN_TYPE_ACTIVE,
            .own_addr_type          = BLE_ADDR_TYPE_PUBLIC,
            .scan_filter_policy     = BLE_SCAN_FILTER_ALLOW_ALL,
            .scan_interval          = 0x60,
            .scan_window            = 0x30,
            .scan_duplicate         = BLE_SCAN_DUPLICATE_DISABLE
        };
        esp_ble_gap_set_scan_params(&scan_params);
        break;
    }
    case ESP_GATTC_CONNECT_EVT: {
        /* Bluedroid broadcasts physical LE link events to every registered
         * GATTC application, including the inbound phone link handled by our
         * GATT server. Never let that link overwrite the ELM conn_id/BDA. */
        if (!s_target_bda_valid ||
            memcmp(param->connect.remote_bda, s_target_bda, sizeof(esp_bd_addr_t)) != 0) {
            ESP_LOGD(TAG, "Ignore non-ELM GATTC connect event: %02x:%02x:%02x:%02x:%02x:%02x",
                     param->connect.remote_bda[0], param->connect.remote_bda[1],
                     param->connect.remote_bda[2], param->connect.remote_bda[3],
                     param->connect.remote_bda[4], param->connect.remote_bda[5]);
            break;
        }
        reset_obd_signal();
        s_connected = true;
        s_obd_connected_us = esp_timer_get_time();
        s_first_rpm_logged = false;
        s_first_prompt_logged = false;
        s_conn_id = param->connect.conn_id;
        ESP_LOGI(TAG, "OBD BLE connected; discovering services");
        ESP_LOGI(TAG, "OBD DMA heap: free=%u largest=%u minimum=%u",
                 (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA),
                 (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA),
                 (unsigned)heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA));
        memcpy(s_peer_bda, param->connect.remote_bda, sizeof(esp_bd_addr_t));
        if (s_cbs.on_connected) s_cbs.on_connected();
        request_discovery();
        break;
    }
    case ESP_GATTC_OPEN_EVT: {
        if (param->open.status != ESP_GATT_OK) {
            ESP_LOGE(TAG, "Open failed status=%d", param->open.status);
            if (!s_ota_paused) start_scan();
        }
        break;
    }
    case ESP_GATTC_SEARCH_RES_EVT: {
        const esp_gatt_id_t *srvc_id = &param->search_res.srvc_id;
        uint16_t sh = param->search_res.start_handle;
        uint16_t eh = param->search_res.end_handle;
        if (srvc_id->uuid.len == ESP_UUID_LEN_16) {
            ESP_LOGD(TAG, "Service found: UUID=0x%04X handle=%04X~%04X",
                     srvc_id->uuid.uuid.uuid16, sh, eh);
            if (srvc_id->uuid.uuid.uuid16 == UUID16_OBD_SERVICE) {
                s_have_service = true;
                s_service_start = sh;
                s_service_end = eh;
                ESP_LOGD(TAG, "Target service FFF0 matched");
            } else if (srvc_id->uuid.uuid.uuid16 == UUID16_OBD_SERVICE_18F0) {
                s_have_18f0 = true;
                s_18f0_start = sh;
                s_18f0_end = eh;
                ESP_LOGD(TAG, "Target service 18F0 matched (IOS-Vlink OBD)");
            } else if (srvc_id->uuid.uuid.uuid16 == UUID16_OBD_SERVICE_FF12) {
                s_have_ff12 = true;
                s_ff12_start = sh;
                s_ff12_end = eh;
                ESP_LOGD(TAG, "Target service FF12 matched");
            }
        } else {
            ESP_LOGD(TAG, "Service found: UUID(long) handle=%04X~%04X", sh, eh);
        }
        // Record the max handle range, used for the full-range fallback search
        if (eh > s_all_attr_end || s_all_attr_end == 0xFFFF) s_all_attr_end = eh;
        break;
    }
    case ESP_GATTC_SEARCH_CMPL_EVT: {
        ESP_LOGI(TAG, "OBD services discovered: status=%d connected_ms=%lld",
                 param->search_cmpl.status,
                 (long long)((esp_timer_get_time() - s_obd_connected_us) / 1000));
        ESP_LOGD(TAG, "Service discovery complete. have_FFF0=%d have_18F0=%d have_FF12=%d",
                 s_have_service, s_have_18f0, s_have_ff12);

        // Preference order: 0xFFF0 > 0x18F0 (IOS-Vlink) > 0xFF12 > full-range fallback
        if (!s_have_service) {
            if (s_have_18f0) {
                s_service_start = s_18f0_start;
                s_service_end   = s_18f0_end;
                ESP_LOGD(TAG, "Using 18F0 service range 0x%04X~0x%04X", s_service_start, s_service_end);
            } else if (s_have_ff12) {
                s_service_start = s_ff12_start;
                s_service_end   = s_ff12_end;
                ESP_LOGD(TAG, "Using FF12 service range 0x%04X~0x%04X", s_service_start, s_service_end);
            } else {
                s_service_start = 0x0001;
                s_service_end = (s_all_attr_end > 0x0001) ? s_all_attr_end : 0xFFFF;
                ESP_LOGW(TAG, "FFF0/18F0/FF12 not found, using full range 0x0001~0x%04X", s_service_end);
            }
        }

        // Enumerate all characteristics and select by property (WRITE/NOTIFY)
        uint16_t char_count = 0;
        esp_err_t ret = esp_ble_gattc_get_attr_count(gattc_if, s_conn_id,
            ESP_GATT_DB_CHARACTERISTIC, s_service_start, s_service_end, 0, &char_count);
        ESP_LOGD(TAG, "get_attr_count ret=%d, char_count=%d", ret, char_count);

        if (ret != ESP_OK || char_count == 0) {
            ESP_LOGE(TAG, "No characteristics found in range! Cannot communicate.");
            break;
        }

        // Allocate the characteristic array
        uint16_t alloc_count = char_count;
        esp_gattc_char_elem_t *chars = (esp_gattc_char_elem_t *)malloc(alloc_count * sizeof(esp_gattc_char_elem_t));
        if (!chars) { ESP_LOGE(TAG, "malloc failed"); break; }

        ret = esp_ble_gattc_get_all_char(gattc_if, s_conn_id,
            s_service_start, s_service_end, chars, &alloc_count, 0);
        if (ret != ESP_OK) {
            ESP_LOGE(TAG, "get_all_char failed: %d", ret);
            free(chars); break;
        }

        // Print all characteristics and auto-select the write/notify handles
        ESP_LOGD(TAG, "=== All characteristics (%d) ===", alloc_count);
        for (int i = 0; i < alloc_count; i++) {
            esp_gattc_char_elem_t *c = &chars[i];
            if (c->uuid.len == ESP_UUID_LEN_16) {
                ESP_LOGD(TAG, "  [%d] UUID=0x%04X handle=0x%04X prop=0x%02X",
                         i, c->uuid.uuid.uuid16, c->char_handle, c->properties);
            } else if (c->uuid.len == ESP_UUID_LEN_128) {
                ESP_LOGD(TAG, "  [%d] UUID128=%02X%02X...%02X%02X handle=0x%04X prop=0x%02X",
                         i, c->uuid.uuid.uuid128[15], c->uuid.uuid.uuid128[14],
                            c->uuid.uuid.uuid128[1],  c->uuid.uuid.uuid128[0],
                            c->char_handle, c->properties);
            }
            // Pick the first characteristic with the WRITE property as the write handle
            if (s_char_write_handle == 0 &&
                (c->properties & (ESP_GATT_CHAR_PROP_BIT_WRITE | ESP_GATT_CHAR_PROP_BIT_WRITE_NR))) {
                s_char_write_handle = c->char_handle;
                // Prefer WRITE_NR (write without response) to avoid status=3 (WRITE_NOT_PERMIT)
                s_write_type = (c->properties & ESP_GATT_CHAR_PROP_BIT_WRITE_NR)
                               ? ESP_GATT_WRITE_TYPE_NO_RSP
                               : ESP_GATT_WRITE_TYPE_RSP;
                ESP_LOGD(TAG, "  >> Selected as WRITE handle: 0x%04X (write_type=%s)",
                         s_char_write_handle,
                         s_write_type == ESP_GATT_WRITE_TYPE_NO_RSP ? "NO_RSP" : "RSP");
            }
            // Pick the first characteristic with the NOTIFY property as the notify handle
            if (s_char_notify_handle == 0 &&
                (c->properties & ESP_GATT_CHAR_PROP_BIT_NOTIFY)) {
                s_char_notify_handle = c->char_handle;
                ESP_LOGD(TAG, "  >> Selected as NOTIFY handle: 0x%04X", s_char_notify_handle);
            }
        }
        free(chars);

        if (s_char_write_handle == 0) {
            ESP_LOGE(TAG, "No WRITE characteristic found! Cannot send commands.");
            break;
        }
        // If there's no dedicated NOTIFY characteristic, reuse the write handle
        if (s_char_notify_handle == 0) {
            s_char_notify_handle = s_char_write_handle;
            ESP_LOGD(TAG, "No NOTIFY char found, using WRITE handle 0x%04X for notify", s_char_notify_handle);
        }

        // Register for notifications
        int sret = esp_ble_gattc_register_for_notify(gattc_if, s_peer_bda, s_char_notify_handle);
        ESP_LOGD(TAG, "register_for_notify handle=0x%04X ret=%d", s_char_notify_handle, sret);

        // Find the CCCD
        esp_gattc_descr_elem_t descr_elems[2];
        uint16_t count = 2;
        esp_bt_uuid_t cccd_uuid = { .len = ESP_UUID_LEN_16, .uuid = { .uuid16 = UUID16_CCCD } };
        ret = esp_ble_gattc_get_descr_by_char_handle(gattc_if, s_conn_id,
            s_char_notify_handle, cccd_uuid, descr_elems, &count);
        if (ret == ESP_OK && count > 0) {
            s_cccd_handle = descr_elems[0].handle;
            ESP_LOGD(TAG, "Found CCCD, handle: 0x%04X", s_cccd_handle);
        } else {
            ESP_LOGW(TAG, "CCCD not found (ret=%d cnt=%d)", ret, count);
        }
        enable_notify_if_ready();
        break;
    }
    case ESP_GATTC_WRITE_DESCR_EVT: {
        if (!s_connected || param->write.conn_id != s_conn_id ||
            !s_cccd_handle || param->write.handle != s_cccd_handle) break;
        if (param->write.status == ESP_GATT_OK) {
            ESP_LOGI(TAG, "OBD notifications enabled: connected_ms=%lld",
                     (long long)((esp_timer_get_time() - s_obd_connected_us) / 1000));
            s_notify_ready = true;
            if (s_poll_task_handle) xTaskNotifyGive(s_poll_task_handle);
        } else {
            ESP_LOGW(TAG, "Enable notify failed status=%d", param->write.status);
        }
        break;
    }
    case ESP_GATTC_NOTIFY_EVT: {
        if (!s_first_prompt_logged && memchr(param->notify.value, '>', param->notify.value_len)) {
            s_first_prompt_logged = true;
            ESP_LOGI(TAG, "OBD first ELM prompt: connected_ms=%lld",
                     (long long)((esp_timer_get_time() - s_obd_connected_us) / 1000));
        }
        // Capture before a legacy ZD8 wake-up can start the next request.
        const bool guarded = zc6_response_guarded();
        perf_emit(PERF_RX, 0, perf_now(), 0);
        /* Timestamp the prompt before the existing callback can wake polling.
         * Do not move its wake-up or make sampling wait for telemetry. */
        if (memchr(param->notify.value, '>', param->notify.value_len))
            perf_emit(PERF_PROMPT, 0, perf_now(), 0);
        if (s_cbs.on_raw_notify) s_cbs.on_raw_notify(param->notify.value, param->notify.value_len);
        const uint8_t *v = param->notify.value;
        int n = param->notify.value_len;

        // CAN continuous monitor mode: feed byte-wise, parse line-wise, bypass the accumulation buffer
        if (s_zc6_can_monitor_active) {
            zc6_can_monitor_feed(v, (size_t)n);
            if (memchr(v, '>', (size_t)n)) finish_elm_response(guarded);
            break;
        }

        // ---- Accumulate multi-packet data until '>' (the ELM327 prompt) is received ----
        // A timed-out fragment is discarded through the next prompt.
        if (s_accum_len > 0) {
            int64_t now_us = esp_timer_get_time();
            if ((now_us - s_accum_start_us) > 10000000) {
                if (guarded) {
                    s_accum_discard = true;
                } else {
                    s_accum_len = 0;
                    s_accum_buf[0] = '\0';
                    s_elm_ready = true; // released ZD8 accumulation timeout behavior
                }
            }
        }
        if (s_accum_len == 0) {
            s_accum_start_us = esp_timer_get_time();
        }
        size_t space_left = ACCUM_BUF_SIZE - 1 - s_accum_len;
        size_t copy_n = ((size_t)n < space_left) ? (size_t)n : space_left;
        memcpy(s_accum_buf + s_accum_len, v, copy_n);
        s_accum_len += copy_n;
        if (guarded && copy_n < (size_t)n) s_accum_discard = true;
        s_accum_buf[s_accum_len] = '\0';

        // Keep waiting if '>' hasn't arrived
        if (guarded ? memchr(v, '>', (size_t)n) == NULL
                    : memchr(s_accum_buf, '>', s_accum_len) == NULL) break;

        if (guarded && (s_accum_discard || s_elm_profile != vehicle_profile_get_active() ||
            (!s_accept_obd_responses && s_protocol_detect_idx < 0))) {
            perf_emit(PERF_CANCEL, PERF_DISCARD, perf_now(), 0);
            s_expect_mode21 = false;
            finish_elm_response(guarded);
            break;
        }
        uint32_t parse_start = perf_now();
        do {

        char *buf = s_accum_buf;
        if (__atomic_load_n(&s_tpms_inflight, __ATOMIC_ACQUIRE)) {
            tpms_receive(buf);
            break;
        }
        if (s_group_count) {
            obd_group_value_t values[6];
            unsigned received = group_decode(buf, s_group_pids, s_group_count, values);
            unsigned core = 0;
            for (unsigned i = 0; i < received; ++i) {
                const obd_group_value_t *v = &values[i];
                uint32_t data[2] = {v->data[0], v->size == 2 ? v->data[1] : 0};
                dispatch_mode01(v->pid, data, v->size);
                if (v->pid == 0x0C || v->pid == 0x0D || v->pid == 0x10) ++core;
            }
            unsigned group = s_group_pids[3] == 0x44;
            if (core == 3 && received > 3) s_group_failures[group] = 0;
            else if (s_group_failures[group] < 2) ++s_group_failures[group];
            if (received) mark_obd_data_valid();
            break;
        }

        char *p41 = strstr(buf, "41 ");
        char *p62 = strstr(buf, "62 ");
        // ---- CAN broadcast frame parsing: data-driven ----
        const vehicle_profile_t *vp_can = vehicle_profile_get_active();
        const vehicle_override_t *ov_can = vehicle_profile_get_override();
        bool has_can_rules = ov_can && ov_can->can_rules && ov_can->can_rule_count > 0;
        // Compat with the legacy can_broadcast_mode flag
        bool ft86_can_mode = (vp_can && vp_can->can_broadcast_mode) || has_can_rules;

        // Collect all unique CAN IDs from the override and search for them in buf
        if (ft86_can_mode) {
            uint16_t seen_ids[8] = {0};
            uint8_t seen_count = 0;
            // Decide which rule table to scan: override first, otherwise the legacy hardcoded one
            const can_rule_t *rules = has_can_rules ? ov_can->can_rules : NULL;
            uint8_t rule_count = has_can_rules ? ov_can->can_rule_count : 0;

            // If there are no override rules but can_broadcast_mode=true, use the legacy inline parsing (compat)
            if (!has_can_rules) {
                // Legacy ZC/N6 hardcoded parsing (kept for compatibility)
                char *p140 = strstr(buf, "140 ");
                if (p140) {
                    unsigned id=0,b0,b1,b2,b3,b4,b5,b6,b7;
                    int vals = sscanf(p140, "%x %x %x %x %x %x %x %x %x", &id,&b0,&b1,&b2,&b3,&b4,&b5,&b6,&b7);
                    if (vals >= 9 && id == 0x140) {
                        uint16_t can_rpm = (uint16_t)(b2 | ((b3 & 0x3F) << 8));
                        if (s_cbs.on_parsed_rpm) s_cbs.on_parsed_rpm(can_rpm);
                        uint8_t tps_pct = (uint8_t)((uint32_t)b6 * 100 / 255);
                        if (s_cbs.on_parsed_throttle_position) s_cbs.on_parsed_throttle_position(tps_pct);
                    }
                }
                char *p360 = strstr(buf, "360 ");
                if (p360) {
                    unsigned id=0,b0,b1,b2,b3,b4,b5,b6,b7;
                    int vals = sscanf(p360, "%x %x %x %x %x %x %x %x %x", &id,&b0,&b1,&b2,&b3,&b4,&b5,&b6,&b7);
                    if (vals >= 9 && id == 0x360) {
                        int32_t oil_c = (int32_t)b2 - 40;
                        int32_t clt_c = (int32_t)b3 - 40;
                        if (oil_c >= -40 && oil_c <= 215 && s_cbs.on_parsed_oil_temp)
                            s_cbs.on_parsed_oil_temp((uint32_t)oil_c);
                        if (clt_c >= -40 && clt_c <= 215 && s_cbs.on_parsed_coolant_temp)
                            s_cbs.on_parsed_coolant_temp((uint32_t)clt_c);
                    }
                }
                char *p0d1 = strstr(buf, "0D1 ");
                if (p0d1) {
                    unsigned id=0,b0,b1,b2,b3;
                    int vals = sscanf(p0d1, "%x %x %x %x %x", &id,&b0,&b1,&b2,&b3);
                    if (vals >= 4 && id == 0x0D1) {
                        uint8_t speed_kmh = (uint8_t)(((b0 | (b1 << 8)) * 157 + 5000) / 10000);
                        if (s_cbs.on_parsed_speed_kmh) s_cbs.on_parsed_speed_kmh(speed_kmh);
                    }
                }
                mark_obd_data_valid();
                goto can_parse_done;
            }

            // ---- Generic CAN rule parsing ----
            // Collect unique CAN IDs
            for (uint8_t i = 0; i < rule_count; i++) {
                bool found = false;
                for (uint8_t j = 0; j < seen_count; j++) {
                    if (seen_ids[j] == rules[i].can_id) { found = true; break; }
                }
                if (!found && seen_count < 8) seen_ids[seen_count++] = rules[i].can_id;
            }
            // For each unique CAN ID, find and parse it in buf (line-start matches only, to avoid coincidental hits inside data bytes)
            for (uint8_t si = 0; si < seen_count; si++) {
                const char *p = find_can_id_token(buf, seen_ids[si]);
                if (!p) continue;
                // Parse the hex bytes
                uint8_t data[8] = {0};
                uint32_t parsed_id = 0;
                int vals = sscanf(p, "%x %hhx %hhx %hhx %hhx %hhx %hhx %hhx %hhx",
                                  &parsed_id, &data[0],&data[1],&data[2],&data[3],
                                  &data[4],&data[5],&data[6],&data[7]);
                if (vals < 2 || parsed_id != seen_ids[si]) continue;

                // Apply the rules
                float channels[CH_COUNT];
                for (int c = 0; c < CH_COUNT; c++) channels[c] = -32768.0f;
                can_apply_rules(rules, rule_count, seen_ids[si], data, channels);

                // Write into obd_data_cache
                if (channels[CH_RPM] >= 0 && s_cbs.on_parsed_rpm)
                    s_cbs.on_parsed_rpm((uint16_t)channels[CH_RPM]);
                if (channels[CH_SPEED] >= 0 && s_cbs.on_parsed_speed_kmh)
                    s_cbs.on_parsed_speed_kmh((uint8_t)channels[CH_SPEED]);
                if (channels[CH_OIL_TEMP] > -40 && channels[CH_OIL_TEMP] <= 215 && s_cbs.on_parsed_oil_temp)
                    s_cbs.on_parsed_oil_temp((uint32_t)(int16_t)channels[CH_OIL_TEMP]);
                if (channels[CH_COOLANT] > -40 && channels[CH_COOLANT] <= 215 && s_cbs.on_parsed_coolant_temp)
                    s_cbs.on_parsed_coolant_temp((uint32_t)(int16_t)channels[CH_COOLANT]);
                if (channels[CH_TPS] >= 0 && s_cbs.on_parsed_throttle_position)
                    s_cbs.on_parsed_throttle_position((uint32_t)channels[CH_TPS]);
                if (channels[CH_GEAR] > 0 && channels[CH_GEAR] < 127 && s_cbs.on_parsed_gear)
                    s_cbs.on_parsed_gear((int8_t)channels[CH_GEAR]);
                if (channels[CH_LOAD] >= 0 && s_cbs.on_parsed_load_pct)
                    s_cbs.on_parsed_load_pct((int16_t)channels[CH_LOAD]);

                mark_obd_data_valid();
            }
            can_parse_done: ;
        }
        // Any valid data frame header received → refresh the "valid data" timestamp and set the flag
        if (guarded ? (!s_expect_mode21 && (p41 || p62))
                    : (p41 || p62 || strstr(buf, "61 01"))) mark_obd_data_valid();

        if (s_expect_mode21) {
            s_expect_mode21 = false;
            int16_t oil_c;
            if (zc6_pid_parse_oil_temp(buf, &oil_c)) {
                obd_poll_health_toyota_oil_received();
                record_oil_temp_success(OIL_TEMP_MODE_TOYOTA_21_01);
                mark_obd_data_valid();
                if (s_cbs.on_parsed_oil_temp) s_cbs.on_parsed_oil_temp((uint32_t)(int32_t)oil_c);
            } else {
                record_oil_temp_failure(OIL_TEMP_MODE_TOYOTA_21_01);
            }
        } else if (p41 != NULL && !s_expect_mode21) {
            uint32_t d[6] = {0};
            uint32_t mode = 0, pid = 0;
            int values = sscanf(p41, "%x %x %x %x %x %x %x %x",
                &mode, &pid, &d[0], &d[1], &d[2], &d[3], &d[4], &d[5]);
            if (values >= 3 && mode == 0x41) {
                int dc = values - 2;

                // During protocol detection, only handle RPM (0x0C)
                if (s_protocol_detect_idx >= 0 && pid != 0x0C) {
                    break;  // skip non-target PIDs
                }

                dispatch_mode01(pid, d, dc);
            }
        } else if (p62 != NULL) {
            // Mode 22 response: "62 HH LL D0 D1 ..."  (d0=A, d1=B)
            uint32_t mode22 = 0, ph = 0, pl = 0, d0 = 0, d1 = 0;
            int values = sscanf(p62, "%x %x %x %x %x", &mode22, &ph, &pl, &d0, &d1);
            if (values >= 4 && mode22 == 0x62 && s_cbs.on_parsed_oil_temp) {
                uint32_t pid16 = (ph << 8) | pl;

                // ---- Engine oil pressure (Mode 22 DID, per-profile: 4436=B58, 586F=N55; absolute hPa, 16-bit) ----
                {
                    const vehicle_profile_t *vp = vehicle_profile_get_active();
                    if (vp && vp->obd_oil_pressure_did != 0 && pid16 == vp->obd_oil_pressure_did) {
                        if (values >= 5 && s_cbs.on_parsed_oil_pressure) {
                            uint32_t hpa = (d0 << 8) | d1;
                            s_cbs.on_parsed_oil_pressure(hpa);
                        }
                        goto oil_temp_done;
                    }
                }

                // ---- Transmission gear (Mode 22 DID, per-profile: D031=BMW ZF 8HP; single byte 0=N,1..8=forward) ----
                {
                    const vehicle_profile_t *vp = vehicle_profile_get_active();
                    if (vp && vp->obd_gear_did != 0 && pid16 == vp->obd_gear_did) {
                        if (values >= 4 && s_cbs.on_parsed_obd_gear) {
                            s_cbs.on_parsed_obd_gear((uint8_t)d0);
                        }
                        goto oil_temp_done;
                    }
                }

                // ---- Data-driven override parsing ----
                if (s_oil_use_override) {
                    const oil_formula_t *oil_f = (s_oil_override_idx == 0) ? s_oil_formula_pri : s_oil_formula_sec;
                    if (oil_f && oil_f->type == OIL_UDS_22) {
                        uint32_t expect_pid = (oil_f->pid[0] << 8) | oil_f->pid[1];
                        if (pid16 == expect_pid) {
                            uint32_t resp_data[4] = {d0, d1, 0, 0};
                            int16_t temp = oil_formula_parse_resp(oil_f, resp_data, (uint8_t)(values - 3));
                            if (temp != -32768) {
                                s_oil_override_fail = 0;
                                record_oil_temp_success(s_oil_mode_priority[0]);
                                s_cbs.on_parsed_oil_temp((uint32_t)temp);
                            } else {
                                s_oil_override_fail++;
                                record_oil_temp_failure(s_oil_mode_priority[0]);
                                if (s_oil_override_fail >= OIL_OVERRIDE_FAIL_MAX && s_oil_formula_sec) {
                                    s_oil_override_idx = 1;
                                    s_oil_override_fail = 0;
                                    ESP_LOGW(TAG, "[Override] primary failed %d times, switch to secondary", OIL_OVERRIDE_FAIL_MAX);
                                }
                            }
                            goto oil_temp_done;
                        }
                    }
                }

                // ---- Legacy PID switch/case (when there's no override or the PID doesn't match) ----
                if (pid16 == 0x1310) {
                    // Mazda Skyactiv oil temp PID 1310: (A*256+B)/100 - 40 (°C), requires 2 data bytes
                    if (values >= 5) {
                        int32_t mazda_oil = (int32_t)(((d0 * 256) + d1) / 100) - 40;
                        if (mazda_oil >= -40 && mazda_oil <= 215) {
                            record_oil_temp_success(OIL_TEMP_MODE_MAZDA_22_1310);
                            s_cbs.on_parsed_oil_temp((uint32_t)mazda_oil);
                        } else {
                            record_oil_temp_failure(OIL_TEMP_MODE_MAZDA_22_1310);
                        }
                    } else {
                        record_oil_temp_failure(OIL_TEMP_MODE_MAZDA_22_1310);
                    }
                } else if (pid16 == 0x111F) {
                    // PID 111F: °C = A - 50 (both Mazda Skyactiv and BMW use this formula)
                    // Decide which mode's stats to record based on the current strategy
                    bool is_bmw_111f = (s_oil_mode_priority[0] == OIL_TEMP_MODE_BMW_22_111F ||
                                        s_oil_mode_priority[1] == OIL_TEMP_MODE_BMW_22_111F ||
                                        s_oil_mode_priority[2] == OIL_TEMP_MODE_BMW_22_111F ||
                                        s_oil_mode_priority[3] == OIL_TEMP_MODE_BMW_22_111F);
                    oil_temp_query_mode_t mode_111f = is_bmw_111f ? OIL_TEMP_MODE_BMW_22_111F
                                                                  : OIL_TEMP_MODE_MAZDA_22_111F;
                    int32_t oil_111f = (int32_t)d0 - 50;
                    if (oil_111f >= -40 && oil_111f <= 215) {
                        record_oil_temp_success(mode_111f);
                        s_cbs.on_parsed_oil_temp((uint32_t)oil_111f);
                    } else {
                        record_oil_temp_failure(mode_111f);
                    }
                } else if (pid16 == 0x5822) {
                    // MINI/BMW oil temp PID 5822: °C = A - 60 (°F = A*9/5 - 76)
                    int32_t mini_oil = (int32_t)d0 - 60;
                    if (mini_oil >= -40 && mini_oil <= 215) {
                        record_oil_temp_success(OIL_TEMP_MODE_MINI_22_5822);
                        s_cbs.on_parsed_oil_temp((uint32_t)mini_oil);
                    } else {
                        record_oil_temp_failure(OIL_TEMP_MODE_MINI_22_5822);
                    }
                } else if (pid16 == 0x4402) {
                    if (s_oil_mode_priority[0] == OIL_TEMP_MODE_BMW_G_22_4402 ||
                        s_oil_mode_priority[1] == OIL_TEMP_MODE_BMW_G_22_4402 ||
                        s_oil_mode_priority[2] == OIL_TEMP_MODE_BMW_G_22_4402) {
                        // BMW G-series oil temp PID 4402: °C = (A*256+B)*191.25/255-48 (two bytes)
                        if (values >= 5) {
                            int32_t raw = (int32_t)d0 * 256 + (int32_t)d1;
                            int32_t bmw_g_oil = (int32_t)(raw * 191.25f / 255.0f - 48.0f);
                            if (bmw_g_oil >= -48 && bmw_g_oil <= 143) {
                                record_oil_temp_success(OIL_TEMP_MODE_BMW_G_22_4402);
                                s_cbs.on_parsed_oil_temp((uint32_t)bmw_g_oil);
                            } else {
                                record_oil_temp_failure(OIL_TEMP_MODE_BMW_G_22_4402);
                            }
                        } else {
                            record_oil_temp_failure(OIL_TEMP_MODE_BMW_G_22_4402);
                        }
                    } else {
                        // BMW F-series oil temp PID 4402: °C = B - 64 (second data byte d1 of the response)
                        if (values >= 5) {
                            int32_t bmw_oil = (int32_t)d1 - 64;
                            if (bmw_oil >= -40 && bmw_oil <= 215) {
                                record_oil_temp_success(OIL_TEMP_MODE_BMW_22_4402);
                                s_cbs.on_parsed_oil_temp((uint32_t)bmw_oil);
                            } else {
                                record_oil_temp_failure(OIL_TEMP_MODE_BMW_22_4402);
                            }
                        } else {
                            record_oil_temp_failure(OIL_TEMP_MODE_BMW_22_4402);
                        }
                    }
                } else if (pid16 == 0xD002) {
                    // BMW G-series oil-pan oil temp PID D002: °C = (A*256+B)*191.25/255-48 (two bytes)
                    if (values >= 5) {
                        int32_t raw = (int32_t)d0 * 256 + (int32_t)d1;
                        int32_t bmw_g_oil = (int32_t)(raw * 191.25f / 255.0f - 48.0f);
                        if (bmw_g_oil >= -48 && bmw_g_oil <= 143) {
                            record_oil_temp_success(OIL_TEMP_MODE_BMW_22_D002);
                            s_cbs.on_parsed_oil_temp((uint32_t)bmw_g_oil);
                        } else {
                            record_oil_temp_failure(OIL_TEMP_MODE_BMW_22_D002);
                        }
                    } else {
                        record_oil_temp_failure(OIL_TEMP_MODE_BMW_22_D002);
                    }
                } else if (pid16 == 0x03F3) {
                    // BMW G-series oil temp PID 03F3: °C = A - 40 (Header 7E0 physical addressing)
                    int32_t bmw_g_oil = (int32_t)d0 - 40;
                    if (bmw_g_oil >= -40 && bmw_g_oil <= 215) {
                        record_oil_temp_success(OIL_TEMP_MODE_BMW_22_03F3);
                        s_cbs.on_parsed_oil_temp((uint32_t)bmw_g_oil);
                    } else {
                        record_oil_temp_failure(OIL_TEMP_MODE_BMW_22_03F3);
                    }
                } else if (pid16 == 0x1017 || pid16 == 0x0011 || pid16 == 0x1C00) {
                    record_oil_temp_success(OIL_TEMP_MODE_UDS_22_10_17);
                    s_cbs.on_parsed_oil_temp((uint32_t)((int32_t)d0 - 40));
                } else {
                    record_oil_temp_failure(OIL_TEMP_MODE_UDS_22_10_17);
                }
            }
            oil_temp_done: ;
        }

        } while (false);
        // Parsing and context updates complete before another command can start.
        perf_emit(PERF_PARSE, 0, parse_start, perf_now() - parse_start);
        finish_elm_response(guarded);
        break;
    }
    case ESP_GATTC_WRITE_CHAR_EVT: {
        if (param->write.status != ESP_GATT_OK) {
            perf_emit(PERF_CANCEL, PERF_SEND_FAIL, perf_now(), 0);
            ESP_LOGW(TAG, "Write failed status=%d", param->write.status);
            s_elm_ready = true; // release on write failure too, to prevent the poll task from getting stuck forever
        }
        break;
    }
    case ESP_GATTC_DISCONNECT_EVT: {
        /* A phone disconnect is also delivered to GATTC callbacks. Only the
         * bound ELM peer is allowed to tear down OBD state or restart scans. */
        if (!s_connected || param->disconnect.conn_id != s_conn_id ||
            memcmp(param->disconnect.remote_bda, s_peer_bda, sizeof(esp_bd_addr_t)) != 0) {
            ESP_LOGD(TAG, "Ignore non-ELM GATTC disconnect event: conn=%u",
                     (unsigned)param->disconnect.conn_id);
            break;
        }
        s_connected = false;
        reset_obd_signal();
        portENTER_CRITICAL(&s_signal_mux);
        s_tpms_suspended = false;
        s_tpms_cache = (tpms_cache_t){0};
        portEXIT_CRITICAL(&s_signal_mux);
        perf_emit(PERF_CANCEL, PERF_DISCONNECT, perf_now(), 0);
        s_accept_obd_responses = false;
        s_zc6_request = false;
        s_profile_transition = false;
        s_accum_discard = false;
        s_notify_ready = false;   // disconnect → notifications invalid; must re-subscribe + re-init after reconnect
        s_elm_ready = true;       // release any blocking send wait immediately (no '>' will ever arrive)
        if (s_poll_task_handle) xTaskNotify(s_poll_task_handle, 0, eNoAction); // wake the poll task so it sees the disconnect without waiting up to 3s
        s_conn_id = 0xFFFF;
        s_have_service = false;
        s_service_start = 0x0001;
        s_service_end = 0xFFFF;
        s_all_attr_end = 0xFFFF;
        s_have_18f0 = false;
        s_18f0_start = s_18f0_end = 0;
        s_have_ff12 = false;
        s_ff12_start = s_ff12_end = 0;
        s_write_type = ESP_GATT_WRITE_TYPE_RSP; // reset the write type after disconnect
        s_expect_mode21 = false;
        s_char_write_handle = s_char_notify_handle = s_cccd_handle = 0;
        s_accum_len = 0; s_accum_buf[0] = '\0'; // clear the response accumulation buffer
        s_zc6_can_monitor_active = false;        // reset the CAN continuous monitor
        s_zc6_can_monitor_len = 0;
        obd_data_reset_temp_cache();
        s_zc_can_obd_phase = false;
        s_zc_can_obd_round_started = false;
        s_zc6_can_temp_probe_last_us = 0;
        s_got_valid_data = false;                // prevent the stale pre-disconnect flag from being mis-consumed after reconnect
        s_protocol_detect_idx = -1;  // clear protocol detection state
        s_protocol_detect_got_response = false;
        s_protocol_detect_rpm = -1;
        s_oil_query_mode = 0;  // reset the oil-temp query counter
        if (s_cbs.on_disconnected) s_cbs.on_disconnected();
        // Resume scanning after disconnect only when there is something to scan for:
        //  - Scan mode: keep listing devices
        //  - Normal mode with a bound MAC: auto-reconnect to the target (auto-recovers after
        //    a drop / self-heal forced disconnect, no manual reconnect needed)
        // Stack-only inits (no bound target) stay off the radio so advertising isn't duty-cycled.
        // During WiFi OTA (s_ota_paused) stay off the radio entirely — the ELM327 link is
        // dropped on purpose so the SoftAP gets the whole radio for the upload.
        if ((s_target_bda_valid || s_scan_only_mode) && !s_ota_paused) {
            start_scan();
        }
        break;
    }
    default:
        break;
    }
}


static bool ensure_poll_task_started(void)
{
    unsigned state = __atomic_load_n(&s_poll_task_state, __ATOMIC_ACQUIRE);
    if (state == OBD_POLL_STARTED) return true;
    if (state == OBD_POLL_STARTING) return false;
    if (!__atomic_compare_exchange_n(&s_poll_task_state, &state, OBD_POLL_STARTING,
                                     false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) return false;
    if (xTaskCreate(obd_poll_task, "obd_poll", 4096, NULL, 4, NULL) != pdPASS) {
        __atomic_store_n(&s_poll_task_state, OBD_POLL_FAILED, __ATOMIC_RELEASE);
        ESP_LOGE(TAG, "OBD poll task allocation failed; connection not started (retry allowed)");
        return false;
    }
    __atomic_store_n(&s_poll_task_state, OBD_POLL_STARTED, __ATOMIC_RELEASE);
    return true;
}

bool elm327_ble_poll_task_start_failed(void)
{
    return __atomic_load_n(&s_poll_task_state, __ATOMIC_ACQUIRE) == OBD_POLL_FAILED;
}

void elm327_ble_start_default(const char *target_name, const uint8_t mac[6]) {
    if (!ensure_poll_task_started()) return;

    const elm327_ble_callbacks_t cbs = {
        .on_connected = default_on_connected,
        .on_disconnected = default_on_disconnected,
        .on_raw_notify = default_on_raw_notify,
        .on_parsed_rpm = default_on_parsed_rpm,
        .on_parsed_speed_kmh = default_on_parsed_speed,
        .on_parsed_coolant_temp = default_on_parsed_coolant_temp,
        .on_parsed_intake_temp = default_on_parsed_intake_temp,
        .on_parsed_oil_temp = default_on_parsed_oil_temp,
        .on_parsed_load_pct = default_on_parsed_load_pct,
        .on_parsed_control_module_voltage = default_on_parsed_control_module_voltage,
        .on_parsed_throttle_position = default_on_parsed_throttle_position,
        .on_parsed_gear = default_on_parsed_gear,
        .on_parsed_manifold_pressure = default_on_parsed_manifold_pressure,
        .on_parsed_afr = default_on_parsed_afr,
        .on_parsed_maf = default_on_parsed_maf,
        .on_parsed_fuel_rate = default_on_parsed_fuel_rate,
        .on_parsed_fuel_status = default_on_parsed_fuel_status,
        .on_parsed_oil_pressure = default_on_parsed_oil_pressure,
        .on_parsed_obd_gear = default_on_parsed_obd_gear,
        .on_parsed_standard_gear_ratio = default_on_parsed_standard_gear_ratio,
    };
    s_scan_only_mode = false;
    bool mac_set = mac && (mac[0]|mac[1]|mac[2]|mac[3]|mac[4]|mac[5]) != 0;
    if (mac_set) {
        memcpy(s_target_bda, mac, sizeof(esp_bd_addr_t));
        s_target_bda_valid = true;
    } else {
        s_target_bda_valid = false;
    }
    elm327_ble_init_and_start(target_name, &cbs);
}

// ---- Scan-mode implementation ----

static void ble_ensure_init(void) {
    if (s_ble_inited) return;
    // Init the BLE stack (no target name; init only)
    elm327_ble_init_and_start(NULL, NULL);
}

// For callers that only need peripheral BLE advertising (RaceChrono DIY / SkyGauge pairing) without connecting an OBD device right now:
// idempotently bring up the controller + Bluedroid + GAP/GATTC callbacks, without starting any ELM327 scan/connect.
void elm327_ble_ensure_stack_init(void) {
    ble_ensure_init();
}

void elm327_ble_scan_only_start(int duration_s, ble_scan_found_cb_t cb) {
    ble_ensure_init();
    s_scan_only_mode = true;
    s_scan_cb = cb;
    s_scan_count = 0;
    memset(s_scan_list, 0, sizeof(s_scan_list));
    ESP_LOGD(TAG, "Starting scan-only mode (%ds)...", duration_s);
    esp_ble_gap_start_scanning(duration_s);
}

void elm327_ble_scan_only_stop(void) {
    esp_ble_gap_stop_scanning();
    s_scan_only_mode = false;
    ESP_LOGD(TAG, "Scan-only stopped. Found %d devices.", s_scan_count);
}

void elm327_ble_connect_by_addr(const uint8_t mac[6], const char *name) {
    if (!mac) return;
    if (!ensure_poll_task_started()) return;
    ESP_LOGD(TAG, "Connect by addr: %02X:%02X:%02X:%02X:%02X:%02X (%s)",
             mac[0], mac[1], mac[2], mac[3], mac[4], mac[5], name ? name : "");
    s_scan_only_mode = false;
    if (name && name[0]) {
        strncpy(s_target_name, name, sizeof(s_target_name) - 1);
        s_target_name[sizeof(s_target_name) - 1] = '\0';
    }
    memcpy(s_target_bda, mac, sizeof(esp_bd_addr_t));
    s_target_bda_valid = true;

    // Set default callbacks (if not already set)
    if (!s_cbs.on_connected) {
        s_cbs.on_connected = default_on_connected;
        s_cbs.on_disconnected = default_on_disconnected;
        s_cbs.on_raw_notify = default_on_raw_notify;
        s_cbs.on_parsed_rpm = default_on_parsed_rpm;
        s_cbs.on_parsed_speed_kmh = default_on_parsed_speed;
        s_cbs.on_parsed_coolant_temp = default_on_parsed_coolant_temp;
        s_cbs.on_parsed_intake_temp = default_on_parsed_intake_temp;
        s_cbs.on_parsed_oil_temp = default_on_parsed_oil_temp;
        s_cbs.on_parsed_load_pct = default_on_parsed_load_pct;
        s_cbs.on_parsed_control_module_voltage = default_on_parsed_control_module_voltage;
        s_cbs.on_parsed_throttle_position = default_on_parsed_throttle_position;
        s_cbs.on_parsed_gear = default_on_parsed_gear;
        s_cbs.on_parsed_manifold_pressure = default_on_parsed_manifold_pressure;
        s_cbs.on_parsed_afr = default_on_parsed_afr;
        s_cbs.on_parsed_maf = default_on_parsed_maf;
        s_cbs.on_parsed_fuel_rate = default_on_parsed_fuel_rate;
        s_cbs.on_parsed_fuel_status = default_on_parsed_fuel_status;
        s_cbs.on_parsed_oil_pressure = default_on_parsed_oil_pressure;
        s_cbs.on_parsed_obd_gear = default_on_parsed_obd_gear;
        s_cbs.on_parsed_standard_gear_ratio = default_on_parsed_standard_gear_ratio;
    }
    // Start scanning; auto-connect once found
    esp_ble_gap_start_scanning(15);
}

bool elm327_ble_is_connected(void) {
    return s_connected;
}

void elm327_ble_disconnect(void) {
    if (s_connected && s_gattc_if != 0 && s_conn_id != 0xFFFF) {
        ESP_LOGD(TAG, "Disconnecting from BLE device...");
        esp_ble_gattc_close(s_gattc_if, s_conn_id);
    }
}

// Called when entering WiFi OTA mode: drop the ELM327 link and suppress the
// auto-reconnect + poll loop, so the single 2.4GHz radio is fully available to
// the SoftAP. This fixes the upload stalling mid-transfer while the ELM327
// GATT client keeps re-scanning/reconnecting in the background.
void elm327_ble_pause_for_ota(void) {
    s_ota_paused = true;
    esp_ble_gap_stop_scanning();
    if (s_connected && s_gattc_if != ESP_GATT_IF_NONE && s_conn_id != 0xFFFF) {
        esp_ble_gattc_close(s_gattc_if, s_conn_id);
    }
    if (s_poll_task_handle) xTaskNotify(s_poll_task_handle, 0, eNoAction);
    ESP_LOGI(TAG, "BLE paused for WiFi OTA");
}

// Called when leaving WiFi OTA mode: re-arm auto-reconnect if a target is bound.
void elm327_ble_resume_after_ota(void) {
    s_ota_paused = false;
    if (s_target_bda_valid && !s_connected) {
        start_scan();
    }
    ESP_LOGI(TAG, "BLE resumed after WiFi OTA");
}

const char *elm327_ble_get_connected_name(void) {
    return s_target_name;
}

// ---- Oil-temp calibration API implementation ----
void elm327_oil_temp_set_offset(int8_t offset_c) {
    s_oil_temp_offset = offset_c;
    ESP_LOGI(TAG, "OIL temp offset set to %d°C", offset_c);
}

int8_t elm327_oil_temp_get_offset(void) {
    return s_oil_temp_offset;
}

void elm327_oil_temp_get_diag(elm327_oil_diag_t *out) {
    if (!out) return;
    out->mode0_ok = s_oil_diag.mode0_ok;
    out->mode1_ok = s_oil_diag.mode1_ok;
    out->mode2_ok = s_oil_diag.mode2_ok;
    out->mode0_fail = s_oil_diag.mode0_fail;
    out->mode1_fail = s_oil_diag.mode1_fail;
    out->mode2_fail = s_oil_diag.mode2_fail;
    out->last_raw = s_oil_diag.last_raw_temp;
    out->last_filtered = s_oil_diag.last_filtered_temp;
    out->current_mode = s_oil_query_mode;
    
    ESP_LOGI(TAG, "OIL DIAG: Mode0(01 5C)=%u/%u, Mode1(22 10 17)=%u/%u, Mode2(21 01)=%u/%u, Mode3(22 11 1F Mz)=%u/%u, Mode4(22 13 10)=%u/%u, Mode6(22 58 22)=%u/%u, Mode7(22 44 02 F)=%u/%u, Mode8(22 03 F3)=%u/%u, Mode9(22 44 02 G)=%u/%u, Mode10(22 D0 02)=%u/%u, Mode11(22 11 1F BM)=%u/%u",
             out->mode0_ok, out->mode0_fail, out->mode1_ok, out->mode1_fail,
             out->mode2_ok, out->mode2_fail, s_oil_diag.mode3_ok, s_oil_diag.mode3_fail,
             s_oil_diag.mode4_ok, s_oil_diag.mode4_fail,
             s_oil_diag.mode6_ok, s_oil_diag.mode6_fail, s_oil_diag.mode7_ok, s_oil_diag.mode7_fail,
             s_oil_diag.mode8_ok, s_oil_diag.mode8_fail,
             s_oil_diag.mode9_ok, s_oil_diag.mode9_fail,
             s_oil_diag.mode10_ok, s_oil_diag.mode10_fail,
             s_oil_diag.mode11_ok, s_oil_diag.mode11_fail);
}
