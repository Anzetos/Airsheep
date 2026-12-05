"""Extend the test preset with height-aware vanilla multi-noise biomes."""

import io
import json
import shutil
import zipfile
from pathlib import Path


LAB = Path(__file__).parent
WORKSPACE = LAB.parent
WORLD = WORKSPACE / "island-biome-test"
PACK = WORLD / "datapacks" / "island-terrain-test"
NS = PACK / "data" / "island_test"
GEN = NS / "worldgen"
GROUND = -1664


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def dump(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def density(kind, **fields):
    return {"type": "minecraft:" + kind, **fields}


def extent(minimum, maximum):
    return [minimum, maximum]


def condition(predicate, rule):
    return density("condition", if_true=predicate, then_run=rule)


def biome_rule(name, surface, under):
    return condition(density("biome", biome_is=["island_test:" + name]), density(
        "sequence", sequence=[condition(floor(0), block(surface)), condition(floor(3), block(under))]
    ))


def floor(depth):
    return density("stone_depth", offset=depth, add_surface_depth=False, secondary_depth_range=0, surface_type="floor")


def block(name):
    return density("block", result_state={"Name": "minecraft:" + name})


if PACK.exists():
    raise RuntimeError("Biome test already exists")
shutil.copytree(WORKSPACE / "island-terrain-test/datapacks/island-terrain-test", PACK)
dump(PACK / "pack.mcmeta", {"pack": {"pack_format": 48, "description": "Island terrain test | multi-noise biomes in four altitude bands"}})

layers = [
    (-1792, GROUND + 107, -1.55, None, [
        ("wastes", "basalt_deltas", (-2, 2), (-2, 2), None, None, None),
    ]),
    (GROUND + 107, GROUND + 675, -.85, 300, [
        ("meadow", "meadow", (-2, -.15), (-2, .40), "flower_default", "grass_block", "dirt"),
        ("plains", "plains", (-.15, .48), (-2, .40), "flower_default", "grass_block", "dirt"),
        ("forest", "forest", (-2, .48), (.40, 2), "oak", "grass_block", "dirt"),
        ("desert", "desert", (.48, 2), (-2, 2), "patch_dead_bush", "sand", "sandstone"),
    ]),
    (GROUND + 675, GROUND + 1550, -.15, 1050, [
        ("taiga", "taiga", (-2, -.18), (-2, 2), "spruce", "podzol", "dirt"),
        ("upper_meadow", "meadow", (-.18, 2), (-2, .04), "flower_default", "grass_block", "dirt"),
        ("birch_forest", "birch_forest", (-.18, 2), (.04, 2), "birch", "grass_block", "dirt"),
    ]),
    (GROUND + 1550, GROUND + 2650, .55, 2050, [
        ("snowy_slopes", "snowy_slopes", (-2, -.10), (-2, 2), None, "snow_block", "stone"),
        ("alpine_taiga", "grove", (-.10, 2), (.10, 2), "spruce", "snow_block", "dirt"),
        ("windswept", "windswept_hills", (-.10, 2), (-2, .10), "pine", "gravel", "stone"),
    ]),
    (GROUND + 2650, 2032, 1.25, 3250, [
        ("frozen_peaks", "frozen_peaks", (-2, .12), (-2, 2), None, "snow_block", "packed_ice"),
        ("stony_peaks", "stony_peaks", (.12, 2), (-2, 2), None, "calcite", "stone"),
    ]),
]

noise_entries = []
surface_rules = []
with zipfile.ZipFile(LAB / "minecraft-server-1.21.1.jar") as bundle:
    inner = bundle.read("META-INF/versions/1.21.1/server-1.21.1.jar")
    with zipfile.ZipFile(io.BytesIO(inner)) as vanilla:
        for _, _, altitude_key, center, biomes in layers:
            for name, base, temperature, humidity, decoration, surface, soil in biomes:
                noise_entries.append({
                    "biome": "island_test:" + name,
                    "parameters": {
                        "temperature": extent(*temperature),
                        "humidity": extent(*humidity),
                        "continentalness": extent(-2, 2),
                        "erosion": extent(-2, 2),
                        "weirdness": extent(-2, 2),
                        "depth": altitude_key,
                        "offset": 0,
                    },
                })
                biome = json.loads(vanilla.read(f"data/minecraft/worldgen/biome/{base}.json"))
                biome["carvers"] = {}
                biome["features"] = []
                if decoration is not None:
                    position = GROUND + center
                    dump(GEN / "placed_feature" / f"decorate_{name}.json", {
                        "feature": "minecraft:" + decoration,
                        "placement": [
                            density("count", count=14),
                            density("in_square"),
                            density("height_range", height={
                                "type": "minecraft:uniform",
                                "min_inclusive": {"absolute": position - 30},
                                "max_inclusive": {"absolute": position + 175},
                            }),
                            density("environment_scan", direction_of_search="down", max_steps=24,
                                    target_condition=density("solid"),
                                    allowed_search_condition=density("matching_blocks",
                                                                     blocks=["minecraft:air", "minecraft:cave_air"])),
                            density("random_offset", xz_spread=0, y_spread=1),
                            density("biome"),
                        ],
                    })
                    biome["features"] = [[] for _ in range(9)] + [["island_test:decorate_" + name]]
                dump(GEN / "biome" / f"{name}.json", biome)
                if surface is not None:
                    surface_rules.append(biome_rule(name, surface, soil))

for key, first_octave in [("climate_temperature", -7), ("climate_humidity", -8)]:
    dump(GEN / "noise" / f"{key}.json", {"firstOctave": first_octave, "amplitudes": [1.0, 0.45]})

settings_path = GEN / "noise_settings" / "terrain.json"
settings = load(settings_path)
router = settings["noise_router"]
for key, noise_name in [("temperature", "climate_temperature"), ("vegetation", "climate_humidity")]:
    router[key] = density("clamp", input=density(
        "mul", argument1=1.85, argument2=density("noise", noise="island_test:" + noise_name, xz_scale=1.0, y_scale=0.0)
    ), min=-2.0, max=2.0)
height_channel = 1.25
for low, high, value, _, _ in reversed(layers):
    height_channel = density("range_choice", input="minecraft:y", min_inclusive=low, max_exclusive=high,
                             when_in_range=value, when_out_of_range=height_channel)
router["depth"] = height_channel
island_rules = settings["surface_rule"]["sequence"][1]["then_run"]["sequence"]
island_rules[0:0] = surface_rules
dump(settings_path, settings)

preset_path = GEN / "world_preset" / "terrain.json"
preset = load(preset_path)
preset["dimensions"]["minecraft:overworld"]["generator"]["biome_source"] = density("multi_noise", biomes=noise_entries)
dump(preset_path, preset)
print(WORLD)
