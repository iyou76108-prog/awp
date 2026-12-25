#!/usr/bin/env python3
"""Increase the visible AWP item size without altering Blockbench geometry or UVs."""
import json
import sys
from pathlib import Path

root = Path(sys.argv[1] if len(sys.argv) > 1 else ".work/resource-pack")
model_path = root / "assets/awp/models/item/awp.json"
model = json.loads(model_path.read_text(encoding="utf-8"))

# Keep all source cubes and UV data intact. Enlarge only the display transform.
expected_elements = 94
if len(model.get("elements", [])) != expected_elements:
    raise SystemExit(f"Unexpected model geometry: expected {expected_elements} elements")

display = model.setdefault("display", {})
scales = {
    "gui": [1.15, 1.15, 1.15],
    "ground": [0.90, 0.90, 0.90],
    "fixed": [1.30, 1.30, 1.30],
    "thirdperson_righthand": [1.40, 1.40, 1.40],
    "thirdperson_lefthand": [1.40, 1.40, 1.40],
    "firstperson_righthand": [1.90, 1.90, 1.90],
    "firstperson_lefthand": [1.90, 1.90, 1.90],
}
missing = [key for key in scales if key not in display]
if missing:
    raise SystemExit("Missing display transforms: " + ", ".join(missing))

for key, scale in scales.items():
    display[key]["scale"] = scale

model_path.write_text(json.dumps(model, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("AWP display scale updated: first-person 1.90x, third-person 1.40x, GUI 1.15x; geometry untouched.")
