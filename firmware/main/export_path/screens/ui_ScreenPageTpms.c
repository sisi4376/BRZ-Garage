#include "../ui.h"
#include <stdio.h>
#include <string.h>

#ifdef ESP_PLATFORM
#include "app_obd_dsp/tpms_art.h"
#include "app_obd_dsp/vehicle_profiles.h"
#endif

LV_IMG_DECLARE(ui_img_tpms_car);
LV_IMG_DECLARE(ui_img_tpms_zc6);
static lv_obj_t *car;

static void refresh_car(void)
{
#ifdef ESP_PLATFORM
    static lv_img_dsc_t custom;
    const vehicle_profile_t *profile = vehicle_profile_get_active();
    bool zc6 = profile && profile->generation == BRZ_ZC6;
    const lv_img_dsc_t *fallback = zc6 ? &ui_img_tpms_zc6 : &ui_img_tpms_car;
    const uint8_t *pixels;
    if (tpms_art_refresh(zc6 ? 1 : profile && profile->generation == BRZ_ZD8 ? 2 : 0, &pixels)) {
        if (custom.data) lv_img_cache_invalidate_src(&custom);
        custom = *fallback;
        custom.data = pixels;
        lv_img_set_src(car, pixels ? &custom : fallback);
    } else if (lv_img_get_src(car) != &custom && lv_img_get_src(car) != fallback) {
        lv_img_set_src(car, fallback);
    }
#endif
}
lv_obj_t *ui_ScreenPageTpms;
static lv_obj_t *values[4], *temps[4], *markers[4], *positions[4];

static lv_obj_t *label(const char *text, const lv_font_t *font, uint32_t rgb, int x, int y)
{
    lv_obj_t *obj = lv_label_create(ui_ScreenPageTpms);
    lv_label_set_text(obj, text);
    lv_obj_set_style_text_font(obj, font, LV_PART_MAIN);
    lv_obj_set_style_text_color(obj, lv_color_hex(rgb), LV_PART_MAIN);
    lv_obj_align(obj, LV_ALIGN_CENTER, x, y);
    return obj;
}

static bool set_readout(lv_obj_t *obj, const char *text, uint32_t color)
{
    if (!strcmp(lv_label_get_text(obj), text)) return false;
    lv_label_set_text(obj, text);
    lv_obj_set_style_text_color(obj, lv_color_hex(color), 0);
    return true;
}

void ui_tpms_refresh(tpms_view_t view)
{
    if (!ui_ScreenPageTpms) return;
    refresh_car();
    for (unsigned i = 0; i < 4; ++i) {
        char text[16];
        unsigned kpa = view.wheels.kpa[i];
        bool pressure = view.status == TPMS_FRESH && kpa > 0 && kpa <= 999;
        bool temp = view.temp_status == TPMS_FRESH && (view.wheels.temp_mask & (1U << i));
        if (pressure) snprintf(text, sizeof(text), "%u", kpa);
        else strcpy(text, "--");
        set_readout(values[i], text, pressure ? 0xFFFFFF : 0x85919F);
        if (temp) snprintf(text, sizeof(text), "%d°C", view.wheels.temp_c[i]);
        else strcpy(text, "--°C");
        if (set_readout(temps[i], text, temp ? 0xD6D6D6 : 0x85919F)) {
            // Keep ordinary readings centred. Shift only wide rear values away from the bezel.
            int width = lv_txt_get_width(text, (uint32_t)strlen(text), &ui_font_FontTypoderSize28, -1, LV_TEXT_FLAG_NONE);
            int x = i < 2 ? 131 : LV_MIN(131, 174 - (width + 1) / 2);
            lv_obj_set_style_x(temps[i], (i & 1) ? x : -x, 0);
        }
        lv_color_t accent = lv_color_hex(pressure && temp ? 0x47CEFF : 0x667381);
        if (lv_obj_get_style_bg_color(markers[i], 0).full != accent.full) {
            lv_obj_set_style_bg_color(markers[i], accent, 0);
            lv_obj_set_style_text_color(positions[i], accent, 0);
        }
    }
}

void ui_ScreenPageTpms_screen_init(void)
{
    ui_ScreenPageTpms = lv_obj_create(NULL);
    lv_obj_clear_flag(ui_ScreenPageTpms, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_style_radius(ui_ScreenPageTpms, LV_RADIUS_CIRCLE, 0);
    ui_helpers_style_screen_bg(ui_ScreenPageTpms);
    lv_obj_set_style_bg_opa(ui_ScreenPageTpms, LV_OPA_COVER, 0);
    ui_helpers_create_ring(ui_ScreenPageTpms, 8);
    label("TPMS", &ui_font_FontTypoderSize24, 0xFFFFFF, -32, -156);
    label("kPa", &ui_font_FontTypoderSize20, 0x47CEFF, 51, -155);

    car = lv_img_create(ui_ScreenPageTpms);
    lv_img_set_src(car, &ui_img_tpms_car);
    lv_obj_align(car, LV_ALIGN_CENTER, 0, 0);
    static const char *const names[] = {"FL", "FR", "RL", "RR"};
    for (unsigned i = 0; i < 4; ++i) {
        int side = (i & 1) ? 1 : -1;
        // Both BRZ models use the same orthographic scale.
        int y = i < 2 ? -81 : 84;
        lv_obj_t *wheel = markers[i] = lv_obj_create(ui_ScreenPageTpms);
        lv_obj_remove_style_all(wheel);
        lv_obj_clear_flag(wheel, LV_OBJ_FLAG_SCROLLABLE | LV_OBJ_FLAG_CLICKABLE);
        lv_obj_set_size(wheel, 9, 40);
        lv_obj_set_style_radius(wheel, 4, 0);
        lv_obj_set_style_bg_opa(wheel, LV_OPA_COVER, 0);
        lv_obj_align(wheel, LV_ALIGN_CENTER, side * 64, y);
        positions[i] = label(names[i], &ui_font_FontTypoderSize20, 0x47CEFF, side * 131, y - 35);
        values[i] = label("", &ui_font_FontTypoderSize40, 0xFFFFFF, side * 131, y);
        temps[i] = label("", &ui_font_FontTypoderSize28, 0xD6D6D6, side * 131, y + 34);
        lv_obj_set_style_text_letter_space(temps[i], -1, 0);
    }
    lv_obj_add_event_cb(ui_ScreenPageTpms, ui_event_tpms_background, LV_EVENT_GESTURE, NULL);
    ui_tpms_refresh((tpms_view_t){.status = TPMS_WAITING});
}
