"""Generate the preset and local biome palette from the installed vanilla data."""

import json

MOD = "sky_islands"
MIN_Y = -256
HEIGHT = 832

# Multiple native biome IDs can use the same palette. PlateAtlas keeps their original IDs.
PALETTES = {
    "plains": ("plains sunflower_plains meadow", "grass_block", "dirt", "andesite"),
    "forest": ("forest flower_forest birch_forest old_growth_birch_forest dark_forest windswept_forest", "grass_block", "dirt", "tuff"),
    "taiga": ("taiga old_growth_pine_taiga old_growth_spruce_taiga", "podzol", "coarse_dirt", "tuff"),
    "snowy_taiga": ("snowy_taiga grove", "snow_block", "dirt", "andesite"),
    "snowy_plains": ("snowy_plains ice_spikes snowy_slopes frozen_peaks", "snow_block", "dirt", "packed_ice"),
    "desert": ("desert", "sand", "sandstone", "sandstone"),
    "savanna": ("savanna savanna_plateau windswept_savanna", "grass_block", "coarse_dirt", "granite"),
    "badlands": ("badlands eroded_badlands wooded_badlands", "red_sand", "terracotta", "orange_terracotta"),
    "swamp": ("swamp", "grass_block", "mud", "tuff"),
    "mangrove_swamp": ("mangrove_swamp", "mud", "mud", "muddy_mangrove_roots"),
    "jungle": ("jungle sparse_jungle bamboo_jungle", "grass_block", "dirt", "moss_block"),
    "stony_peaks": ("stony_peaks jagged_peaks windswept_hills windswept_gravelly_hills", "stone", "andesite", "calcite"),
    "cherry_grove": ("cherry_grove", "grass_block", "dirt", "granite"),
    "mushroom_fields": ("mushroom_fields", "mycelium", "dirt", "tuff"),
    "beach": ("beach edge_beach", "sand", "sandstone", "sandstone"),
    "snowy_beach": ("snowy_beach edge_snowy_beach", "snow_block", "sandstone", "packed_ice"),
    "stony_shore": ("stony_shore edge_stony_shore", "gravel", "stone", "andesite"),
}


def namespaced(name):
    return f"minecraft:{name}"


def own(name):
    return f"{MOD}:{name}"


def block(name):
    return {"Name": namespaced(name)}


def rule(name):
    return {"type": "minecraft:block", "result_state": block(name)}


def seq(*children):
    return {"type": "minecraft:sequence", "sequence": children}


def when(test, child):
    return {"type": "minecraft:condition", "if_true": test, "then_run": child}


def biome(name, child):
    return when({"type": "minecraft:biome", "biome_is": [own(name)]}, child)


def depth(side, offset, child):
    return when({"type": "minecraft:stone_depth", "surface_type": side, "offset": offset,
                 "add_surface_depth": False, "secondary_depth_range": 0}, child)


def patch(threshold, name):
    return when({"type": "minecraft:noise_threshold", "noise": "minecraft:surface",
                 "min_threshold": threshold, "max_threshold": 20}, rule(name))


def write_data(vanilla, pack):
    def original(path):
        return json.loads(vanilla.read(f"data/minecraft/{path}.json"))

    def write(path, value):
        file = pack / f"data/{MOD}/{path}.json"
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    def make_biome(source, decorate):
        value = original(f"worldgen/biome/{source}")
        value["carvers"] = {}
        features = value["features"]
        value["features"] = [entries if decorate and i in (9, 10) else []
                             for i, entries in enumerate(features)]
        while len(value["features"]) <= 1:
            value["features"].append([])
        value["features"][1] = [own("beach_pebbles")]
        if not decorate:
            value["spawners"] = {}
            value["spawn_costs"] = {}
        return value

    mapping = {}
    surfaces = [
        biome("ground", seq(depth("floor", 3, seq(
            patch(.48, "basalt"), patch(.20, "blackstone"), patch(-.39, "netherrack"), rule("soul_soil"))),
            rule("netherrack"))),
        biome("satellite", seq(depth("floor", 0, seq(patch(.66, "emerald_ore"), patch(.05, "tuff"), rule("andesite"))),
                               depth("ceiling", 2, rule("tuff")))),
    ]
    for style, (native, top, soil, rock) in PALETTES.items():
        write(f"worldgen/biome/{style}", make_biome(style, True))
        for key in native.split():
            mapping[key] = own(style)
        surfaces.append(biome(style, seq(
            depth("floor", 0, rule(top)), depth("floor", 3, rule(soil)), depth("ceiling", 4, rule(rock)))))
    write("worldgen/biome/ground", make_biome("nether_wastes", False))
    write("worldgen/biome/air", make_biome("the_void", False))
    satellite = make_biome("stony_shore", False)
    while len(satellite["features"]) <= 6:
        satellite["features"].append([])
    satellite["features"][6] = [own("satellite_emerald")]
    write("worldgen/biome/satellite", satellite)
    mapping.update({name: own(name) for name in ("ground", "air", "satellite")})

    write("worldgen/configured_feature/beach_pebbles", {"type": own("beach_pebbles"), "config": {}})
    write("worldgen/placed_feature/beach_pebbles", {"feature": own("beach_pebbles"), "placement": []})
    write("worldgen/configured_feature/satellite_emerald", {
        "type": "minecraft:ore",
        "config": {"size": 4, "discard_chance_on_air_exposure": 0.0, "targets": [{
            "target": {"predicate_type": "minecraft:tag_match", "tag": "minecraft:stone_ore_replaceables"},
            "state": block("emerald_ore"),
        }]},
    })
    write("worldgen/placed_feature/satellite_emerald", {
        "feature": own("satellite_emerald"),
        "placement": [{"type": "minecraft:count", "count": 10}, {"type": "minecraft:in_square"},
                      {"type": "minecraft:height_range", "height": {"type": "minecraft:uniform",
                          "min_inclusive": {"absolute": 32}, "max_inclusive": {"absolute": 410}}},
                      {"type": "minecraft:biome"}],
    })

    native = original("worldgen/noise_settings/overworld")
    router = native["noise_router"]
    terrain = own("island_mass")
    shape = {"type": own("terrain"), "overworld": {"preset": "minecraft:overworld"}, "seed": own("layout_seed")}
    shape.update({key: router[key] for key in ("temperature", "vegetation", "continents", "erosion", "ridges")})
    write("worldgen/noise/layout_seed", {"firstOctave": -2, "amplitudes": [1, 1]})
    write("worldgen/density_function/island_mass", shape)
    native.update({
        "default_block": block("stone"), "default_fluid": block("air"), "sea_level": MIN_Y,
        "aquifers_enabled": False, "ore_veins_enabled": False, "spawn_target": [],
        "noise": {"min_y": MIN_Y, "height": HEIGHT, "size_horizontal": 1, "size_vertical": 1},
        "noise_router": {key: router[key] if key in ("temperature", "vegetation", "continents", "erosion", "ridges")
                         else terrain if key in ("depth", "final_density", "initial_density_without_jaggedness")
                         else 0.0 for key in router},
        "surface_rule": seq(*surfaces),
    })
    write("worldgen/noise_settings/islands", native)

    dimension = original("dimension_type/overworld")
    dimension.update({"min_y": MIN_Y, "height": HEIGHT, "logical_height": HEIGHT})
    write("dimension_type/sky", dimension)
    preset = original("worldgen/world_preset/normal")
    preset["dimensions"]["minecraft:overworld"] = {
        "type": own("sky"),
        "generator": {"type": "minecraft:noise", "settings": own("islands"),
                      "biome_source": {"type": own("surface"), "surfaces": mapping}},
    }
    write("worldgen/world_preset/islands", preset)
    path = pack / "data/minecraft/tags/worldgen/world_preset/normal.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps({"replace": False, "values": [own("islands")]}), encoding="utf-8")

    for locale, name in (("en_us", "Sky Islands"), ("zh_cn", "空岛地形")):
        path = pack / f"assets/{MOD}/lang/{locale}.json"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({"generator.sky_islands.islands": name}, ensure_ascii=False), encoding="utf-8")
