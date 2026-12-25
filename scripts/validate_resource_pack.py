#!/usr/bin/env python3
"""Structural validation for the Minecraft 1.21.11 AWP resource pack."""
import json
import math
import struct
import sys
from pathlib import Path

root = Path(sys.argv[1] if len(sys.argv) > 1 else "resource-pack")
errors = []

def require(condition, message):
    if not condition:
        errors.append(message)

def read_json(path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception as exc:
        errors.append(f"{path}: invalid JSON ({exc})")
        return {}

meta = read_json(root / "pack.mcmeta").get("pack", {})
require(meta.get("min_format") == [75, 0], "pack.mcmeta min_format must be [75, 0] for Java 1.21.11")
require(meta.get("max_format") == [75, 0], "pack.mcmeta max_format must be [75, 0] for Java 1.21.11")

item_def = read_json(root / "assets/awp/items/awp.json")
model_id = item_def.get("model", {}).get("model")
require(item_def.get("model", {}).get("type") == "minecraft:model", "item definition must use minecraft:model")
require(model_id == "awp:item/awp", "item definition must point to awp:item/awp")

model = read_json(root / "assets/awp/models/item/awp.json")
require(len(model.get("elements", [])) == 94, "expected the 94 Blockbench model cubes")
display = model.get("display", {})
expected_scales = {
    "gui": [1.45, 1.45, 1.45],
    "ground": [0.90, 0.90, 0.90],
    "fixed": [1.60, 1.60, 1.60],
    "thirdperson_righthand": [2.40, 2.40, 2.40],
    "thirdperson_lefthand": [2.40, 2.40, 2.40],
    "firstperson_righthand": [3.00, 3.00, 3.00],
    "firstperson_lefthand": [3.00, 3.00, 3.00],
}
for transform, expected_scale in expected_scales.items():
    require(display.get(transform, {}).get("scale") == expected_scale,
            f"{transform} must use display scale {expected_scale}")

textures = model.get("textures", {})
for key, value in textures.items():
    if not isinstance(value, str) or not value.startswith("awp:item/"):
        errors.append(f"unexpected texture mapping {key}: {value!r}")
        continue
    texture_file = root / "assets/awp/textures/item" / (value.split(":", 1)[1].removeprefix("item/") + ".png")
    require(texture_file.is_file(), f"missing model texture: {texture_file}")

for index, element in enumerate(model.get("elements", [])):
    for field in ("from", "to"):
        coords = element.get(field, [])
        require(len(coords) == 3 and all(isinstance(v, (int, float)) and math.isfinite(v) for v in coords),
                f"element {index}: invalid {field} coordinates")
    for face_name, face in element.get("faces", {}).items():
        require(face.get("texture") in textures or str(face.get("texture", "")).startswith("#"),
                f"element {index} face {face_name}: unknown texture reference")
        uv = face.get("uv", [])
        require(len(uv) == 4 and all(isinstance(v, (int, float)) and math.isfinite(v) for v in uv),
                f"element {index} face {face_name}: invalid UV")

texture = root / "assets/awp/textures/item/atlas.png"
require(texture.is_file(), "missing assets/awp/textures/item/atlas.png")
if texture.is_file():
    data = texture.read_bytes()
    png_signature = bytes([137, 80, 78, 71, 13, 10, 26, 10])
    require(data[:8] == png_signature, "atlas.png is not a PNG")
    if data[:8] == png_signature and len(data) >= 24:
        width, height = struct.unpack(">II", data[16:24])
        require((width, height) == (256, 64), f"expected 256x64 atlas, found {width}x{height}")

if errors:
    print("RESOURCE PACK VALIDATION FAILED:")
    for error in errors:
        print(f" - {error}")
    sys.exit(1)

print(f"RESOURCE PACK OK: Java 1.21.11 format 75.0; {len(model.get('elements', []))} model elements; 256x64 PNG.")
