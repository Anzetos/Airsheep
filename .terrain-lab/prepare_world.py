"""Prepare the datapack and local server settings for the terrain sample."""

import copy
import io
import json
import shutil
import zipfile
from pathlib import Path


LAB = Path(__file__).parent
WORLD = LAB.parent / "island-terrain-test"
PACK = WORLD / "datapacks" / "island-terrain-test"
NS = PACK / "data" / "island_test"
BOTTOM = -1792
HEIGHT = 3824
GROUND = -1664
SEED = 20261204


def dump(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def function(kind, **fields):
    return {"type": "minecraft:" + kind, **fields}


def combine(kind, *values):
    result = values[0]
    for value in values[1:]:
        result = function(kind, argument1=result, argument2=value)
    return result


def gradient(low, high, start, end):
    return function("y_clamped_gradient", from_y=low, to_y=high, from_value=start, to_value=end)


def noise(key, xz, y=0):
    return function("noise", noise=key, xz_scale=xz, y_scale=y)


def pick_height(low, high, inside):
    return function(
        "range_choice", input="minecraft:y", min_inclusive=low, max_exclusive=high,
        when_in_range=inside, when_out_of_range=-3.0,
    )


with zipfile.ZipFile(LAB / "minecraft-server-1.21.1.jar") as server_bundle:
    version_jar = next(name for name in server_bundle.namelist() if name.startswith("META-INF/versions/") and name.endswith(".jar"))
    with zipfile.ZipFile(io.BytesIO(server_bundle.read(version_jar))) as server:
        def vanilla(name):
            return json.loads(server.read("data/minecraft/" + name + ".json"))

        dimension = vanilla("dimension_type/overworld")
        settings = vanilla("worldgen/noise_settings/floating_islands")
        biome = vanilla("worldgen/biome/plains")
        preset = vanilla("worldgen/world_preset/normal")
        base_noise = vanilla("worldgen/density_function/end/base_3d_noise")

dump(PACK / "pack.mcmeta", {"pack": {"pack_format": 48, "description": "Island terrain test | solid ground + four altitude bands"}})
dimension.update(min_y=BOTTOM, height=HEIGHT, logical_height=HEIGHT)
dump(NS / "dimension_type" / "tall_overworld.json", dimension)
preset["dimensions"]["minecraft:overworld"] = {
    "type": "island_test:tall_overworld",
    "generator": {
        "type": "minecraft:noise", "biome_source": {"type": "minecraft:fixed", "biome": "island_test:test"},
        "settings": "island_test:terrain",
    },
}
dump(NS / "worldgen" / "world_preset" / "terrain.json", preset)

# Keep the upstream Sky World island silhouette and relocate its vertical gradients.
# Its Isekai coordinate wrapper is replaced by a vanilla blended-noise sampler.
upstream = json.loads((LAB / "sky-islands-upstream.json").read_text(encoding="utf-8"))
silhouette = upstream["argument"]["argument2"]["argument"]["argument"]


def relocate(node, delta, size, cutoff, root=True):
    if not isinstance(node, dict):
        return node
    kind = node.get("type")
    if kind == "isekai_api:scale_coord":
        return dict(base_noise, xz_scale=base_noise["xz_scale"] / size)
    if kind == "minecraft:y_clamped_gradient":
        return dict(node, from_y=node["from_y"] + delta, to_y=node["to_y"] + delta)
    result = {key: relocate(value, delta, size, cutoff, False) for key, value in node.items()}
    if root:
        result["argument1"] = cutoff
    return result


layers = [
    ("low", 300, 0.90, -0.120, 0.00),
    ("middle", 1050, 1.10, -0.155, 0.06),
    ("high", 2050, 1.25, -0.185, 0.10),
    ("extreme", 3250, 1.45, -0.205, 0.15),
]
references = []
for index, (name, relative, size, cutoff, masking) in enumerate(layers):
    center = GROUND + relative
    shape = relocate(copy.deepcopy(silhouette), center - 70, size, cutoff)
    if masking:
        # Sparse belts between island clusters, from a seeded horizontal noise field.
        mask = function("clamp", input=combine("mul", -masking, noise("minecraft:continentalness", 0.7)), min=0.0, max=masking)
        shape = combine("add", shape, mask)
    mask_id = "island_test:clusters_" + name
    dump(NS / "worldgen" / "noise" / f"clusters_{name}.json", {"firstOctave": -8, "amplitudes": [1.0, 0.6, 0.25]})
    footprint = combine("add", combine("mul", 1.8, noise(mask_id, 1.0)), -0.10 - index * 0.08)
    tapered = pick_height(center - 140, center + 235, combine("min", shape, footprint))
    dump(NS / "worldgen" / "density_function" / (name + ".json"), tapered)
    references.append("island_test:" + name)

ground = combine(
    "add",
    gradient(GROUND - 96, GROUND + 104, 1.55, -1.55),
    combine("mul", 0.78, noise("minecraft:continentalness", 1.1)),
    combine("mul", 0.47, noise("minecraft:erosion", 1.9)),
)
ground = pick_height(BOTTOM, GROUND + 106, ground)
dump(NS / "worldgen" / "density_function" / "ground.json", ground)

settings.update(
    noise={"min_y": BOTTOM, "height": HEIGHT, "size_horizontal": 2, "size_vertical": 2},
    sea_level=GROUND - 14,
    default_fluid={"Name": "minecraft:lava", "Properties": {"level": "0"}},
    aquifers_enabled=False,
    disable_mob_generation=True,
    legacy_random_source=False,
)
raw_density = combine("max", "island_test:ground", *references)
settings["noise_router"]["initial_density_without_jaggedness"] = raw_density
settings["noise_router"]["final_density"] = function("interpolated", argument=raw_density)


def block(name):
    return function("block", result_state={"Name": "minecraft:" + name})


def test(predicate, action):
    return function("condition", if_true=predicate, then_run=action)


def absolute_y(y):
    return function("y_above", anchor={"absolute": y}, surface_depth_multiplier=0, add_stone_depth=False)


def floor(depth):
    return function("stone_depth", offset=depth, add_surface_depth=False, secondary_depth_range=0, surface_type="floor")


settings["surface_rule"] = function(
    "sequence",
    sequence=[
        test(function("vertical_gradient", random_name="minecraft:bedrock_floor",
                      true_at_and_below={"above_bottom": 0}, false_at_and_above={"above_bottom": 4}), block("bedrock")),
        test(absolute_y(GROUND + 107), function("sequence", sequence=[
            test(floor(0), {"type": "minecraft:block", "result_state": {"Name": "minecraft:grass_block", "Properties": {"snowy": "false"}}}),
            test(floor(3), block("dirt")),
            block("stone"),
        ])),
        test(floor(0), block("basalt")),
        test(floor(3), block("blackstone")),
        block("deepslate"),
    ],
)
dump(NS / "worldgen" / "noise_settings" / "terrain.json", settings)
biome.update(features=[], carvers={}, spawners={key: [] for key in biome["spawners"]})
dump(NS / "worldgen" / "biome" / "test.json", biome)

viewpoints = {
    "surface": (0, GROUND + 102, 0, 0, 29),
    "low": (0, GROUND + 378, 0, 0, 18),
    "middle": (0, GROUND + 1128, 0, 0, 18),
    "high": (0, GROUND + 2128, 0, 0, 18),
    "extreme": (0, GROUND + 3328, 0, 0, 18),
}
for name, values in viewpoints.items():
    target = NS / "function" / f"{name}.mcfunction"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text("gamemode spectator @s\ntp @s " + " ".join(map(str, values)) + "\n", encoding="utf-8")
shutil.copy2(LAB / "sky-world-MIT.txt", PACK / "Sky-World-LICENSE.txt")

properties = {
    "level-seed": SEED, "level-type": "island_test:terrain", "gamemode": "spectator",
    "generate-structures": "false", "initial-enabled-packs": "vanilla,file/island-terrain-test",
    "difficulty": "peaceful", "server-ip": "127.0.0.1", "server-port": 25575,
    "view-distance": 4, "simulation-distance": 3, "spawn-protection": 0,
    "enable-status": "false", "motd": "Local island terrain test",
}
(LAB / "server.properties").write_text(
    "".join(f"{key}={value}\n" for key, value in properties.items()), encoding="ascii"
)
print(WORLD)
