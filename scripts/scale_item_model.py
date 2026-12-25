#!/usr/bin/env python3
"""Make the AWP view model large enough to fill most of the player's arm."""
import json
import sys
from pathlib import Path

root = Path(sys.argv[1] if len(sys.argv) > 1 else ".work/resource-pack")
model_path = root / "assets/awp/models/item/awp.json"
model = json.loads(model_path.read_text(encoding="utf-8"))

# Keep Blockbench geometry and UVs intact; only change how the same rifle is displayed.
if len(model.get("elements", [])) != 94:
    raise SystemExit("Unexpected AWP geometry: expected the original 94 Blockbench elements")

display = model.setdefault("display", {})
scales = {
    "gui": [1.45, 1.45, 1.45],
    "ground": [0.90, 0.90, 0.90],
    "fixed": [1.60, 1.60, 1.60],
    "thirdperson_righthand": [1.15, 1.15, 1.15],
    "thirdperson_lefthand": [1.15, 1.15, 1.15],
    "firstperson_righthand": [3.00, 3.00, 3.00],
    "firstperson_lefthand": [3.00, 3.00, 3.00],
}
missing = [key for key in scales if key not in display]
if missing:
    raise SystemExit("Missing display transforms: " + ", ".join(missing))

for key, scale in scales.items():
    display[key]["scale"] = scale

model_path.write_text(json.dumps(model, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("AWP display size: 3.00x first-person, 1.15x third-person, 1.45x inventory; geometry unchanged.")
