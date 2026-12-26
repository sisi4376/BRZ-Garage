"""Validate a clean ESP-IDF build against the checked-in gauge contract."""
import argparse
import json
from pathlib import Path

from check_protocol import ROOT, check
from package_flasher import sha256, validate_build


def verify(build):
    version = check()
    images = validate_build(build, version)
    settings = json.loads((build / "config/sdkconfig.json").read_text(encoding="utf-8"))
    if not settings.get("OBD_GNSS_TIME") or any(settings.get(key) for key in (
        "OBD_EXPERIMENTAL_GEAR_POLL", "OBD_PERF_MONITOR", "OBD_POLL_SELF_CHECK"
    )):
        raise ValueError("Expected GNSS time and production polling defaults")
    print(f"OK: {version} ESP32-S3 AMOLED 1.75, 16 MB flash, dual OTA")
    for name, image in images.items():
        print(f"{sha256(image)}  {name} ({len(image)} bytes)")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build-dir", type=Path, default=ROOT / "firmware/build_release")
    verify(parser.parse_args().build_dir)
