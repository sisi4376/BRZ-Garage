#pragma once
#include <stdbool.h>
#include <stdint.h>

// Display order FL, FR, RL, RR. Zero degrees is a real measurement.
typedef struct {
    uint16_t kpa[4];
    int16_t temp_c[4];
    uint8_t temp_mask;
} tpms_wheels_t;
typedef enum {
    TPMS_WAITING, TPMS_FRESH, TPMS_STALE, TPMS_NO_DATA, TPMS_OFFLINE, TPMS_UNSUPPORTED
} tpms_status_t;
typedef struct {
    tpms_status_t status;
    tpms_wheels_t wheels;
    tpms_status_t temp_status;
} tpms_view_t;

typedef struct {
    tpms_wheels_t wheels;
    int64_t received_us;
    tpms_status_t status;
} tpms_sample_t;
typedef struct { tpms_sample_t pressure, temperature; } tpms_cache_t;

typedef enum { TPMS_IO_ERROR, TPMS_REJECTED, TPMS_OK, TPMS_221022, TPMS_2115, TPMS_2130, TPMS_2116 } tpms_reply_t;
typedef tpms_reply_t (*tpms_exchange_fn)(const char *command, tpms_wheels_t *out);

tpms_reply_t tpms_parse_reply(const char *reply, tpms_wheels_t *out);
// TPMS_IO_ERROR means ELM state is uncertain. Reinitialize before sending engine PIDs.
tpms_reply_t tpms_query(tpms_exchange_fn exchange, const char *engine_header, const char *engine_timeout,
                tpms_reply_t request, tpms_wheels_t *out);
void tpms_record(tpms_sample_t *cache, int64_t now_us, tpms_wheels_t wheels);
tpms_view_t tpms_view(const tpms_cache_t *cache, int64_t now_us);
