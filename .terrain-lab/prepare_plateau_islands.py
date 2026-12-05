"""Project Overworld relief onto separated islands with enclosed lakes."""

import json
import shutil
from pathlib import Path


LAB = Path(__file__).parent
ROOT = LAB.parent
SOURCE = ROOT / "island-biome-test" / "datapacks" / "island-terrain-test"
PREVIEW_WORLD = LAB / "neoforge-server" / "worldgen-contours-preview"
PACK = PREVIEW_WORLD / "datapacks" / "island-terrain-test"
GEN = PACK / "data" / "island_test" / "worldgen"
GROUND = -1664
OLD_LOW_CENTER = GROUND + 300
LOW_CENTER = -788
LOW_FLOOR = -896


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def dump(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def combine(op, first, second):
    return {"type": "minecraft:" + op, "argument1": first, "argument2": second}


def noise(name, horizontal=1.0, vertical=0.0):
    return {"type": "minecraft:noise", "noise": name, "xz_scale": horizontal, "y_scale": vertical}


def ramp(start, end, lower, upper):
    return {"type": "minecraft:y_clamped_gradient", "from_y": start, "to_y": end,
            "from_value": lower, "to_value": upper}


def clamp(value, lower, upper):
    return {"type": "minecraft:clamp", "input": value, "min": lower, "max": upper}


def warped(name, dx=0.0, dz=0.0):
    return {"type": "minecraft:shifted_noise", "noise": name, "xz_scale": 1.0,
            "y_scale": 0.0, "shift_x": combine("add", "island_test:warp_x", dx),
            "shift_y": 0.0, "shift_z": combine("add", "island_test:warp_z", dz)}


def soft_min(first, second, width):
    difference = combine("add", first, combine("mul", -1.0, second))
    gap = combine("max", 0.0, combine("add", width, combine("mul", -1.0, {
        "type": "minecraft:abs", "argument": difference,
    })))
    correction = combine("mul", -.25 / width, {"type": "minecraft:square", "argument": gap})
    return combine("add", combine("min", first, second), correction)


shutil.copytree(SOURCE, PACK, dirs_exist_ok=True)
shutil.copytree(LAB / "resources", PACK, dirs_exist_ok=True)
for name in ["ownership_a", "ownership_b"]:
    dump(GEN / "noise" / (name + ".json"), {"firstOctave": -9, "amplitudes": [1.0, .10]})
for axis in ("x", "z"):
    key = f"warp_{axis}"
    dump(GEN / "noise" / f"{key}.json", {"firstOctave": -7, "amplitudes": [1.0, .37, .12]})
    dump(GEN / "density_function" / f"{key}.json", {"type": "minecraft:cache_2d", "argument":
         combine("mul", 54.0, noise(f"island_test:{key}"))})
dump(GEN / "noise" / "island_rim.json", {"firstOctave": -6, "amplitudes": [1.0, .52, .25]})
dump(GEN / "noise" / "island_relief.json", {"firstOctave": -6, "amplitudes": [1.0, .40]})
dump(GEN / "noise" / "island_weathering.json", {"firstOctave": -3, "amplitudes": [1.0, .40]})
dump(GEN / "noise" / "island_hills.json", {"firstOctave": -6, "amplitudes": [1.0, .47, .22]})
dump(GEN / "noise" / "lake_hollows.json", {"firstOctave": -5, "amplitudes": [1.0, .31]})
dump(GEN / "noise" / "slope_variation.json", {"firstOctave": -5, "amplitudes": [1.0, .48, .18]})

# The vanilla offset spline combines continentalness, erosion and peaks/valleys.
# The river-shaped part of its horizontal climate signal is reduced to a shallow valley.
native_relief = clamp(combine("mul", 116.0, combine("add", .54, "minecraft:overworld/offset")), 0.0, 62.0)
river_distance = {"type": "minecraft:abs", "argument": "minecraft:overworld/ridges"}
valley = clamp(combine("add", 1.0, combine("mul", -13.0, river_distance)), 0.0, 1.0)
hill_detail = combine("mul", 12.0, warped("island_test:island_hills"))
lowland = clamp(combine("add", 1.35, combine("mul", -.045, native_relief)), 0.0, 1.0)
local_hollows = clamp(combine("mul", 4.0, combine("add", -.23, noise("island_test:lake_hollows"))), 0.0, 1.0)
basins = combine("mul", -10.0, combine("mul", lowland, local_hollows))
relief_height = {"type": "minecraft:cache_2d", "argument":
                 combine("add", native_relief,
                         combine("add", hill_detail, combine("add", basins, combine("mul", -5.0, valley))))}
slope_variation = {"type": "minecraft:cache_2d", "argument": warped("island_test:slope_variation")}

# Opposing signs divide the horizontal plane among altitude bands.
# The clearance is inside final density so interpolation preserves separation.
layers = [
    ("low", LOW_CENTER - GROUND, 1, 1, -8, .32),
    ("middle", 1050, -1, 1, -8, .27),
    ("high", 2050, 1, -1, -9, .25),
    ("extreme", 3250, -1, -1, -9, .19),
]
for name, mark, sign_a, sign_b, octave, coverage in layers:
    center = GROUND + mark
    footprint_key = f"island_test:clusters_{name}"
    dump(GEN / "noise" / f"clusters_{name}.json", {"firstOctave": octave, "amplitudes": [1.0, .23]})
    # Sample short bridges in three directions, in the same warped coordinates as the shoreline.
    clusters = warped(footprint_key)
    for dx, dz in ((43.0, 14.0), (9.0, 44.0), (-34.0, 29.0)):
        bridge = combine("min", warped(footprint_key, dx, dz), warped(footprint_key, -dx, -dz))
        clusters = combine("max", clusters, combine("add", -.025, bridge))
    footprint = combine("add", coverage, combine("mul", .83, clusters))
    footprint = combine("add", footprint, combine("mul", .11, noise("island_test:island_rim")))
    relief = combine("mul", .07, noise("island_test:island_relief"))
    clearance_a = combine("add", -.105, combine("mul", 1.5 * sign_a, warped("island_test:ownership_a")))
    clearance_b = combine("add", -.105, combine("mul", 1.5 * sign_b, warped("island_test:ownership_b")))
    # Include the ownership edges in support before carving the vertical profile.
    # If an island reaches one of these edges, the same taper forms a thin rim.
    ownership = soft_min(clearance_a, clearance_b, .11)
    support = {"type": "minecraft:cache_2d", "argument":
               soft_min(combine("add", footprint, relief), ownership, .12)}
    bottom = LOW_FLOOR if name == "low" else center - 152
    shoulder = ramp(center - 32, center - 1, .20, 0.0)
    deep_core = ramp(bottom + 5, center - 32, 1.08, 0.0)
    # Fade the relief to the rim: high country rises from an island's own base.
    shoulder_width = combine("add", 5.2, combine("mul", 2.8, slope_variation))
    interior = clamp(combine("mul", shoulder_width, support), 0.0, 1.0)
    surface = combine("mul", interior, relief_height)
    above_surface = combine("add", ramp(center - 30, center + 100, -30.0, 100.0),
                            combine("mul", -1.0, surface))
    crown_slope = combine("add", .075, combine("mul", .035, slope_variation))
    crown = clamp(combine("mul", crown_slope, above_surface), 0.0, 1.7)
    taper = combine("add", combine("add", shoulder, deep_core), crown)
    chips = {"type": "minecraft:abs", "argument": noise("island_test:island_weathering", 1.0, .6)}
    erosion = combine("mul", .055, chips)
    body = combine("add", support, combine("mul", -1.0, combine("add", taper, erosion)))
    dump(GEN / "density_function" / f"{name}.json", {
        "type": "minecraft:range_choice",
        "input": "minecraft:y",
        "min_inclusive": bottom,
        "max_exclusive": center + 100,
        "when_in_range": body,
        "when_out_of_range": -3.0,
    })

for path in (GEN / "placed_feature").glob("decorate_*.json"):
    feature = load(path)
    for modifier in feature["placement"]:
        if modifier["type"] == "minecraft:count":
            modifier["count"] = 8
        if modifier["type"] == "minecraft:height_range":
            center = modifier["height"]["min_inclusive"]["absolute"] + 30
            if center == OLD_LOW_CENTER:
                center = LOW_CENTER
            modifier["height"]["min_inclusive"]["absolute"] = center - 15
            modifier["height"]["max_inclusive"]["absolute"] = center + 100
    dump(path, feature)

settings_path = GEN / "noise_settings" / "terrain.json"
settings = load(settings_path)
height_channel = settings["noise_router"]["depth"]["when_out_of_range"]
height_channel["max_exclusive"] = -683
height_channel["when_out_of_range"]["min_inclusive"] = -683
dump(settings_path, settings)

for registry in ("configured_feature", "placed_feature"):
    (GEN / registry).mkdir(exist_ok=True)
for feature in ("island_shell", "island_lake"):
    key = f"island_test:{feature}"
    dump(GEN / "configured_feature" / f"{feature}.json", {"type": key, "config": {}})
    dump(GEN / "placed_feature" / f"{feature}.json", {"feature": key, "placement": []})
for path in (GEN / "biome").glob("*.json"):
    if path.stem == "wastes":
        continue
    biome = load(path)
    # Add the shell at top-layer modification, after vegetation has placed any roots.
    biome["features"].extend([[] for _ in range(11 - len(biome["features"]))])
    biome["features"][1].append("island_test:island_lake")
    biome["features"][10].append("island_test:island_shell")
    dump(path, biome)

low_view = GEN.parent / "function" / "low.mcfunction"
low_view.write_text("gamemode spectator @s\ntp @s ~ -694 ~ 0 35\n", encoding="utf-8")
meta = load(PACK / "pack.mcmeta")
meta["pack"]["description"] = "Island worldgen 0.9.0 | Warped shorelines and varied slopes"
dump(PACK / "pack.mcmeta", meta)
print(PACK)
