"""Check the exported phone interface against the ESP-IDF project, without a board."""
import csv
import json
import re
import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def check(root=ROOT):
    def read(path):
        return (root / path).read_text(encoding="utf-8")

    def load(path):
        return json.loads(read(path))

    def equal(name, declared, actual):
        if declared != actual:
            raise ValueError(f"{name}: expected {declared!r}, found {actual!r}")

    def match(pattern, text):
        result = re.search(pattern, text, re.MULTILINE)
        if not result:
            raise ValueError(f"Missing firmware definition: {pattern}")
        return result[1]

    paths = load("config/project.json")
    project = Path(paths["idf_project"])
    board = load(paths["board"])
    defaults = read(paths["release_defaults"])
    cmake = read(project / "CMakeLists.txt")
    layout = read(project / "main/bsp_obd_dsp/gauge_layout.h")
    ble = read(project / "main/bsp_obd_dsp/racechrono_ble_diy.c")
    storage = read(project / "main/bsp_obd_dsp/nvs_storage.c")
    ota = read(project / "main/app_obd_dsp/ota_update_ble.h")
    wifi = read(project / "main/app_obd_dsp/ota_wifi_server.c")
    identity = read(project / "main/app_obd_dsp/device_identity.c")
    versions = load("protocol/compatibility.json")
    equal("version", versions["firmware"], match(r'set\(PROJECT_VER\s+"([^"]+)"', cmake))
    equal("project", board["project"], match(r'^project\((\w+)\)', cmake))
    equal("target", board["target"], match(r'^CONFIG_IDF_TARGET="(\w+)"', defaults))
    equal("board", "y", match(r'^CONFIG_OBD_BOARD_AMOLED_175=(\w+)', defaults))
    for key, macro in [("variant", "BOARD_VARIANT"), ("lcd", "LCD_NAME")]:
        equal(key, board[key], match(rf'^#define OBD_GAUGE_{macro}\s+"([^"]+)"', identity))
    for key in ("flash_mb", "psram_mb", "ota_slots"):
        equal(key, board[key], int(match(rf'^#define OBD_GAUGE_{key.upper()}\s+(\d+)', identity)))
    rows = csv.reader(read(project / "partitions.csv").splitlines(), skipinitialspace=True)
    slots = {r[2]: int(r[4], 0) for r in rows if len(r) >= 5 and r[1] == "app" and r[2].startswith("ota_")}
    equal("OTA partitions", {f"ota_{i}": board["slot_bytes"] for i in range(board["ota_slots"])}, slots)

    gatt = load("protocol/ble/gatt.json")
    for name, text, prefix in [("info", ble, "DEVICE_INFO"), ("ota", ota, "OBD_OTA")]:
        equal(name, gatt[name]["service"], match(rf'^#define {prefix}_SERVICE_UUID\s+(0x\w+)', text))
        chars = dict(re.findall(rf'^#define {prefix}_CHAR_(\w+)\s+(0x\w+)', text, re.MULTILINE))
        if name == "info":
            chars["PAGE_LAYOUT"] = match(r's_uuid_layout\s*=\s*(0x\w+)', text)
            chars["TPMS_ART"] = match(r's_uuid_tpms_art\s*=\s*(0x\w+)', text)
        equal(name + " characteristics", gatt[name]["characteristics"], chars)
        equal(name + " unique IDs", len(chars), len(set(chars.values())))

    http = load("protocol/wifi-ota/http.json")
    registered = re.findall(r'\.uri\s*=\s*"(/ota/[^"]+)",\s*\.method\s*=\s*HTTP_(GET|POST)', wifi)
    equal("HTTP routes", sorted((p, m) for m in http for p in http[m]), sorted(registered))

    for key in ("trip_meta", "trip_data", "vehicle_state", "gauge_settings"):
        size = int(match(rf'^#define {key.upper()}_WIRE_SIZE\s+(\d+)', ble))
        if key == "trip_meta":
            version = match(r'^#define TRIP_SYNC_PROTOCOL_VERSION\s+(\d+)', storage)
        else:
            body = match(rf' build_{key}_wire\([^\n]*\n\{{([\s\S]*?)\n\}}', ble)
            version = match(r'(?:b|s_trip_data_value)\[0\]\s*=\s*(\d+)', body)
        equal(key, versions[key], {"version": int(version), "bytes": size})

    def count(macro):
        return int(match(rf'^#define GAUGE_{macro}\s+(\d+)', layout))

    fixed = int(match(r'^#define GAUGE_ITEM_SLOTS\s+\((\d+)\s*\+\s*GAUGE_COPY_SLOTS\s*\*\s*GAUGE_COPY_FIELDS\)', layout))
    length = 1 + count("PAGE_COUNT") + fixed + count("COPY_SLOTS") * count("COPY_FIELDS") + 2
    equal("page layout", versions["page_layout"], {
        "version": int(match(r'gauge_layout_pack\([^{]+\{\s*b\[0\]\s*=\s*(\d+)', layout)),
        "bytes": length, "chunk_bytes": count("CHUNK_SIZE")})
    equal("byte order", "little", versions["byte_order"])
    for case in load("protocol/fixtures/trip-control.json"):
        code = {"cursor": 1, "ack": 2}[case["command"]]
        equal("trip control", case["hex"], struct.pack("<BI", code, case["trip_id"]).hex())
    return versions["firmware"]


if __name__ == "__main__":
    print(f"OK: {check()} board, BLE, Wi-Fi OTA and packet layouts")
