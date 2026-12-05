"""Project Overworld relief onto separated islands with enclosed lakes."""

import copy
import io
import json
import zipfile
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
LOW_CENTER = -768
BANDS = (("low", -768, -896, -420), ("middle", -48, -232, 320),
         ("high", 672, 488, 1048), ("extreme", 1440, 1256, 2032))
OLD_BAND_CENTERS = (OLD_LOW_CENTER, -614, 386, 1586)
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


def warped(name):
    return {"type": "minecraft:shifted_noise", "noise": name, "xz_scale": 1.0,
            "y_scale": 0.0, "shift_x": "island_test:warp_x",
            "shift_y": 0.0, "shift_z": "island_test:warp_z"}


def soft_min(first, second, width):
    difference = combine("add", first, combine("mul", -1.0, second))
    gap = combine("max", 0.0, combine("add", width, combine("mul", -1.0, {
        "type": "minecraft:abs", "argument": difference,
    })))
    correction = combine("mul", -.25 / width, {"type": "minecraft:square", "argument": gap})
    return combine("add", combine("min", first, second), correction)


shutil.copytree(SOURCE, PACK, dirs_exist_ok=True)
shutil.copytree(LAB / "resources", PACK, dirs_exist_ok=True)
dump(GEN / "noise" / "cell_seed.json", {"firstOctave": -6, "amplitudes": [1.0, .41]})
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

# A warped cell has a single airspace owner. Every island ends inside its cell
# or inside a separate lobe of a small cluster, leaving real gaps in the terrain.
for tier, (name, center, bottom, _) in enumerate(BANDS):
    cells = {"type": "island_test:island_cells", "seed": "island_test:cell_seed",
             "warp_x": "island_test:warp_x", "warp_z": "island_test:warp_z", "band": tier}
    rim = combine("add", .28, combine("mul", .24, noise("island_test:island_rim")))
    support = {"type": "minecraft:cache_2d", "argument":
               soft_min(cells, rim, .11)}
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


# Retain the local floor and island-relative heights for vanilla ore placement.
def height(anchor, center, bottom, top):
    if "absolute" in anchor:
        relative = center + round((anchor["absolute"] - 64) * .65)
    elif "above_bottom" in anchor:
        relative = center + round((anchor["above_bottom"] - 128) * .65)
    else:
        relative = top - anchor["below_top"]
    return {"absolute": max(bottom + 2, min(top - 1, relative))}


def scaled_ore(feature, center, bottom, top, rich):
    feature = copy.deepcopy(feature)
    for modifier in feature["placement"]:
        if modifier["type"] == "minecraft:height_range":
            provider = modifier["height"]
            if "min_inclusive" in provider:
                provider["min_inclusive"] = height(provider["min_inclusive"], center, bottom, top)
                provider["max_inclusive"] = height(provider["max_inclusive"], center, bottom, top)
                if provider["min_inclusive"] == provider["max_inclusive"]:
                    modifier["height"] = {"type": "minecraft:constant", "value": provider["min_inclusive"]}
        elif rich and modifier["type"] == "minecraft:count" and isinstance(modifier["count"], int):
            modifier["count"] = max(1, round(1.6 * modifier["count"]))
    return feature


def apply_overworld_features(vanilla):
    def vanilla_json(kind, name):
        return json.loads(vanilla.read(f"data/minecraft/worldgen/{kind}/{name}.json"))

    ore_ids = [ref for ref in vanilla_json("biome", "plains")["features"][6] if ref.startswith("minecraft:ore_")]
    ore_tiers = {}
    (GEN / "configured_carver").mkdir(exist_ok=True)
    cave_ids = []
    for name, center, bottom, _ in BANDS:
        cave = vanilla_json("configured_carver", "cave")
        config = cave["config"]
        config.update(probability=.17, yScale=.68,
                      lava_level={"absolute": -1791},
                      y={"type": "minecraft:uniform",
                         "min_inclusive": {"absolute": max(bottom+28, center-68)},
                         "max_inclusive": {"absolute": center+7}})
        dump(GEN / "configured_carver" / f"cave_{name}.json", cave)
        cave_ids.append(f"island_test:cave_{name}")

    for name, center, bottom, top in [("ground", GROUND, -1792, -1555),
                                     *((name, center, bottom, center+100) for name, center, bottom, _ in BANDS)]:
        chosen = []
        for ref in ore_ids:
            filename = ref.split(":")[1]
            feature = vanilla_json("placed_feature", filename)
            adjusted = scaled_ore(feature, center, bottom, top, name == "ground")
            dest = f"{name}_{filename}"
            dump(GEN / "placed_feature" / f"{dest}.json", adjusted)
            chosen.append(f"island_test:{dest}")
        ore_tiers[name] = chosen

    preset_path = GEN / "world_preset" / "terrain.json"
    preset = load(preset_path)
    entries = preset["dimensions"]["minecraft:overworld"]["generator"]["biome_source"]["biomes"]
    tiers = dict(zip((-.85, -.15, .55, 1.25), (x[0] for x in BANDS)))
    for entry in entries:
        name = entry["biome"].split(":")[1]
        path = GEN / "biome" / f"{name}.json"
        biome = load(path)
        features = [[] for _ in range(11)]
        tier = tiers.get(entry["parameters"]["depth"], "ground")
        features[6] = ore_tiers[tier]
        if tier != "ground":
            vanilla_name = {"upper_meadow": "meadow", "alpine_taiga": "grove", "windswept": "windswept_hills"}.get(name, name)
            base = vanilla_json("biome", vanilla_name)
            features[9] = [ref for ref in base["features"][9] if "lake" not in ref and "spring" not in ref]
            features[10] = base["features"][10]
            # Vanilla asks the source chunk's biome at Y=0 for carvers.
            biome["carvers"] = {"air": cave_ids}
            biome["spawners"]["creature"] = []
            biome["spawners"]["water_creature"] = []
            biome["spawners"]["water_ambient"] = []
        biome["features"] = features
        dump(path, biome)


settings_path = GEN / "noise_settings" / "terrain.json"
settings = load(settings_path)
router = settings["noise_router"]
for channel in ("temperature", "vegetation"):
    router[channel] = clamp(combine("mul", 1.3, {
        "type": "minecraft:shifted_noise", "noise": f"minecraft:{channel}",
        "xz_scale": .25, "y_scale": 0,
        "shift_x": "minecraft:shift_x", "shift_y": 0, "shift_z": "minecraft:shift_z",
    }), -2.0, 2.0)
height_channel = 1.25
ranges = [(-1792, -1000, -1.55)] + [
    (lo, item[3], key) for lo, item, key in zip((-1000, -420, 320, 1048), BANDS,
                                             (-.85, -.15, .55, 1.25))]
for lo, hi, key in reversed(ranges):
    height_channel = {"type": "minecraft:range_choice", "input": "minecraft:y",
                      "min_inclusive": lo, "max_exclusive": hi,
                      "when_in_range": key, "when_out_of_range": height_channel}
router["depth"] = height_channel

island_rules = settings["surface_rule"]["sequence"][1]["then_run"]["sequence"]
for rule in island_rules:
    if rule.get("if_true", {}).get("biome_is") == ["island_test:stony_peaks"]:
        floor = rule["then_run"]["sequence"][0]
        floor["then_run"] = {
            "type": "minecraft:condition",
            "if_true": {"type": "minecraft:noise_threshold", "noise": "minecraft:calcite",
                        "min_threshold": -.0125, "max_threshold": .0125},
            "then_run": floor["then_run"],
        }
        break
dump(settings_path, settings)

with zipfile.ZipFile(LAB / "minecraft-server-1.21.1.jar") as bundle:
    inner = bundle.read("META-INF/versions/1.21.1/server-1.21.1.jar")
    with zipfile.ZipFile(io.BytesIO(inner)) as vanilla:
        apply_overworld_features(vanilla)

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

station_biomes = sorted(f"island_test:{path.stem}" for path in (GEN / "biome").glob("*.json")
                        if path.stem not in ("test", "wastes"))
biome_tags = GEN.parent / "tags" / "worldgen" / "biome"
biome_tags.mkdir(parents=True, exist_ok=True)
dump(biome_tags / "station_islands.json", {"values": station_biomes})
for registry in ("structure", "structure_set", "template_pool"):
    (GEN / registry).mkdir(exist_ok=True)
dump(GEN / "template_pool" / "station_houses.json", {
    "fallback": "minecraft:empty",
    "elements": [
        {"weight": 1, "element": {
            "element_type": "minecraft:legacy_single_pool_element",
            "location": f"minecraft:village/plains/houses/plains_small_house_{number}",
            "projection": "rigid",
            "processors": "minecraft:mossify_10_percent",
        }}
        for number in (1, 2, 3, 4, 6, 7)
    ],
})
dump(GEN / "structure" / "station_village.json", {
    "type": "island_test:station_village",
    "biomes": "#island_test:station_islands",
    "step": "surface_structures",
    "spawn_overrides": {},
    "terrain_adaptation": "none",
    "start_pool": "minecraft:village/plains/town_centers",
})
dump(GEN / "structure_set" / "station_villages.json", {
    "structures": [{"structure": "island_test:station_village", "weight": 1}],
    "placement": {"type": "minecraft:random_spread", "spacing": 8, "separation": 5, "salt": 84361373},
})

for band, center, _, _ in BANDS:
    view = GEN.parent / "function" / f"{band}.mcfunction"
    view.write_text(f"gamemode spectator @s\ntp @s ~ {center+94} ~ 0 35\n", encoding="utf-8")
meta = load(PACK / "pack.mcmeta")
meta["pack"]["description"] = "Island worldgen 0.14.0 | Terrain fitted sky villages"
dump(PACK / "pack.mcmeta", meta)
print(PACK)
