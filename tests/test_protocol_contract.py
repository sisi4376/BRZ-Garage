"""Exercise the checked-in device contract with the firmware's actual wire offsets."""
import json
import re
import runpy
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class ProtocolContractTest(unittest.TestCase):
    def test_project_contract(self):
        runpy.run_path(str(ROOT / "scripts/check_protocol.py"))["check"]()

    def test_binary_layouts(self):
        def read_json(name):
            return json.loads((ROOT / name).read_text(encoding="utf-8"))

        project = ROOT / read_json("config/project.json")["idf_project"]
        source = (project / "main/bsp_obd_dsp/racechrono_ble_diy.c").read_text(encoding="utf-8")
        versions = read_json("protocol/compatibility.json")
        packets = read_json("protocol/schemas/packets.json")
        self.assertEqual(set(packets), {"trip_data", "vehicle_state"})
        for name, packet in packets.items():
            with self.subTest(packet=name):
                self.assertEqual(packet["version"], versions[name]["version"])
                body = source.split(f" build_{name}_wire(", 1)[1].split("\n}", 1)[0]
                writes = [(int(offset), int(bits)) for bits, offset in re.findall(
                    r"put_le(\d+)\((?:b \+ |&s_trip_data_value\[)(\d+)", body)]
                position = 0
                declared = []
                for offset, kind, field in packet["fields"]:
                    self.assertEqual(offset, position, field)
                    self.assertIn(kind, {"u8", "u16", "i16", "u32", "u64"})
                    width = int(kind[1:])
                    position += width // 8
                    if width > 8 and field != "reserved":
                        declared.append((offset, width))
                self.assertEqual(position, versions[name]["bytes"])
                self.assertEqual(declared, writes)
                self.assertEqual(packet["fields"][-1], [position - 2, "u16", "crc16"])


if __name__ == "__main__":
    unittest.main()
