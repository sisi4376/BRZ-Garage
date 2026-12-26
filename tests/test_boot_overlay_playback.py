"""Exercise the boot overlay's real worker and LVGL timer with a deterministic scheduler."""
from pathlib import Path
import unittest

import test_firmware_startup as host

ROOT = Path(__file__).resolve().parents[1]


class BootOverlayPlaybackTest(unittest.TestCase):
    run_c = host.StartupTest.run_c

    def test_timing_ownership_and_faults(self):
        stubs = ('freertos/FreeRTOS.h', 'freertos/task.h', 'esp_heap_caps.h',
                 'esp_jpeg_dec.h', 'lvgl.h')
        self.run_c((ROOT / 'tests/boot_overlay_playback_host.c').read_text(encoding='utf-8'),
                   {name: '' for name in stubs})

    def test_presentation_does_not_gate_telemetry_or_alerts(self):
        ui = (ROOT / 'firmware/main/export_path/ui.c').read_text(encoding='utf-8')
        tick = host.function(ui, 'my_timerMain_impl')
        self.assertNotIn('if (ui_ext_boot_video_tick()) return;', tick)
        self.assertNotIn('boot_overlay_', tick)
        self.assertIn('ui_ext_rpm_flash_tick(', tick)
        self.assertIn('ui_ext_status_indicators_update(', tick)
        ext = (ROOT / 'firmware/main/export_path/ui_ext.c').read_text(encoding='utf-8')
        self.assertIn('boot_overlay_start(overlay_shown);', host.function(ext, 'ui_ext_init'))
        self.assertNotIn('overlay_should_dismiss', ext)


if __name__ == '__main__':
    unittest.main()
