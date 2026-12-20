// Production cache, observer and reset code, with RAM checkpoints and a fake clock.
#include <assert.h>
#include <stdbool.h>
#include <string.h>
#include <time.h>
#include "freertos/FreeRTOS.h"
#include "freertos/portmacro.h"

static TickType_t test_ticks;
static int64_t now_us;
static uint16_t s_rpm_smooth;
static uint8_t s_speed_smooth;
#define xTaskGetTickCount() test_ticks
static int64_t esp_timer_get_time(void) { return now_us; }
#define time(arg) ((time_t)(1705000000LL + now_us / 1000000))
#define xSemaphoreTake(...) ((void)0)
#define xSemaphoreGive(...) ((void)0)
#define NVS_REFUEL_HISTORY_MAX 20
#define clamp_u32_u64(x) ((uint32_t)(x))
#define odometer_current_x10_locked() 0
static int s_mux = 1;
static bool s_time_valid;
static struct { uint64_t lifetime_duration_ms, lifetime_distance_mm, lifetime_fuel_ul; } s_fuel;
static struct { uint16_t refuel_detect_threshold_ml; } s_cfg = {10000};

/* STORAGE */
/* OBSERVER */
/* CACHE_STATE */
/* CACHE */

// Negative inputs mean no new frame. Tick rollover must not revive stale data.
static void sample(int rpm, int speed, uint16_t raw)
{
    test_ticks += 1000;
    now_us += 1000000;
    if (rpm >= 0) {
        s_fuel_seen[FI_RPM] = true;
        s_fuel_ticks[FI_RPM] = test_ticks;
        s_rpm_smooth = rpm;
    }
    if (speed >= 0) {
        s_fuel_seen[FI_SPEED] = true;
        s_fuel_ticks[FI_SPEED] = test_ticks;
        s_speed_smooth = speed;
    }
    obd_data_set_fuel_level_x100(raw);
}

static void repeat(int n, int rpm, int speed, uint16_t level)
{
    while (n--) sample(rpm, speed, level);
}

static void reboot(void)
{
    s_refuel_save_copy = s_refuel;
    obd_data_reset_fuel_inputs();
    s_refuel = s_refuel_save_copy;
    refuel_init_anchor();
}

static void start_at_20_litres(void)
{
    memset(&s_refuel, 0, sizeof(s_refuel));
    s_time_valid = true;
    s_cfg.refuel_detect_threshold_ml = 10000;
    reboot();
    repeat(182, 800, 0, 4000);
    assert(s_refuel.anchor_x100 == 4000);
}

static void test_rising_level(void)
{
    start_at_20_litres();
    repeat(20, 800, 0, 4600); // Exactly 3 L, below the configured trigger.
    assert(s_refuel.anchor_x100 == 4000 && s_refuel_hold_until_us);
    repeat(2, 800, 0, 4000);
    assert(!s_refuel_hold_until_us && !s_refuel.count);
    repeat(180, 800, 0, 4800);
    assert(s_refuel.anchor_x100 == 4000);
    sample(800, 0, 4800);
    assert(s_refuel.anchor_x100 == 4800 && !s_refuel.count);

    start_at_20_litres();
    for (int i = 1; i <= 60; ++i) sample(800, 0, 4000 + 2200 * i / 60);
    repeat(3, 800, 0, 6200);
    assert(s_refuel.count == 1);
    assert(s_refuel.records[0].detected_added_ml >= 10800 &&
           s_refuel.records[0].detected_added_ml <= 11000);

    start_at_20_litres();
    s_fuel.lifetime_distance_mm = 123000;
    repeat(3, 800, 0, 6200);
    assert(s_refuel.count == 1 && s_refuel.records[0].detected_added_ml == 11000);
    nvs_refuel_record_t first = s_refuel.records[0];
    int64_t deadline = now_us + 180000000;
    s_fuel.lifetime_distance_mm += 9000;
    repeat(30, 800, 0, 7000);
    assert(s_refuel.records[0].detected_added_ml == 15000 && s_refuel.history_revision == 1);
    reboot(); // Trusted clock, only the remaining 150 seconds may be used.
    repeat(30, 0, 0, 8000);
    assert(s_refuel_merge_until_us == deadline && s_refuel.records[0].detected_added_ml == 20000);
    repeat(3, 0, 0, 9000);
    sample(0, 0, 10000);
    repeat(3, 0, 0, 8000);
    assert(s_refuel.history_revision == 3 && s_refuel.count == 1);
    assert(s_refuel.records[0].detected_added_ml == 25000);
    assert(s_refuel.records[0].end_epoch_s == first.end_epoch_s && s_refuel.records[0].id == first.id);
    assert(s_refuel.baseline_distance_mm == 123000 && s_refuel.records[0].distance_m == 123);
    repeat(112, 0, 0, 8000);
    assert(now_us == deadline - 1000000 && s_refuel.anchor_state == REFUEL_MERGING);
    sample(0, 0, 8000);
    assert(s_refuel.anchor_x100 == 4000 && s_refuel.anchor_state == REFUEL_REBASE);
    repeat(3, 800, 0, 8000);
    assert(s_refuel.anchor_x100 == 8000);
    repeat(3, 800, 0, 10000);
    assert(s_refuel.count == 2 && s_refuel.records[1].detected_added_ml == 10000);
}

int main(void)
{
    // Old firmware stored the lowest level, even if it was a transient dip.
    s_refuel.anchor_x100 = 1000;
    s_refuel.anchor_format = UINT16_MAX;
    s_refuel.count = 1;
    s_refuel.records[0].id = 42;
    reboot();
    assert(s_refuel.anchor_x100 == UINT16_MAX && s_refuel.records[0].id == 42);
    test_ticks = UINT32_MAX - 1500;
    repeat(3, 0, 0, 3000);
    assert(s_refuel.anchor_x100 == UINT16_MAX && obd_data_get_fuel_level_x100() == 3000);
    repeat(3, 750, 0, 6000); // idle
    assert(s_refuel.anchor_x100 == 6000 && s_refuel.count == 1);
    repeat(2, 0, 35, 5000); // coasting, filtered values 60%, 50%
    assert(s_refuel.anchor_x100 == 5667);
    repeat(180, 800, 30, 6000);
    assert(s_refuel.anchor_x100 == 5994); // one 50% median and 179 at 60%
    sample(800, 30, 6000);
    assert(s_refuel.anchor_x100 == 6000);
    sample(800, 30, 3882);
    repeat(3, 800, 30, 6000);
    assert(s_refuel.anchor_x100 == 6000 && s_refuel.count == 1);

    // Both zero freezes the anchor, not the display or refuel detection.
    repeat(240, 0, 0, 3000);
    assert(s_refuel.anchor_x100 == 6000 && obd_data_get_fuel_level_x100() == 3000);
    repeat(3, 0, 0, 6000);
    repeat(2, 0, 0, 8000);
    uint32_t seq = obd_data_get_fuel_level_sequence();
    for (int i = 0; i < 50; ++i) assert(obd_data_get_fuel_level_x100() == 8000);
    assert(seq == obd_data_get_fuel_level_sequence() && s_refuel.count == 1);
    sample(0, 0, 7999); // raw sample breaks the streak, even if median is high
    assert(!s_refuel_hits);
    repeat(2, 0, 0, 8000);
    assert(s_refuel.count == 1);
    sample(0, 0, 8500);
    assert(s_refuel.count == 2 && s_refuel.records[1].detected_added_ml == 10000);
    assert(s_refuel.anchor_x100 == 6000 && s_refuel.anchor_state == REFUEL_MERGING && s_refuel_checkpoint);
    reboot();
    repeat(8, 0, 0, 8000);
    assert(s_refuel.count == 2 && s_refuel.anchor_x100 == 6000);
    repeat(3, 800, 0, 8000);
    assert(s_refuel.anchor_state == REFUEL_TRACKING && s_refuel.anchor_x100 == 8000);

    // Stale nonzero motion cannot move the anchor; fresh speed alone can.
    test_ticks += 4000;
    repeat(4, -1, -1, 5000);
    assert(s_refuel.anchor_x100 == 8000);
    repeat(190, -1, 15, 4000);
    assert(s_refuel.anchor_x100 == 4000);
    // No samples while off. Three new frames suffice after a power cycle.
    reboot();
    repeat(2, -1, -1, 6500);
    assert(obd_data_get_fuel_level_x100() == -1 && s_refuel.count == 2);
    sample(-1, -1, 6500);
    assert(s_refuel.count == 3 && s_refuel.records[2].detected_added_ml == 12500);
    repeat(179, 900, 0, 6500);
    assert(s_refuel.anchor_x100 == 4000);
    sample(900, 0, 6500);
    assert(s_refuel.anchor_x100 == 6500);

    repeat(2, 800, 0, 8500);
    assert(s_refuel_hits == 2 && s_refuel.anchor_x100 == 6500);
    sample(800, 0, 10001);
    assert(obd_data_get_fuel_level_x100() == -1);
    repeat(2, 800, 0, 8500);
    assert(s_refuel.count == 3);
    test_ticks += 90001;
    now_us += 90001000;
    assert(obd_data_get_fuel_level_x100() == -1);
    repeat(2, 800, 0, 8500);
    assert(s_refuel.count == 3);
    obd_data_reset_fuel_inputs();
    repeat(2, 800, 0, 8500);
    assert(s_refuel.count == 3);
    sample(800, 0, 8500);
    assert(s_refuel.count == 4 && s_refuel.anchor_x100 == 6500);
    repeat(180, 800, 0, 8500);
    assert(s_refuel.anchor_x100 == 8500);
    // The threshold applies to all three hits. Changing it starts a new streak.
    repeat(182, 800, 20, 3000);
    assert(s_refuel.anchor_x100 == 3000 && s_refuel.count == 4);
    repeat(2, 800, 20, 7000);
    s_cfg.refuel_detect_threshold_ml = 20000;
    repeat(2, 800, 20, 7000);
    assert(s_refuel.count == 4);
    sample(800, 20, 7000);
    assert(s_refuel.count == 5 && s_refuel.records[4].detected_added_ml == 20000);
    // Manual reset consumes the current rise too.
    s_cfg.refuel_detect_threshold_ml = 5000;
    repeat(2, 0, 0, 10000);
    refuel_reset_locked(2, 0);
    repeat(6, 0, 0, 10000);
    repeat(3, 0, 5, 10000);
    assert(s_refuel.count == 6 && s_refuel.anchor_x100 == 10000);
    test_rising_level();
    return 0;
}
