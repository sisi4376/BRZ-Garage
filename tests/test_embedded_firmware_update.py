import hashlib
import json
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]
ASSET_ROOT = ROOT / "firmware/ota"


class EmbeddedFirmwareUpdateTest(unittest.TestCase):
    def test_catalog_packages_are_unique_and_every_image_is_valid(self):
        catalog = json.loads((ASSET_ROOT / "catalog.json").read_text(encoding="utf-8"))
        packages = catalog["packages"]
        ids = [item["id"] for item in packages]
        self.assertEqual(len(ids), len(set(ids)))
        self.assertIn(catalog["latest"], ids)
        for item in packages:
            manifest_path = ASSET_ROOT / item["manifest"].removeprefix("firmware/")
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            entry = manifest["files"]["firmware"]
            image = manifest_path.parent / entry["path"]
            payload = image.read_bytes()
            self.assertEqual(payload[0], 0xE9)
            self.assertEqual(len(payload), entry["size"])
            self.assertEqual(hashlib.sha256(payload).hexdigest(), entry["sha256"])
            self.assertLessEqual(len(payload), 0x300000)
            self.assertTrue(entry["ota_only"])

    def test_2_6_rollback_package_declares_current_data_compatibility(self):
        catalog = json.loads((ASSET_ROOT / "catalog.json").read_text(encoding="utf-8"))
        rollback = next(item for item in catalog["packages"] if item["id"] == "2.6.0-safe")
        self.assertTrue(rollback["rollback"])
        manifest_path = ASSET_ROOT / rollback["manifest"].removeprefix("firmware/")
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        self.assertEqual(manifest["firmware"]["version"], "2.6.0")
        self.assertEqual(manifest["firmware"]["build_tag"], "rollback-safe-2.6.0-r1")
        compatibility = manifest["compatibility"]
        self.assertTrue(compatibility["data_safe"])
        self.assertGreaterEqual(compatibility["preserve_nvs_schema"], 4)
        self.assertTrue(compatibility["preserve_trip_details"])
        self.assertTrue(compatibility["preserve_odometer"])
        self.assertTrue(compatibility["app_ota_recovery"])

    def test_embedded_firmware_matches_manifest_and_ota_partition(self):
        manifest = json.loads((ASSET_ROOT / "latest.json").read_text(encoding="utf-8"))
        entry = manifest["files"]["firmware"]
        image = (ASSET_ROOT / entry["path"]).read_bytes()
        self.assertEqual(image[0], 0xE9)
        self.assertEqual(len(image), entry["size"])
        self.assertEqual(hashlib.sha256(image).hexdigest(), entry["sha256"])
        self.assertLessEqual(len(image), 0x300000)
        self.assertTrue(entry["ota_only"])

    def test_package_is_locked_to_current_amoled_hardware(self):
        manifest = json.loads((ASSET_ROOT / "latest.json").read_text(encoding="utf-8"))
        device = manifest["device"]
        self.assertEqual(device["variant"], "obd_brz_gauge_amoled175")
        self.assertEqual(device["lcd"], "CO5300")
        self.assertEqual(device["screen"], {"w": 466, "h": 466, "bpp": 16})
        self.assertEqual(device["ota_slots"], 2)

    def test_partition_layout_keeps_user_data_outside_ota_slots(self):
        table = (ROOT / "firmware/partitions.csv").read_text(encoding="utf-8")
        self.assertIn("nvs,      data, nvs", table)
        self.assertIn("ota_0,    app,  ota_0", table)
        self.assertIn("ota_1,    app,  ota_1", table)
        self.assertIn("bootmedia,data, 0x82", table)

    def test_firmware_verifies_flash_before_switching_boot_slot(self):
        source = (ROOT / "firmware/main" / "app_obd_dsp" / "ota_wifi_server.c").read_text(encoding="utf-8")
        verify = source.index("flash_readback_sha_verify(ota_partition")
        switch = source.index("esp_ota_set_boot_partition(ota_partition)")
        self.assertLess(verify, switch)

    def test_ota_final_ack_drains_before_transport_shutdown_and_flash(self):
        source = (ROOT / "firmware/main" / "app_obd_dsp" / "ota_wifi_server.c").read_text(encoding="utf-8")
        handler = source.split("static esp_err_t firmware_handler(httpd_req_t *req)", 1)[1].split(
            "// POST /ota/bootmedia/prepare", 1)[0]
        installer = source.split("static void firmware_install_task(void *arg)", 1)[1].split(
            "// POST /ota/firmware", 1)[0]
        self.assertIn("OTA_INSTALL_ACK_DELAY_MS", installer)
        self.assertIn("httpd_stop(server)", installer)
        self.assertIn("esp_wifi_stop()", installer)
        self.assertIn('xTaskCreate(firmware_install_task, "ota_install"', handler)
        self.assertIn("return send_json_response(", handler)
        self.assertNotIn("esp_wifi_stop()", handler)
        self.assertLess(installer.index("httpd_stop(server)"), installer.index("esp_ota_begin("))

    def test_ota_receive_buffers_are_bounded(self):
        source = (ROOT / "firmware/main" / "app_obd_dsp" / "ota_wifi_server.c").read_text(encoding="utf-8")
        self.assertIn("#define OTA_RECV_CHUNK           16384", source)
        self.assertIn("#define OTA_RECV_CHUNK_PSRAM     16384", source)
        self.assertIn("#define OTA_SOCKET_RCVBUF        32768", source)
        self.assertNotIn("int rcvbuf_size = 256 * 1024", source)


if __name__ == "__main__":
    unittest.main()
