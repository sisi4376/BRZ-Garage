// Run the production cache and NVS observer with a controlled clock and RAM store.
#include <assert.h>
#include <stdbool.h>
#include "freertos/FreeRTOS.h"
#include "freertos/portmacro.h"

static TickType_t test_ticks;
#define xTaskGetTickCount() test_ticks
#define xSemaphoreTake(...) ((void)0)
#define xSemaphoreGive(...) ((void)0)
static int s_mux = 1;
static bool s_refuel_dirty;
static struct {
    uint16_t last_level_x100, candidate_base_x100;
    uint8_t candidate_count;
} s_refuel = {UINT16_MAX, UINT16_MAX, 0};
static struct { uint16_t refuel_detect_threshold_ml; } s_cfg = {10000};
static unsigned events;
static uint16_t added_ml;

static void refuel_reset_locked(uint16_t flags, uint16_t ml)
{
    assert(flags == 1);
    ++events;
    added_ml = ml;
    s_refuel.candidate_count = 0;
}

/* OBSERVER */
/* CACHE_STATE */
/* CACHE */

static void sample(uint16_t raw)
{
    test_ticks += 1000;
    obd_data_set_fuel_level_x100(raw);
}

int main(void)
{
    (void)s_fuel_ticks;
    test_ticks = UINT32_MAX - 1500;
    sample(3882); sample(6000);
    assert(obd_data_get_fuel_level_x100() == -1 && s_refuel.last_level_x100 == UINT16_MAX);
    sample(6000);
    assert(obd_data_get_fuel_level_x100() == 6000 && s_refuel.last_level_x100 == 6000);
    sample(3882); sample(6000); sample(6000);
    assert(!events && s_refuel.last_level_x100 == 6000);
    sample(8500);
    assert(obd_data_get_fuel_level_x100() == 6000);
    sample(8500);
    assert(s_refuel.candidate_count == 1);
    uint32_t sequence = obd_data_get_fuel_level_sequence();
    for (int i = 0; i < 50; ++i) assert(obd_data_get_fuel_level_x100() == 8500);
    assert(!events && sequence == obd_data_get_fuel_level_sequence());
    sample(6000); // median is still high, but this raw reading contradicts it
    assert(!events && !s_refuel.candidate_count);
    sample(8500);
    assert(s_refuel.candidate_count == 1);
    obd_data_reset_fuel_inputs();
    sample(8500); sample(8500); sample(8500);
    assert(!events && s_refuel.candidate_count == 1);
    sample(8500); sample(8500);
    assert(events == 1 && added_ml == 12500 && s_refuel.last_level_x100 == 8500);
    sample(10001);
    assert(obd_data_get_fuel_level_x100() == -1);
    sample(0); sample(0);
    assert(obd_data_get_fuel_level_x100() == -1);
    sample(0);
    assert(obd_data_get_fuel_level_x100() == 0);
    test_ticks += 90001;
    assert(obd_data_get_fuel_level_x100() == -1);
    sample(10000); sample(10000);
    assert(obd_data_get_fuel_level_x100() == -1);
    sample(10000); sample(10000);
    assert(events == 2 && added_ml == 50000 && obd_data_get_fuel_level_x100() == 10000);
    return 0;
}
