#include "app_obd_dsp/tpms.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>

#define portENTER_CRITICAL(mux) ((void)0)
#define portEXIT_CRITICAL(mux) ((void)0)
#define ulTaskNotifyTake(clear, ticks) (now += 10000)
#define esp_task_wdt_reset() ((void)0)
#define ESP_LOGW(...) ((void)0)
enum { BRZ_ZC6, BRZ_ZD8 };
typedef struct { unsigned generation; } vehicle_profile_t;
static vehicle_profile_t car = {BRZ_ZC6};
static const vehicle_profile_t *s_elm_profile = &car;
static bool s_connected = true, s_notify_ready = true, s_accept_obd_responses = true;
static bool s_elm_ready = true, s_ota_paused;
static int64_t now = 0;
static const vehicle_profile_t *vehicle_profile_get_active(void) { return &car; }
static bool elm327_ble_has_valid_data(void) { return s_connected && !s_ota_paused; }
static int64_t esp_timer_get_time(void) { return now; }
static const char *get_vehicle_fixed_header_cmd(void) { return "ATSH7E0\r"; }
static bool elm327_ble_send_ascii_blocking(const char *command);
static unsigned s_slow_poll_index, s_group_failures[2];
static int s_fuel_status_pid_support = 1;
/* TRANSPORT */

static const char *payload, *reject, *timeout;
static char sent[512];

static bool elm327_ble_send_ascii_blocking(const char *command)
{
    if (!strncmp(command, "01", 2) || !strcmp(command, "2101\r")) {
        assert(!s_tpms_inflight);
        return true;
    }
    assert(strlen(sent) + strlen(command) < sizeof(sent));
    strcat(sent, command);
    if (timeout && !strcmp(command, timeout)) {
        s_elm_ready = false;
        return true;
    }
    const char *buf = reject && !strcmp(command, reject) ? "?\r>" : command[0] == '2' ? payload : "OK\r\r>";
    do {
        /* RECEIVE */
        assert(0 && "TPMS reply leaked to the engine parser");
    } while (false);
    return true;
}

// Run the real A/B rotation without wall-clock advances or a visible TPMS page.
static bool slot(unsigned target, const char *response)
{
    sent[0] = 0;
    payload = response;
    bool zd8 = car.generation == BRZ_ZD8;
    for (unsigned i = s_slow_poll_index; i <= target; ++i) {
        assert(poll_pid_group(false, !zd8, zd8));
        assert(s_slow_poll_index == i && !sent[0]);
        bool ok = poll_pid_group(true, !zd8, zd8);
        if (i == target) return ok;
        assert(ok && !sent[0]);
    }
    return false;
}

#define EXT_START "ATSH750\rATCRA758\rATST96\rATFCSH750\rATFCSD2A300000\rATFCSM1\rATCEA2A\rATCER2A\r"
#define EXT_END "ATCERF1\rATCEA\rATFCSM0\rATST 0A\rATCRA\rATSH7E0\r"

int main(void)
{
    strcpy(s_engine_timeout, "ATST 0A\r");
    const char *bad[] = {"", ">", "OK NOT\r>", "NO DATA\r>", "7F 22 31\r>",
        "621022abacaf", "621022abacafae", "621022AB ACAF GG>", "621023abacafae>",
        "621022abacafae00>", "621022ab\racafae>", "621022abacafae\r410D12\r>",
        "007\r0: 61 16 3E 40 3D\r>", "007\r0:61163E403D\r2:3D00\r>",
        "007\r0:61163E403D\r1:3D\r>", "61163E403D3D>", "61163E403D3D00\rOK>"};
    tpms_wheels_t out;
    for (unsigned i = 0; i < sizeof(bad) / sizeof(bad[0]); ++i)
        assert(tpms_parse_reply(bad[i], &out) == TPMS_REJECTED);
    car.generation = BRZ_ZD8;
    assert(slot(7, "62 10 22 AB AC AF AE\r>"));
    assert(!strcmp(sent,"ATSH753\rATCRA75B\rATST64\r221022\rATST 0A\rATCRA\rATSH7E0\r"));
    tpms_view_t v = elm327_ble_get_tpms();
    assert(v.status == TPMS_FRESH && v.wheels.kpa[0] == 240 && v.wheels.kpa[1] == 241);
    assert(v.wheels.kpa[2] == 236 && v.wheels.kpa[3] == 237 && v.temp_status == TPMS_WAITING);
    now += 2000000;
    // OBDb/Subaru-BRZ 2024, 750.758.2116. Strip headers and PCI as ATH0/CAF1 does.
    assert(slot(8,"007\r0: 61 16 3E 40 3D\r1: 3D 00\r>"));
    assert(!strcmp(sent,EXT_START "2116\r" EXT_END));
    v = elm327_ble_get_tpms();
    assert(v.temp_status == TPMS_FRESH && v.wheels.temp_mask == 15);
    assert(v.wheels.temp_c[0] == 21 && v.wheels.temp_c[1] == 24);
    assert(v.wheels.temp_c[2] == 22 && v.wheels.temp_c[3] == 21 && v.wheels.kpa[2] == 236);
    now += 43000000;
    v = elm327_ble_get_tpms();
    assert(v.status == TPMS_STALE && !v.wheels.kpa[3] && v.temp_status == TPMS_FRESH);
    assert(slot(7,"621022abac00ff\r>"));
    assert(slot(8,"007\r0:6116494A47\r1:470000000000\r>"));
    v = elm327_ble_get_tpms();
    assert(v.status == TPMS_FRESH && !v.wheels.kpa[0] && !v.wheels.kpa[1]);
    assert(v.wheels.temp_c[0] == 31 && v.wheels.temp_c[1] == 34 && v.wheels.temp_c[2] == 33);
    assert(slot(7,"NO DATA\r>"));
    assert(slot(8,"61 16 28 00 27 29 00>"));
    v = elm327_ble_get_tpms();
    assert(v.status == TPMS_NO_DATA && v.wheels.temp_mask == 13);
    assert(v.wheels.temp_c[2] == 0 && v.wheels.temp_c[0] == -1);
    assert(slot(7,"61 15 AA AB AC AD 00>") && !strcmp(sent,EXT_START "2115\r" EXT_END));
    assert(slot(8,"61 15 AA AB AC AD 00>")); // mismatched DID cannot update temperature
    v = elm327_ble_get_tpms();
    assert(v.temp_status == TPMS_NO_DATA && v.status == TPMS_FRESH && v.wheels.kpa[0] == 243);

    car.generation = BRZ_ZC6;
    s_pressure_candidate = 0;
    assert(slot(7,"NO DATA\r>") && !strcmp(sent,EXT_START "2115\r" EXT_END));
    // OBDb 2013 sample includes four different wheel temperatures.
    assert(slot(8,"007\r0:6116434741\r1:4400\r>") && !strcmp(sent,EXT_START "2116\r" EXT_END));
    v = elm327_ble_get_tpms();
    assert(v.wheels.temp_c[0] == 25 && v.wheels.temp_c[1] == 31);
    assert(v.wheels.temp_c[2] == 27 && v.wheels.temp_c[3] == 28);
    assert(slot(7,"007\r0: 61 30 A8 A9 AA\r1: AB 00>") && !strcmp(sent,EXT_START "2130\r" EXT_END));
    v = elm327_ble_get_tpms();
    assert(v.status == TPMS_FRESH && v.temp_status == TPMS_FRESH);
    assert(v.wheels.kpa[0] == 240 && v.wheels.kpa[1] == 241 && v.wheels.kpa[2] == 243 && v.wheels.kpa[3] == 245);
    reject = "ATCER2A\r";
    assert(slot(8,"") && !strcmp(sent, EXT_START "ATCEA\rATFCSM0\rATST 0A\rATCRA\rATSH7E0\r"));
    assert(elm327_ble_get_tpms().temp_status == TPMS_NO_DATA);
    reject = "ATSH7E0\r";
    assert(!slot(7,"6130ABACADAE00>") && !strcmp(sent,EXT_START "2130\r" EXT_END));
    assert(s_tpms_suspended && slot(8,"") && !sent[0]);
    reject = NULL;
    s_tpms_suspended = false;
    timeout = "2130\r";
    assert(!slot(7,"") && !strcmp(sent,EXT_START "2130\r") && s_tpms_suspended);
    s_connected = false;
    assert(elm327_ble_get_tpms().status == TPMS_OFFLINE);
    return 0;
}
