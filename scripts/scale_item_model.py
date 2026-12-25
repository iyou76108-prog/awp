#!/usr/bin/env python3
"""Increase the held AWP display scale without changing the model geometry."""
import json
import sys
from pathlib import Path

root = Path(sys.argv[1] if len(sys.argv) > 1 else ".work/resource-pack")
model_path = root / "assets/awp/models/item/awp.json"
model = json.loads(model_path.read_text(encoding="utf-8"))

# Keep all 94 Blockbench elements and UV coordinates intact. Only item display transforms change.
expected_elements = 94
if len(model.get("elements", [])) != expected_elements:
    raise SystemExit(f"Unexpected model geometry: expected {expected_elements} elements")

display = model.setdefault("display", {})
scales = {
    "gui": [0.86, 0.86, 0.86],
    "ground": [0.63, 0.63, 0.63],
    "fixed": [0.84, 0.84, 0.84],
    "thirdperson_righthand": [0.92, 0.92, 0.92],
    "thirdperson_lefthand": [0.92, 0.92, 0.92],
    "firstperson_righthand": [1.28, 1.28, 1.28],
    "firstperson_lefthand": [1.28, 1.28, 1.28],
}
missing = [key for key in scales if key not in display]
if missing:
    raise SystemExit("Missing display transforms: " + ", ".join(missing))

for key, scale in scales.items():
    display[key]["scale"] = scale

model_path.write_text(json.dumps(model, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("AWP display scale updated: first-person 1.28x, third-person 0.92x; geometry untouched.")
