"""Run both BRZ slow polls and actual C decoder with a scripted ELM, no hardware."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class TpmsTest(unittest.TestCase):
    def test_artwork(self):
        import test_firmware_startup as host
        host.StartupTest().run_c(
            (ROOT / "tests/tpms_art_host.c").read_text(encoding="utf-8"),
            {"esp_heap_caps.h": "", "esp_partition.h": "", "esp_rom_crc.h": "",
             "media_flash_stubs.h": (ROOT / "tests/media_flash_stubs.h").read_text(encoding="utf-8"),
             "freertos/semphr.h": """
typedef void *SemaphoreHandle_t;
#define xSemaphoreCreateMutex() ((void *)1)
#define xSemaphoreTake(lock, timeout) ((void)0)
#define xSemaphoreGive(lock) ((void)0)
#define vTaskDelete(handle) ((void)0)
"""})

    def test_brz_tpms(self):
        elm = (ROOT / "firmware/main/bsp_obd_dsp/elm327_ble_client.c").read_text(encoding="utf-8")
        start = elm.index("static tpms_cache_t s_tpms_cache;")
        end = elm.index("// ELM327 init sequence", start)
        transport = elm[start:end]
        start = elm.index("static bool poll_pid_group(")
        transport += elm[start:elm.index("static void obd_poll_task(void *arg) {", start)]
        start = elm.index("        if (__atomic_load_n(&s_tpms_inflight")
        receive = elm[start:elm.index("        if (s_group_count)", start)]
        source = (ROOT / "tests/tpms_host_test.c").read_text(encoding="utf-8")
        source = source.replace("/* TRANSPORT */", transport).replace("/* RECEIVE */", receive)
        gcc = ROOT / "tools/.cache/w64devkit/bin/gcc.exe"
        compiler = str(gcc) if gcc.exists() else shutil.which("gcc")
        self.assertIsNotNone(compiler)
        env = os.environ.copy()
        env["PATH"] = str(Path(compiler).parent) + os.pathsep + env["PATH"]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "test.c"
            path.write_text(source, encoding="utf-8")
            exe = Path(tmp) / "tpms.exe"
            subprocess.run([compiler, "-std=c11", "-Wall", "-Wextra", "-Werror", "-Ifirmware/main",
                            str(path), "firmware/main/app_obd_dsp/tpms.c", "-o", str(exe)],
                           cwd=ROOT, env=env, check=True)
            subprocess.run([str(exe)], env=env, check=True, timeout=10)


if __name__ == "__main__":
    unittest.main()
