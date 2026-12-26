"""Exercise production slot selection, frame validation and flash failure handling."""
from pathlib import Path
import unittest

import test_firmware_startup as host

ROOT = Path(__file__).resolve().parents[1]


class BootOverlayStoreTest(unittest.TestCase):
    def test_store(self):
        host.StartupTest().run_c(
            (ROOT / "tests/boot_overlay_store_host.c").read_text(encoding="utf-8"),
            {"media_flash_stubs.h": (ROOT / "tests/media_flash_stubs.h").read_text(encoding="utf-8"),
             "esp_heap_caps.h": "", "esp_partition.h": "", "esp_rom_crc.h": ""})


if __name__ == "__main__":
    unittest.main()
