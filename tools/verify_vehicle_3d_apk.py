"""Verify offline assets and compare each packed vertex, index and texture with its source."""
import array
from pathlib import Path
import hashlib
import json
import struct
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "preview/vehicle-3d"


def model_contents(data):
    magic, version, length, size, kind = struct.unpack_from("<4sIIII", data)
    assert (magic, version, length, kind) == (b"glTF", 2, len(data), 0x4E4F534A)
    doc = json.loads(data[20:20 + size])
    bin_size, bin_type = struct.unpack_from("<II", data, 20 + size)
    binary = memoryview(data)[28 + size:]
    assert bin_type == 0x004E4942 and len(binary) == bin_size
    assert len(doc["buffers"]) == 1 and "uri" not in doc["buffers"][0]
    assert 0 <= bin_size - doc["buffers"][0].pop("byteLength") < 4
    views = []
    for view in doc["bufferViews"]:
        start = view.pop("byteOffset", 0)
        end = start + view.pop("byteLength")
        assert view["buffer"] == 0 and start % 4 == 0 and start <= end <= bin_size
        views.append(binary[start:end])
    for item in doc["accessors"]:
        view = views[item["bufferView"]]
        offset = item.pop("byteOffset", 0)
        component = item["componentType"]
        stride = {5123: 2, 5125: 4, 5126: 4}[component]
        length = item["count"] * stride * {"VEC2": 2, "VEC3": 3, "SCALAR": 1}[item["type"]]
        assert offset % stride == 0 and offset + length <= len(view)
        values = view[offset:offset + length]
        if component == 5123:
            assert item["type"] == "SCALAR"
            # Compare 16-bit indices in their original 32-bit representation.
            indices = array.array("H")
            indices.frombytes(values)
            if sys.byteorder != "little":
                indices.byteswap()
            values = array.array("I", indices)
            if sys.byteorder != "little":
                values.byteswap()
            item["componentType"] = 5125
        item["digest"] = hashlib.sha256(values).digest()
    for image in doc.get("images", []):
        assert "uri" not in image
        image["digest"] = hashlib.sha256(views[image["bufferView"]]).digest()
    return doc


def verify(apk):
    files = ["app.html", "real-models.js", "vehicle-camera.mjs", "vehicle-plate.mjs", "vehicle-trim.mjs", "vehicle-tyres.mjs", "vehicle-brakes.mjs", "vehicle-finish.mjs", "vehicle-cn.mjs", "vendor/three.module.js", "vendor/GLTFLoader.js",
             "vendor/BufferGeometryUtils.js", "vendor/THREE-LICENSE.txt"]
    for model in ("zd8", "zc6"):
        files += [f"models/{model}/{name}" for name in ("vehicle.glb", "source.json", "original/license.txt")]
    with zipfile.ZipFile(apk) as archive:
        glyphs = "assets/license_plate_vector/glyphs.json"
        assert archive.read(glyphs) == (ROOT / "android_app/app/src/main" / glyphs).read_bytes(), glyphs
        prefix = "assets/vehicle-3d/"
        actual = {name[len(prefix):] for name in archive.namelist() if name.startswith(prefix) and not name.endswith("/")}
        assert actual == set(files), f"Unexpected or missing runtime assets: {actual ^ set(files)}"
        for name in files:
            data = archive.read(prefix + name)
            source = (SOURCE / name).read_bytes()
            if name.endswith(".glb"):
                assert model_contents(data) == model_contents(source), name
                print(f"{name}: {len(source):,} -> {len(data):,} bytes, identical geometry and textures")
            else:
                assert data == source, name
    print(f"PASS: {len(files)} matching assets, both self-contained GLBs, model attribution and Three.js license")


if __name__ == "__main__":
    verify(Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "android_app/app/build/outputs/apk/debug/app-debug.apk")
