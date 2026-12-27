"""Check the gauge source layout and supported build entry points."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
from build_release_flasher import source_version


class RepoLayoutTests(unittest.TestCase):
    def test_project_paths(self):
        paths = json.loads((ROOT / "config/project.json").read_text(encoding="utf-8"))
        for name, value in paths.items():
            with self.subTest(entry=name):
                self.assertTrue((ROOT / value).exists(), value)
        project = ROOT / paths["idf_project"]
        for name in ("main/app_main.c", "main/idf_component.yml", "dependencies.lock",
                     "bootmedia/slot_a", "themes/registry.txt", "partitions.csv",
                     "sdkconfig.defaults", "sdkconfig.defaults.esp32s3"):
            self.assertTrue((project / name).exists(), name)
        self.assertTrue((ROOT / paths["simulator"] / "Makefile").is_file())
        self.assertTrue((ROOT / paths["flasher"] / "flash_worker.ps1").is_file())
        self.assertEqual(source_version(ROOT), source_version(project))

    def test_tracked_layout(self):
        if not (ROOT / ".git").exists():
            self.skipTest("Source archive without a Git index")
        raw = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT)
        tracked = {name.decode("utf-8") for name in raw.split(b"\0") if name}
        expected = {
            ".github", ".gitignore", "LICENSE", "NOTICE.md", "README.md", "PROTOCOL.md",
            "firmware", "simulator", "protocol", "config", "scripts", "tools", "tests", "docs",
        }
        self.assertEqual({name.split("/")[0] for name in tracked}, expected)
        for name in tracked:
            self.assertFalse(name.endswith((".apk", ".hap", ".aab", ".exe", ".sha256", ".glb")), name)
            if name.endswith(".bin"):
                self.assertEqual(name, "firmware/bootmedia/slot_a/boot_block.bin")
            self.assertNotRegex(name, r"^firmware/(?:ota/|\d+\.)")
            self.assertNotRegex(name, r"^docs/(APP_\d|HARMONY_|RELEASE_|POLLING_\d|FLASH_\d)")
            self.assertNotRegex(name, r"^simulator/preview/.*\.(bmp|png)$")
            self.assertNotRegex(name, r"^firmware/main/.*\.py$")

    def test_simulator_entry_points(self):
        folder = ROOT / "tools/elm327"
        cmd = (folder / "Start-OBD-Simulator.cmd").read_text(encoding="utf-8")
        script = "start_obd_ble_simulator.ps1"
        self.assertIn(f'-File "%~dp0{script}" -VerboseLog', cmd)
        self.assertTrue((folder / script).is_file())
        paths = json.loads((ROOT / "config/project.json").read_text(encoding="utf-8"))
        for name in ("index.html", "app.js", "styles.css"):
            self.assertTrue((ROOT / paths["preview"] / name).is_file())

    def test_legacy_release(self):
        with tempfile.TemporaryDirectory() as folder:
            project = Path(folder)
            (project / "firmware").mkdir()
            (project / "firmware/sdkconfig.release").touch()
            (project / "CMakeLists.txt").write_text('set(PROJECT_VER "4.1.8-beta.1")\n')
            self.assertEqual(source_version(project), "4.1.8-beta.1")


if __name__ == "__main__":
    unittest.main()
