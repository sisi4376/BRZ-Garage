// Settings Page
// Configure: default boot page, vehicle, UI theme and screen brightness.
// Theme selection is saved and applied on reboot (esp_restart).
// Swipe down (LV_DIR_BOTTOM) opens the multi-gauge page (see ui_event_settings_background).

#include "../ui.h"
#include <stdio.h>
#include <string.h>
#include "bsp_obd_dsp/nvs_storage.h"
#include "bsp_obd_dsp/display_port.h"
#include "app_obd_dsp/vehicle_profiles.h"
#include "esp_system.h"
#if CONFIG_OBD_BOARD_AMOLED_175
#include "app_obd_dsp/usb_data_mode.h"
#endif

static const char *const page_names[] = {
    "3-SLOT", "5-SLOT", "CHART", "NEEDLE", "GEAR+RPM",
    "SPEED", "FUEL", "TRIP LOG", "TRIP TOTAL", "4-SLOT"
};
static uint8_t s_boot_page_ids[GAUGE_PAGE_COUNT + 1];
static const char *vehicle_names = "ZC6 6MT\nZD8 6MT\nZC6 6AT\nZD8 6AT";
static const uint8_t s_vehicle_profile_indices[VEHICLE_PROFILE_SELECTABLE_COUNT] = {
    VEHICLE_PROFILE_ZC6_INDEX,
    VEHICLE_PROFILE_ZD8_INDEX,
    VEHICLE_PROFILE_ZC6_AT_INDEX,
    VEHICLE_PROFILE_ZD8_AT_INDEX,
};

static uint8_t vehicle_profile_to_roller(uint8_t profile)
{
    for (uint8_t i = 0; i < VEHICLE_PROFILE_SELECTABLE_COUNT; ++i)
        if (s_vehicle_profile_indices[i] == profile) return i;
    return 1U;
}

// Local references for settings widgets
static lv_obj_t *s_roller_page = NULL;
static lv_obj_t *s_roller_orientation = NULL;
static lv_obj_t *s_roller_vehicle = NULL;
static lv_obj_t *s_roller_theme = NULL;
static lv_obj_t *s_slider_bright = NULL;
static lv_obj_t *s_label_bright_val = NULL;
static lv_obj_t *s_btn_rc = NULL;
static lv_obj_t *s_label_rc = NULL;
static bool s_rc_enabled = false;
#if TRIP_MERGE_TIMEOUT_EDITABLE
static lv_obj_t *s_label_trip_gap = NULL;
static uint16_t s_trip_gap_min = TRIP_MERGE_TIMEOUT_LOCKED_MIN;
static const uint16_t s_trip_gap_options[] = {5, 15, 30, 60, 120, 240, 480};
#endif

#if CONFIG_OBD_BOARD_AMOLED_175
static lv_obj_t *s_label_usb = NULL;

static void on_usb_toggle(lv_event_t *e)
{
    (void)e;
    bool enabled = !usb_data_mode_is_enabled();
    if (usb_data_mode_set_enabled(enabled) != ESP_OK) {
        lv_label_set_text(s_label_usb, "USB: SAVE FAILED");
        return;
    }
    lv_label_set_text(s_label_usb, enabled ? "USB DATA: ON" : "USB: POWER ONLY");
}
#endif

static void refresh_startup_roller(void)
{
    const nvs_user_cfg_t *cfg = nvs_cfg_get();
    uint8_t startup = gauge_startup_page(cfg->page_order, cfg->default_page);
    char options[(GAUGE_PAGE_COUNT + 1) * 18] = "01 VERSION";
    size_t length = strlen(options);
    unsigned count = 1, selected = 0;
    s_boot_page_ids[0] = GAUGE_PAGE_SYSTEM;
    for (int i = 0; i < GAUGE_PAGE_COUNT && cfg->page_order[i] != GAUGE_PAGE_UNUSED; ++i) {
        uint8_t id = cfg->page_order[i];
        if (id >= GAUGE_PAGE_ID_LIMIT || id == GAUGE_PAGE_SYSTEM) continue;
        if (id == startup) selected = count;
        s_boot_page_ids[count++] = id;
        uint8_t type = gauge_page_type(id);
        const char *name = type == 4 && vehicle_profile_is_automatic(vehicle_profile_for_gear())
                           ? "RPM" : page_names[type];
        length += snprintf(options + length, sizeof(options) - length,
                           "\n%02u %s", count, name);
    }
    lv_roller_set_options(s_roller_page, options, LV_ROLLER_MODE_NORMAL);
    lv_roller_set_visible_row_count(s_roller_page, 1);
    lv_roller_set_selected(s_roller_page, selected, LV_ANIM_OFF);
}

// Callbacks
static void on_page_roller_change(lv_event_t *e)
{
    (void)e;
    unsigned index = lv_roller_get_selected(s_roller_page);
    if (nvs_boot_setting_set(2, s_boot_page_ids[index]) != ESP_OK)
        refresh_startup_roller();
}

static void on_orientation_change(lv_event_t *e)
{
    (void)e;
    nvs_boot_setting_set(3, lv_roller_get_selected(s_roller_orientation));
    lv_roller_set_selected(s_roller_orientation, nvs_cfg_get()->default_orientation, LV_ANIM_OFF);
}

static void refresh_boot_settings(lv_event_t *e)
{
    (void)e;
    refresh_startup_roller();
    lv_roller_set_selected(s_roller_orientation, nvs_cfg_get()->default_orientation, LV_ANIM_OFF);
}

static void on_bright_slider_change(lv_event_t *e)
{
    int32_t val = lv_slider_get_value(s_slider_bright);
    if(val < 10) val = 10;
    lv_label_set_text_fmt(s_label_bright_val, "%d%%", (int)val);
    nvs_user_cfg_t cfg = *nvs_cfg_get();
    cfg.brightness_day = (uint8_t)val;
    nvs_cfg_set(&cfg);
    gauge_display_set_brightness((uint8_t)val);
}

static void on_rc_toggle(lv_event_t *e)
{
    (void)e;
    s_rc_enabled = !s_rc_enabled;
    lv_label_set_text(s_label_rc, s_rc_enabled ? "ON" : "OFF");
    lv_obj_set_style_text_color(s_label_rc,
        s_rc_enabled ? lv_color_hex(0x00CC66) : lv_color_hex(0x888888),
        LV_PART_MAIN);
    nvs_user_cfg_t cfg = *nvs_cfg_get();
    cfg.rc_enabled = s_rc_enabled ? 1 : 0;
    nvs_cfg_set(&cfg);
}

#if TRIP_MERGE_TIMEOUT_EDITABLE
static void on_trip_gap_cycle(lv_event_t *e)
{
    (void)e;
    const unsigned option_count = sizeof(s_trip_gap_options) / sizeof(s_trip_gap_options[0]);
    unsigned index = 0;
    for (unsigned i = 0; i < option_count; ++i) {
        if (s_trip_gap_options[i] == s_trip_gap_min) {
            index = i;
            break;
        }
    }
    index = (index + 1U) % option_count;
    s_trip_gap_min = s_trip_gap_options[index];
    lv_label_set_text_fmt(s_label_trip_gap, "%u MIN", s_trip_gap_min);
    nvs_user_cfg_t cfg = *nvs_cfg_get();
    cfg.trip_merge_timeout_min = s_trip_gap_min;
    nvs_cfg_set(&cfg);
}
#endif

static void on_vehicle_roller_change(lv_event_t *e)
{
    uint8_t roller_index = (uint8_t)lv_roller_get_selected(s_roller_vehicle);
    if (roller_index >= VEHICLE_PROFILE_SELECTABLE_COUNT) roller_index = 1U;
    // Apply immediately; the central setter also persists the selected profile.
    vehicle_profile_set_active(s_vehicle_profile_indices[roller_index]);
    refresh_startup_roller();
}

// Theme change: persist the selection, then reboot so every screen rebuilds
// with the new theme colors (screens are created once at boot).
static void on_theme_roller_change(lv_event_t *e)
{
    uint8_t selected = (uint8_t)lv_roller_get_selected(s_roller_theme);
    ui_theme_set_active(selected);   // writes theme_cfg.theme to NVS
    esp_restart();
}

void ui_ScreenPageSettings_screen_init(void)
{
    const nvs_user_cfg_t *cfg = nvs_cfg_get();

    ui_ScreenPageSettings = lv_obj_create(NULL);
    lv_obj_clear_flag(ui_ScreenPageSettings, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_style_radius(ui_ScreenPageSettings, 360, LV_PART_MAIN);
    ui_helpers_style_screen_bg(ui_ScreenPageSettings);
    lv_obj_set_style_bg_opa(ui_ScreenPageSettings, 255, LV_PART_MAIN);

    // Bezel ring (color from the active theme)
    lv_obj_t *ring = ui_helpers_create_ring(ui_ScreenPageSettings, 10);

    // Black ear image at top (created before the widgets so the title and
    // rows draw on top of the notch instead of being covered by it)
    lv_obj_t *ear = lv_img_create(ui_ScreenPageSettings);
    lv_img_set_src(ear, &ui_img_pngblackear_png);
    lv_obj_set_width(ear, LV_SIZE_CONTENT);
    lv_obj_set_height(ear, LV_SIZE_CONTENT);
    lv_obj_set_pos(ear, 0, -142);
    lv_obj_set_align(ear, LV_ALIGN_CENTER);
    lv_obj_add_flag(ear, LV_OBJ_FLAG_ADV_HITTEST);
    lv_obj_clear_flag(ear, LV_OBJ_FLAG_SCROLLABLE);

    // ====== Title ======
    lv_obj_t *title = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text(title, "SETTINGS");
    lv_obj_set_style_text_font(title, &ui_font_FontTypoderSize24, LV_PART_MAIN);
    lv_obj_set_style_text_color(title, ui_theme_color_lv(UI_COLOR_TEXT_PRIMARY), LV_PART_MAIN);
    lv_obj_align(title, LV_ALIGN_CENTER, 0, -140);

    // ====== Row 1: Default Page (Boot Page) ======
    lv_obj_t *label_page = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text(label_page, "BOOT PAGE");
    lv_obj_set_style_text_font(label_page, &ui_font_FontTypoderSize16, LV_PART_MAIN);
    lv_obj_set_style_text_color(label_page, ui_theme_color_lv(UI_COLOR_TEXT_SECONDARY), LV_PART_MAIN);
    lv_obj_align(label_page, LV_ALIGN_CENTER, -60, -110);

    s_roller_page = lv_roller_create(ui_ScreenPageSettings);
    lv_obj_set_style_clip_corner(s_roller_page, true, 0);
    lv_obj_clear_flag(s_roller_page, LV_OBJ_FLAG_GESTURE_BUBBLE); // don't trigger page swipe while scrolling
    refresh_startup_roller();
    lv_obj_set_width(s_roller_page, 140);
    lv_obj_set_height(s_roller_page, 30);   // explicit: font is applied by style_dark_roller below
    ui_helpers_style_dark_roller(s_roller_page, &ui_font_FontTypoderSize20);
    lv_obj_align(s_roller_page, LV_ALIGN_CENTER, -60, -84);
    lv_obj_add_event_cb(s_roller_page, on_page_roller_change, LV_EVENT_VALUE_CHANGED, NULL);

    lv_obj_t *label_orientation = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text(label_orientation, "ROTATION");
    lv_obj_set_style_text_font(label_orientation, &ui_font_FontTypoderSize16, 0);
    lv_obj_set_style_text_color(label_orientation, ui_theme_color_lv(UI_COLOR_TEXT_SECONDARY), 0);
    lv_obj_align(label_orientation, LV_ALIGN_CENTER, 85, -110);
    s_roller_orientation = lv_roller_create(ui_ScreenPageSettings);
    lv_obj_clear_flag(s_roller_orientation, LV_OBJ_FLAG_GESTURE_BUBBLE);
    lv_roller_set_options(s_roller_orientation, "0\n90\n180\n270", LV_ROLLER_MODE_NORMAL);
    lv_roller_set_visible_row_count(s_roller_orientation, 1);
    ui_helpers_style_dark_roller(s_roller_orientation, &ui_font_FontTypoderSize20);
    lv_obj_set_size(s_roller_orientation, 80, 30);
    lv_obj_align(s_roller_orientation, LV_ALIGN_CENTER, 85, -84);
    lv_roller_set_selected(s_roller_orientation, cfg->default_orientation, LV_ANIM_OFF);
    lv_obj_add_event_cb(s_roller_orientation, on_orientation_change, LV_EVENT_VALUE_CHANGED, NULL);
    lv_obj_add_event_cb(ui_ScreenPageSettings, refresh_boot_settings, LV_EVENT_SCREEN_LOADED, NULL);

    // ====== Row 2: Vehicle ======
    lv_obj_t *label_vehicle = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text(label_vehicle, "VEHICLE");
    lv_obj_set_style_text_font(label_vehicle, &ui_font_FontTypoderSize16, LV_PART_MAIN);
    lv_obj_set_style_text_color(label_vehicle, ui_theme_color_lv(UI_COLOR_TEXT_SECONDARY), LV_PART_MAIN);
    lv_obj_align(label_vehicle, LV_ALIGN_CENTER, 0, -57);

    s_roller_vehicle = lv_roller_create(ui_ScreenPageSettings);
    lv_obj_set_style_clip_corner(s_roller_vehicle, true, 0);
    lv_obj_clear_flag(s_roller_vehicle, LV_OBJ_FLAG_GESTURE_BUBBLE);
    lv_roller_set_options(s_roller_vehicle, vehicle_names, LV_ROLLER_MODE_NORMAL);
    lv_roller_set_visible_row_count(s_roller_vehicle, 1);
    lv_roller_set_selected(s_roller_vehicle,
                           vehicle_profile_to_roller(cfg->vehicle_profile_idx),
                           LV_ANIM_OFF);
    lv_obj_set_width(s_roller_vehicle, 140);
    lv_obj_set_height(s_roller_vehicle, 30);   // explicit: font is applied by style_dark_roller below
    ui_helpers_style_dark_roller(s_roller_vehicle, &ui_font_FontTypoderSize20);
    lv_obj_align(s_roller_vehicle, LV_ALIGN_CENTER, 0, -31);
    lv_obj_add_event_cb(s_roller_vehicle, on_vehicle_roller_change, LV_EVENT_VALUE_CHANGED, NULL);

    // ====== Row 3: UI Theme ======
    lv_obj_t *label_theme = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text(label_theme, "THEME");
    lv_obj_set_style_text_font(label_theme, &ui_font_FontTypoderSize16, LV_PART_MAIN);
    lv_obj_set_style_text_color(label_theme, ui_theme_color_lv(UI_COLOR_TEXT_SECONDARY), LV_PART_MAIN);
    lv_obj_align(label_theme, LV_ALIGN_CENTER, 0, -4);

    // Theme options come from the generated registry, joined into an exactly
    // sized buffer — a fixed local array here used to silently truncate the
    // list once enough themes were registered.
    uint8_t theme_count = ui_theme_count();

    s_roller_theme = lv_roller_create(ui_ScreenPageSettings);
    lv_obj_set_style_clip_corner(s_roller_theme, true, 0);
    lv_obj_clear_flag(s_roller_theme, LV_OBJ_FLAG_GESTURE_BUBBLE);
    lv_roller_set_options(s_roller_theme, ui_theme_names_joined(), LV_ROLLER_MODE_NORMAL);
    lv_roller_set_visible_row_count(s_roller_theme, 1);
    lv_roller_set_selected(s_roller_theme, (cfg->theme_cfg.theme < theme_count) ? cfg->theme_cfg.theme : 0, LV_ANIM_OFF);
    lv_obj_set_width(s_roller_theme, 160);
    lv_obj_set_height(s_roller_theme, 30);   // explicit: font is applied by style_dark_roller below
    ui_helpers_style_dark_roller(s_roller_theme, &ui_font_FontTypoderSize20);
    lv_obj_align(s_roller_theme, LV_ALIGN_CENTER, 0, 22);
    lv_obj_add_event_cb(s_roller_theme, on_theme_roller_change, LV_EVENT_VALUE_CHANGED, NULL);

    // ====== Row 4: Brightness ======
    lv_obj_t *label_bright = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text(label_bright, "BRIGHTNESS");
    lv_obj_set_style_text_font(label_bright, &ui_font_FontTypoderSize16, LV_PART_MAIN);
    lv_obj_set_style_text_color(label_bright, ui_theme_color_lv(UI_COLOR_TEXT_SECONDARY), LV_PART_MAIN);
    lv_obj_align(label_bright, LV_ALIGN_CENTER, 0, 44);

    s_slider_bright = lv_slider_create(ui_ScreenPageSettings);
    lv_obj_set_style_clip_corner(s_slider_bright, true, 0);
    lv_slider_set_range(s_slider_bright, 10, 100);
    lv_slider_set_value(s_slider_bright, cfg->brightness_day, LV_ANIM_OFF);
    lv_obj_set_width(s_slider_bright, 180);
    lv_obj_set_height(s_slider_bright, 10);
    lv_obj_align(s_slider_bright, LV_ALIGN_CENTER, 0, 63);
    lv_obj_set_style_bg_color(s_slider_bright, ui_theme_color_lv(UI_COLOR_ARC_TRACK), LV_PART_MAIN);
    lv_obj_set_style_bg_opa(s_slider_bright, 255, LV_PART_MAIN);
    lv_obj_set_style_bg_color(s_slider_bright, ui_theme_color_lv(UI_COLOR_ARC_INDICATOR), LV_PART_INDICATOR);
    lv_obj_set_style_bg_opa(s_slider_bright, 255, LV_PART_INDICATOR);
    lv_obj_set_style_bg_color(s_slider_bright, ui_theme_color_lv(UI_COLOR_ARC_INDICATOR), LV_PART_KNOB);
    lv_obj_set_style_pad_all(s_slider_bright, 5, LV_PART_KNOB);
    lv_obj_clear_flag(s_slider_bright, LV_OBJ_FLAG_GESTURE_BUBBLE);      // avoid page swipe while dragging
    lv_obj_add_event_cb(s_slider_bright, on_bright_slider_change, LV_EVENT_VALUE_CHANGED, NULL);

    s_label_bright_val = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text_fmt(s_label_bright_val, "%d%%", cfg->brightness_day);
    lv_obj_set_style_text_font(s_label_bright_val, &ui_font_FontTypoderSize24, LV_PART_MAIN);
    lv_obj_set_style_text_color(s_label_bright_val, ui_theme_color_lv(UI_COLOR_TEXT_PRIMARY), LV_PART_MAIN);
    lv_obj_align(s_label_bright_val, LV_ALIGN_CENTER, 0, 82);

    // ====== Row 5: Same-trip power-off window ======
    lv_obj_t *label_trip_gap = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text(label_trip_gap, "TRIP GAP");
    lv_obj_set_style_text_font(label_trip_gap, &ui_font_FontTypoderSize16, LV_PART_MAIN);
    lv_obj_set_style_text_color(label_trip_gap, ui_theme_color_lv(UI_COLOR_TEXT_SECONDARY), LV_PART_MAIN);
    lv_obj_align(label_trip_gap, LV_ALIGN_CENTER, -55, 106);

    lv_obj_t *btn_trip_gap = lv_btn_create(ui_ScreenPageSettings);
    lv_obj_set_style_clip_corner(btn_trip_gap, true, 0);
    lv_obj_set_size(btn_trip_gap, 96, 26);
    lv_obj_align(btn_trip_gap, LV_ALIGN_CENTER, 68, 106);
    lv_obj_set_style_bg_color(btn_trip_gap, lv_color_hex(0x333333), LV_PART_MAIN);
    lv_obj_set_style_bg_opa(btn_trip_gap, 255, LV_PART_MAIN);
    lv_obj_set_style_radius(btn_trip_gap, 13, LV_PART_MAIN);
    lv_obj_set_style_pad_all(btn_trip_gap, 2, LV_PART_MAIN);
    lv_obj_t *label_trip_gap_value = lv_label_create(btn_trip_gap);
#if TRIP_MERGE_TIMEOUT_EDITABLE
    s_trip_gap_min = cfg->trip_merge_timeout_min;
    s_label_trip_gap = label_trip_gap_value;
    lv_label_set_text_fmt(label_trip_gap_value, "%u MIN", s_trip_gap_min);
    lv_obj_add_event_cb(btn_trip_gap, on_trip_gap_cycle, LV_EVENT_CLICKED, NULL);
#else
    lv_label_set_text_fmt(label_trip_gap_value, "%u MIN", TRIP_MERGE_TIMEOUT_LOCKED_MIN);
    /* Keep the row visible, but deliberately disable interaction while locked. */
    lv_obj_add_state(btn_trip_gap, LV_STATE_DISABLED);
#endif
    lv_obj_set_style_text_font(label_trip_gap_value, &ui_font_FontTypoderSize16, LV_PART_MAIN);
    lv_obj_set_style_text_color(label_trip_gap_value, lv_color_hex(0xFFFFFF), LV_PART_MAIN);
    lv_obj_center(label_trip_gap_value);

    // ====== Row 6: RaceChrono Toggle ======
    lv_obj_t *label_rc = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text(label_rc, "RACECHRONO");
    lv_obj_set_style_text_font(label_rc, &ui_font_FontTypoderSize16, LV_PART_MAIN);
    lv_obj_set_style_text_color(label_rc, ui_theme_color_lv(UI_COLOR_TEXT_SECONDARY), LV_PART_MAIN);
    lv_obj_align(label_rc, LV_ALIGN_CENTER, -40, 136);   // label + button share one row to save height

    s_rc_enabled = cfg->rc_enabled;
    s_btn_rc = lv_btn_create(ui_ScreenPageSettings);
    lv_obj_set_style_clip_corner(s_btn_rc, true, 0);
    lv_obj_set_size(s_btn_rc, 60, 26);
    lv_obj_align(s_btn_rc, LV_ALIGN_CENTER, 70, 136);
    lv_obj_set_style_bg_color(s_btn_rc, s_rc_enabled ? lv_color_hex(0x00AA55) : lv_color_hex(0x333333), LV_PART_MAIN);
    lv_obj_set_style_bg_opa(s_btn_rc, 255, LV_PART_MAIN);
    lv_obj_set_style_radius(s_btn_rc, 13, LV_PART_MAIN);
    lv_obj_set_style_pad_all(s_btn_rc, 2, LV_PART_MAIN);
    s_label_rc = lv_label_create(s_btn_rc);
    lv_label_set_text(s_label_rc, s_rc_enabled ? "ON" : "OFF");
    lv_obj_set_style_text_font(s_label_rc, &ui_font_FontTypoderSize16, LV_PART_MAIN);
    lv_obj_set_style_text_color(s_label_rc, lv_color_hex(0xFFFFFF), LV_PART_MAIN);
    lv_obj_center(s_label_rc);
    lv_obj_add_event_cb(s_btn_rc, on_rc_toggle, LV_EVENT_CLICKED, NULL);

#if CONFIG_OBD_BOARD_AMOLED_175
    /* USB remains switchable on screen even when no computer can see it. */
    lv_obj_t *btn_usb = lv_btn_create(ui_ScreenPageSettings);
    lv_obj_set_size(btn_usb, 196, 30);
    lv_obj_align(btn_usb, LV_ALIGN_CENTER, 0, 170);
    lv_obj_set_style_bg_color(btn_usb, lv_color_hex(0x333333), LV_PART_MAIN);
    lv_obj_set_style_bg_opa(btn_usb, 255, LV_PART_MAIN);
    lv_obj_set_style_radius(btn_usb, 15, LV_PART_MAIN);
    lv_obj_set_style_pad_all(btn_usb, 2, LV_PART_MAIN);
    lv_obj_clear_flag(btn_usb, LV_OBJ_FLAG_GESTURE_BUBBLE);
    s_label_usb = lv_label_create(btn_usb);
    lv_label_set_text(s_label_usb, usb_data_mode_is_enabled()
                      ? "USB DATA: ON" : "USB: POWER ONLY");
    lv_obj_set_style_text_font(s_label_usb, &ui_font_FontTypoderSize16, LV_PART_MAIN);
    lv_obj_set_style_text_color(s_label_usb, lv_color_hex(0xFFFFFF), LV_PART_MAIN);
    lv_obj_center(s_label_usb);
    /* Short click avoids toggling after a long press. No reboot is needed. */
    lv_obj_add_event_cb(btn_usb, on_usb_toggle, LV_EVENT_SHORT_CLICKED, NULL);
#endif

    // ====== Hint ======
    lv_obj_t *hint = lv_label_create(ui_ScreenPageSettings);
    lv_label_set_text(hint, "Boot / rotation: next power-on\nDown: multi-gauge | L/R: back");
    lv_obj_set_style_text_font(hint, &lv_font_montserrat_12, LV_PART_MAIN);
    lv_obj_set_style_text_color(hint, lv_color_hex(0x555555), LV_PART_MAIN);
    lv_obj_set_style_text_align(hint, LV_TEXT_ALIGN_CENTER, LV_PART_MAIN);
#if CONFIG_OBD_BOARD_AMOLED_175
    lv_label_set_text(hint, "Down: multi-gauge");
    lv_obj_align(hint, LV_ALIGN_CENTER, 0, 199);
#else
    lv_obj_align(hint, LV_ALIGN_CENTER, 0, 164);
#endif

    // Events - swipe to go back / down to multi-gauge
    lv_obj_move_foreground(ring);   // ring on top
    lv_obj_add_event_cb(ui_ScreenPageSettings, ui_event_settings_background, LV_EVENT_GESTURE, NULL);
}
