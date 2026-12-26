"""Verify a single UI refresh after a jump, stop, or startup sweep."""
from pathlib import Path
import unittest

import test_firmware_startup as host

UI = Path(__file__).resolve().parents[1] / "firmware/main/export_path"


class GaugeMotionTest(unittest.TestCase):
    run_c = host.StartupTest.run_c

    def test_live_motion_has_no_intermediate_frames(self):
        ui = (UI / "ui.c").read_text(encoding="utf-8")
        items = (UI / "ui_disp_item.c").read_text(encoding="utf-8")
        header = (UI / "ui_disp_item.h").read_text(encoding="utf-8")
        ext = (UI / "ui_ext.h").read_text(encoding="utf-8")
        tick = host.function(ui, "my_timerMain_impl")
        dials = tick[tick.index("float sweep_ratio = ui_ext_sweep_tick"):
                     tick.index("if (scr == ui_ScreenPageFuel)")]
        types = header[header.index("typedef enum {"):header.index("} needle_scale_meta_t;") + len("} needle_scale_meta_t;")]
        scales = items[items.index("const needle_scale_meta_t s_needle_scale_meta"):items.index("bool disp_item_read_value")]
        limits = "\n".join(line for line in ext.splitlines() if line.startswith((
            "#define SWEEP_RPM_PEAK", "#define SWEEP_SPEED_PEAK", "#define SPEED_DIAL_MAX")))
        self.run_c(r"""
#include <assert.h>
#include <stdint.h>
#include <stdbool.h>
#include <stddef.h>
""" + types + "\n" + limits + "\n" + scales + host.function(items, "disp_item_read_value") + r"""
enum { ui_ScreenPageGear, ui_ScreenPageRpm, ui_ScreenPageSpeed, GEAR_1=1, GEAR_8=8 };
static int ui_GearPageRpmText, ui_RpmPageArcLabelRpmText, ui_SpeedPageArcLabelSpeedText;
static int ui_SpeedPageArcSpeedBack, ui_RpmPageArcRpmBack;
static int gear_rpm, gear_speed, warning, needle, label;
static int source;
#define ui_ext_sweep_tick(slave, brightness) ratio
#define lv_label_set_text_fmt(obj, fmt, val) ((obj)=(val))
#define lv_arc_set_value(obj, val) ((obj)=(val))
#define ui_gear_page_set_gear(gear) ((void)0)
#define ui_gear_page_update_visuals(r, w, s, g, t) do { \
    gear_rpm=(r); warning=(w); gear_speed=(s); (void)(g); } while (0)
static void refresh(int scr, uint16_t rawRpm, uint16_t rawSpeed, float ratio) {
    int gear = 2;
""" + dials + r"""
}
#define LV_MAX(a,b) ((a)>(b)?(a):(b))
#define ui_ScreenPageNeedle 1
#define ui_NeedleMeter 1
#define ui_NeedleIndic 1
#define needle_active_source() source
#define lv_meter_set_indicator_value(m, n, val) (needle=(val))
#define disp_item_set_text(l, s, val, ok) (label=(val))
#define disp_item_update(l, s, val, ok) (label=(val))
""" + host.function(ui, "needle_step_i32") + "\n" + host.function(ui, "ui_needle_page_update") + r"""
static void check(int rpm, int speed) {
    refresh(ui_ScreenPageSpeed, rpm, speed, -1);
    assert(ui_SpeedPageArcLabelSpeedText == speed && ui_SpeedPageArcSpeedBack == speed*100/SPEED_DIAL_MAX);
    refresh(ui_ScreenPageRpm, rpm, speed, -1);
    assert(ui_RpmPageArcLabelRpmText == rpm && ui_RpmPageArcRpmBack == rpm*100/SWEEP_RPM_PEAK);
    refresh(ui_ScreenPageGear, rpm, speed, -1);
    assert(gear_rpm == rpm && warning == rpm && gear_speed == speed && ui_GearPageRpmText == rpm);
}
#define point(rpm,speed,oil) ui_needle_page_update(-1,0,0,oil,0,0,0,0,0,rpm,speed,0,0,0)
int main(void) {
    check(2000,60); check(7100,80); check(0,0);
    refresh(ui_ScreenPageGear, 900, 1, 1.0f);
    assert(gear_rpm == SWEEP_RPM_PEAK && gear_speed == SWEEP_SPEED_PEAK && warning == 900);
    check(900,1);
    source = DISP_ITEM_SPEED;
    point(0,60,0); point(0,80,0); assert(needle == 80 && label == 80);
    source = DISP_ITEM_RPM;
    point(2000,0,0); point(7100,0,0); assert(needle == 7100 && label == 7100);
    point(0,0,0); assert(needle == 0 && label == 0);
    source = DISP_ITEM_OIL;
    point(0,0,90); point(0,0,110); assert(needle > 90 && needle < 110 && label == 110);
    return 0;
}
""")
