"""Guard repository entry points used by the two build layouts and the mobile updater."""
import json
from pathlib import Path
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
        self.assertTrue((ROOT / "android_app/update-manifest.json").is_file())
        self.assertEqual(source_version(ROOT), source_version(project))

    def test_legacy_release(self):
        with tempfile.TemporaryDirectory() as folder:
            project = Path(folder)
            (project / "firmware").mkdir()
            (project / "firmware/sdkconfig.release").touch()
            (project / "CMakeLists.txt").write_text('set(PROJECT_VER "4.1.8-beta.1")\n')
            self.assertEqual(source_version(project), "4.1.8-beta.1")


if __name__ == "__main__":
    unittest.main()
