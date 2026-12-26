import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


class BleWakeAndBondingTests(unittest.TestCase):
    def test_gauge_firmware_accepts_secure_bonding_without_touching_elm_link(self):
        firmware = (
            ROOT / "firmware/main/bsp_obd_dsp/racechrono_ble_diy.c"
        ).read_text(encoding="utf-8")

        self.assertIn("ESP_LE_AUTH_REQ_SC_BOND", firmware)
        self.assertIn("ESP_IO_CAP_NONE", firmware)
        self.assertIn("ESP_GAP_BLE_SEC_REQ_EVT", firmware)
        self.assertIn("esp_ble_gap_security_rsp", firmware)
        self.assertIn("esp_ble_gatts_app_register(RC_APP_ID)", firmware)
        self.assertIn("configure_phone_bonding()", firmware)


if __name__ == "__main__":
    unittest.main()
