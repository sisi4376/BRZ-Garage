#pragma once

#include <stdint.h>
#include <string.h>
#include "obd_data_cache.h"
#include "vehicle_custom_config.h"

#ifdef __cplusplus
extern "C" {
#endif

#include <stdbool.h>

#define VEHICLE_MAX_GEARS 9   // accommodates index0 + up to 8 forward gears (e.g. ZF 8HP)
#define VEHICLE_PROFILE_ZC6_INDEX 1
#define VEHICLE_PROFILE_ZD8_INDEX 4
#define VEHICLE_PROFILE_DEFAULT_INDEX VEHICLE_PROFILE_ZD8_INDEX
#define VEHICLE_PROFILE_ZC6_AT_INDEX 16
#define VEHICLE_PROFILE_ZD8_AT_INDEX 17
#define VEHICLE_PROFILE_SELECTABLE_COUNT 4

// Oil temp query mode priority
typedef enum {
    OIL_TEMP_MODE_NONE = 0xFF,
    OIL_TEMP_MODE_PID_5C = 0,       // Standard PID 01 5C
    OIL_TEMP_MODE_UDS_22_10_17 = 1, // UDS Mode 22 10 17
    OIL_TEMP_MODE_TOYOTA_21_01 = 2, // Toyota Mode 21 01
    OIL_TEMP_MODE_MAZDA_22_111F = 3, // Mazda Skyactiv Mode 22 PID 111F, single byte A-50
    OIL_TEMP_MODE_MAZDA_22_1310 = 4, // Mazda Skyactiv Mode 22 PID 1310, two bytes (A*256+B)/100-40
    OIL_TEMP_MODE_MINI_22_5822 = 5,    // MINI/BMW Mode 22 PID 5822, single byte °C = A-60 (°F=A*9/5-76)
    OIL_TEMP_MODE_BMW_22_4402 = 6,     // BMW F-series (F48 etc., B38/B48) Mode 22 PID 4402, second byte °C = B-64
    OIL_TEMP_MODE_BMW_22_03F3 = 7,     // BMW G-series Mode 22 PID 03F3, single byte °C = A-40
    OIL_TEMP_MODE_BMW_G_22_4402 = 8,   // BMW G-series Mode 22 PID 4402, two bytes °C = (A*256+B)*191.25/255-48
    OIL_TEMP_MODE_BMW_22_D002 = 9,    // BMW G-series Mode 22 PID D002, two bytes °C = (A*256+B)*191.25/255-48
    OIL_TEMP_MODE_BMW_22_111F = 10,    // BMW Mode 22 PID 111F (Header 7E0), single byte °C = A-50
} oil_temp_query_mode_t;

// Vehicle gear ratio ranges (used for gear detection)
typedef struct {
    float min_ratio;
    float max_ratio;
    enGear gear;
} gear_ratio_range_t;

// Oil temp query strategy
typedef struct {
    oil_temp_query_mode_t primary;     // preferred query mode
    oil_temp_query_mode_t secondary;   // backup 1
    oil_temp_query_mode_t tertiary;    // backup 2
    oil_temp_query_mode_t quaternary;  // backup 3 (final fallback)
    // Reserved coefficients for legacy special formulas. When can_den=0, the parser falls back to its built-in default.
    int16_t can_num;
    int16_t can_den;
    int16_t can_off;
} oil_temp_strategy_t;

typedef enum { BRZ_NONE, BRZ_ZD8, BRZ_ZC6 } brz_generation_t;

// Vehicle parameter configuration
typedef struct {
    const char *name;                    // display name (e.g. "BRZ ZC6")
    brz_generation_t generation;
    bool automatic;
    float final_drive_ratio;             // final drive ratio
    float tire_rolling_radius_m;         // tire rolling radius (m)
    uint8_t gear_count;                  // number of forward gears (5 or 6)
    float gear_ratios[VEHICLE_MAX_GEARS]; // per-gear ratios, index 0 unused, 1~gear_count valid
    float gear_tolerance;                // gear detection tolerance (e.g. 0.15 = ±15%)
    oil_temp_strategy_t oil_temp_strategy; // oil temp query strategy
    bool has_boost;                      // whether turbocharged (decides whether to query/display boost pressure)
    uint16_t obd_oil_pressure_did;       // 0=off; else Mode 22 DID for OBD oil pressure (4436=B58 hPa, 586F=N55 hPa); supersedes the ADS1115 ADC
    uint16_t obd_gear_did;               // 0=off; else Mode 22 DID for direct gear read (D031=BMW ZF 8HP current gear); supersedes ratio-based gear calc
    bool obd_standard_gear_pid;          // query optional SAE J1979 PID 01 A4 and map its reported ratio to a forward gear
    uint8_t forced_protocol;             // forced ELM327 protocol number (ATSP), 0=auto-detect; lock to 6 for cars like BMW where auto-detect is unstable
    bool obd_functional_addr;            // true=standard PIDs use functional addressing (ATSH 7DF, same as phone apps); false=physical addressing (ATSH 7E0, Subaru etc.)
    bool obd_29bit_functional;           // true=29-bit CAN functional broadcast (ATSH 18DB33F1) for standard PIDs; only valid when obd_functional_addr=true and forced_protocol=7/9; Honda Integra/Civic 11th gen need this
    float speed_scale;                   // speed correction factor (read value × this factor), 0 or unset = 1.0 (no correction)
    uint8_t obd_timeout;                 // ATST timeout value (ELM327 units, 0=default 0x19); for BMW G OBD fast responses, set 0x0F to reduce NO DATA waits
    uint8_t poll_gap_ms;                 // poll slot interval (ms), 0=use the default OBD_POLL_SLOT_GAP_MS(30ms)
    bool can_broadcast_mode;             // true=interleave ATMA CAN monitoring with standard OBD polling
} vehicle_profile_t;

// Explicit opt-in keeps ZC6-specific behavior out of the released ZD8 path.
static inline bool vehicle_profile_is_zc6_pid(const vehicle_profile_t *p)
{
    return p && p->generation == BRZ_ZC6;
}

static inline bool vehicle_profile_is_automatic(const vehicle_profile_t *p)
{
    return p && p->automatic;
}

// Gear calculation on a slave follows the sender, independently of its saved model.
const vehicle_profile_t *vehicle_profile_for_gear(void);
void vehicle_profile_set_gear_source(const vehicle_profile_t *source);

// Get all predefined vehicle profiles
const vehicle_profile_t *vehicle_profile_get_all(uint8_t *count);

// Get the vehicle profile at the given index
const vehicle_profile_t *vehicle_profile_get(uint8_t index);

// Get the currently active vehicle profile
const vehicle_profile_t *vehicle_profile_get_active(void);

// Only the product-supported ZC6/ZD8 profiles may become active.
bool vehicle_profile_is_selectable(uint8_t index);
uint8_t vehicle_profile_normalize_index(uint8_t index);

// Set the active vehicle profile (unsupported indices normalize to ZD8 and are saved to NVS)
void vehicle_profile_set_active(uint8_t index);

// Calculate the speed constant: 1 / (0.377 * tire_radius).
// RPM / (speed * constant) includes final drive once; do not multiply it again.
float vehicle_profile_calc_constant(const vehicle_profile_t *p);

// Generate the gear range array from the currently active vehicle profile
// Returns the range array pointer; count outputs the number of valid elements
const gear_ratio_range_t *vehicle_profile_get_gear_ranges(uint8_t *count);

// Get the oil temp query strategy of the currently active vehicle
const oil_temp_strategy_t *vehicle_profile_get_oil_temp_strategy(void);

// Get the override configuration of the currently active vehicle (NULL = pure OBD2 standard)
const vehicle_override_t *vehicle_profile_get_override(void);

#ifdef __cplusplus
}
#endif
