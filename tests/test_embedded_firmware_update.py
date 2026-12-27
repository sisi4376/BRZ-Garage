from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[1]


class FirmwareUpdateTest(unittest.TestCase):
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
