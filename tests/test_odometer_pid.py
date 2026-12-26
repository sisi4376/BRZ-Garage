import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


class OdometerPidContractTest(unittest.TestCase):
    def test_pid_a6_capability_and_decode_remain_available_while_polling_is_paused(self):
        source = (ROOT / "firmware/main/bsp_obd_dsp/elm327_ble_client.c").read_text(encoding="utf-8")
        # Grouped polling is exercised by test_firmware_poll_schedule. Check
        # live decoder code here so edits to the scheduler comments are harmless.
        self.assertIn("s_odometer_pid_support = (d[0] & 0x04u) ? 1 : 0", source)
        self.assertIn("case 0xA6", source)
        self.assertIn("((uint32_t)d[0] << 24)", source)
        self.assertIn("obd_data_set_factory_odometer_x10_km(raw)", source)

    def test_synced_odometer_is_on_device_info_and_local_ota_is_hidden(self):
        device = (ROOT / "firmware/main/export_path/screens/ui_ScreenPageEasterEgg.c").read_text(encoding="utf-8")
        info = (ROOT / "firmware/main/export_path/screens/ui_ScreenPageInfo.c").read_text(encoding="utf-8")
        fuel = (ROOT / "firmware/main/export_path/screens/ui_ScreenPageFuel.c").read_text(encoding="utf-8")
        ui = (ROOT / "firmware/main/export_path/ui.c").read_text(encoding="utf-8")
        self.assertIn("nvs_odometer_get_snapshot", device)
        self.assertIn("data.display_enabled", device)
        self.assertIn('"%lu km"', device)
        self.assertIn("data.odometer_x10_km / 10U", device)
        self.assertNotIn('"ODO %lu', device)
        self.assertNotIn('km  EST', device)
        self.assertNotIn("lv_obj_t *btn_ota = lv_btn_create", device)
        self.assertNotIn('lv_label_set_text(lbl_ota, "OTA Mode")', device)
        self.assertIn("phone's explicit", device)
        self.assertIn("ui_device_odometer_refresh();", ui)
        self.assertNotIn("Odometer", info)
        self.assertNotIn("s_odometer_label", fuel)


if __name__ == "__main__":
    unittest.main()
