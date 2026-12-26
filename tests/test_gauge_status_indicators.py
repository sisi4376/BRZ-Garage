from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]


class GaugeStatusIndicatorsTest(unittest.TestCase):
    def test_obd_and_time_reuse_no_signal_footprint(self):
        source = (ROOT / "firmware/main/export_path/ui_ext.c").read_text(encoding="utf-8")
        self.assertIn('status_indicator_create(lv_layer_top(), "OBD", -30)', source)
        self.assertIn('status_indicator_create(lv_layer_top(), "TIME", 30)', source)
        widget = (ROOT / "firmware/main/export_path/ui_status_indicator.h").read_text(encoding="utf-8")
        self.assertIn("LV_ALIGN_TOP_MID, x, 34", widget)
        self.assertNotIn('lv_label_set_text(s_no_signal_lbl, "NO SIGNAL")', source)
        self.assertIn("status_indicator_set(s_obd_status_lbl, active,", source)
        self.assertIn("!obd_connected ? 0xFF4D4D : (obd_data_valid ? 0x45D66F : 0xFFD43B)", source)
        self.assertIn("!time_synchronized ? 0xFF4D4D", source)
        self.assertIn("phone_connected ? 0x45D66F : 0xFFD43B", source)
        self.assertIn("act == ui_ScreenPageTripHistory", source)
        self.assertIn("act == ui_ScreenPageTripOverview", source)
        self.assertIn("act == ui_ScreenPageTripIntervals", source)

    def test_time_indicator_reuses_cached_phone_link_state(self):
        ui = (ROOT / "firmware/main/export_path/ui.c").read_text(encoding="utf-8")
        self.assertIn("ui_ext_status_indicators_update(obd_connected, obd_data_valid, racechrono_ble_diy_is_connected(),", ui)
        self.assertIn("nvs_trip_time_is_valid());", ui)
        phone = (ROOT / "firmware/main/bsp_obd_dsp/racechrono_ble_diy.c").read_text(encoding="utf-8")
        getter = phone.split("bool racechrono_ble_diy_is_connected(void)", 1)[1].split("}", 1)[0]
        self.assertIn("return s_connected", getter)
        self.assertNotIn("xSemaphore", getter)


if __name__ == "__main__":
    unittest.main()
