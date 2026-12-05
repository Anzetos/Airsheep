"""Map the biome at the highest solid block in each sampled 4 by 4 column."""

from collections import Counter
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
from matplotlib import font_manager, pyplot as plt
from matplotlib.colors import ListedColormap
from matplotlib.patches import Patch
import numpy as np

from read_terrain import BANDS, EMPTY, GROUND, LIQUIDS, chunks


WORLD = Path(__file__).resolve().parents[3] / "island-biome-test"
PACK = WORLD / "datapacks/island-terrain-test/data/island_test"
NO_TERRAIN = EMPTY | LIQUIDS
NAMES = {
    "wastes": ("熔岩荒地", "#64454e"),
    "meadow": ("低空草甸", "#8cba50"),
    "plains": ("平原", "#bad45b"),
    "forest": ("橡木林", "#408249"),
    "desert": ("沙漠", "#dfb56b"),
    "taiga": ("针叶林", "#34736f"),
    "upper_meadow": ("中层草甸", "#a5c85b"),
    "birch_forest": ("白桦林", "#3ca162"),
    "snowy_slopes": ("雪坡", "#b4d5ed"),
    "alpine_taiga": ("雪地针叶林", "#558b9c"),
    "windswept": ("风袭丘陵", "#929069"),
    "frozen_peaks": ("冰峰", "#72b8e3"),
    "stony_peaks": ("石峰", "#aaa7a0"),
}


def packed_name(data, pos, min_bits, key=None):
    palette = data["palette"]
    if len(palette) == 1:
        entry = palette[0]
    else:
        bits = max(min_bits, (len(palette) - 1).bit_length())
        per_word = 64 // bits
        word = data["data"][pos // per_word]
        entry = palette[(word >> (pos % per_word * bits)) & ((1 << bits) - 1)]
    return entry if key is None else entry[key]


tops = [{} for _ in BANDS]
tree_chunks = [set() for _ in BANDS]
chunk_count = 0
for chunk in chunks(WORLD):
    if chunk["Status"] != "minecraft:full":
        continue
    chunk_count += 1
    x = chunk["xPos"] * 4
    z = chunk["zPos"] * 4
    for section in chunk.get("sections", ()):
        states = section.get("block_states")
        if not states or all(entry["Name"] in NO_TERRAIN for entry in states["palette"]):
            continue
        y = 16 * section["Y"] - GROUND
        for index, (low, high) in enumerate(BANDS):
            start = max(low - y, 0)
            stop = min(high - y, 16)
            if stop <= start:
                continue
            if any(entry["Name"].endswith("_log") for entry in states["palette"]):
                tree_chunks[index].add((x, z))
            for dz in range(4):
                for dx in range(4):
                    for dy in range(stop - 1, start - 1, -1):
                        pos = dy * 256 + (4 * dz + 2) * 16 + 4 * dx + 2
                        block = packed_name(states, pos, 4, "Name")
                        if block in NO_TERRAIN or block.endswith(("_leaves", "_log")):
                            continue
                        key = (x + dx, z + dz)
                        if key not in tops[index] or y + dy > tops[index][key][0]:
                            biome = packed_name(section["biomes"], dy // 4 * 16 + dz * 4 + dx, 1)
                            tops[index][key] = (y + dy, biome.split(":", 1)[1])
                        break

if chunk_count == 0 or any(not band for band in tops):
    raise RuntimeError(f"Incomplete sample: {chunk_count} chunks; {[len(band) for band in tops]}")

font = Path("C:/Windows/Fonts/msyh.ttc")
if font.exists():
    font_manager.fontManager.addfont(str(font))
    plt.rcParams["font.family"] = font_manager.FontProperties(fname=str(font)).get_name()
plt.rcParams["axes.unicode_minus"] = False
minimum_x = min(x for band in tops for x, _ in band)
minimum_z = min(z for band in tops for _, z in band)
maximum_x = max(x for band in tops for x, _ in band)
maximum_z = max(z for band in tops for _, z in band)
extent = [4 * minimum_x, 4 * (maximum_x + 1), 4 * (maximum_z + 1), 4 * minimum_z]
names = list(NAMES)
palette = ListedColormap(["#eef1f4"] + [NAMES[name][1] for name in names])
figure, axes = plt.subplots(2, 3, figsize=(11.6, 7.4), layout="constrained")
figure.suptitle("Minecraft 1.21.1 空岛群系 · 实际生成区块", fontsize=17)
for index, (axis, layer, command) in enumerate(zip(
    axes.flat, ("地表", "低空", "中层", "高空", "极高空"), ("surface", "low", "middle", "high", "extreme")
)):
    band = tops[index]
    values = np.zeros((maximum_z-minimum_z+1, maximum_x-minimum_x+1), dtype=np.uint8)
    placements = Counter(biome for _, biome in band.values())
    for (x, z), (_, biome) in band.items():
        if biome in NAMES:
            values[z-minimum_z, x-minimum_x] = names.index(biome) + 1
    axis.imshow(values, extent=extent, cmap=palette, interpolation="none", vmin=-.5, vmax=len(names)+.5)
    axis.set_title(layer, fontsize=12)
    axis.set_xlabel("X")
    axis.set_ylabel("Z")
    places = [Patch(color=NAMES[name][1], label=NAMES[name][0]) for name in names if name in placements]
    axis.legend(handles=places, loc="upper right", fontsize=7, framealpha=.88)
    chosen = [(x, z, y) for (x, z), (y, _) in band.items()]
    x, z, y = min(chosen, key=lambda p: p[0] ** 2 + p[1] ** 2)
    camera = PACK / "function" / f"{command}.mcfunction"
    camera.write_text(f"gamemode spectator @s\ntp @s {x*4+2} {GROUND+y+65} {z*4+2} 0 35\n", encoding="utf-8")
    print(layer, dict(placements))
axes.flat[5].axis("off")
axes.flat[5].text(.04,.78,"颜色表示各层最高实体方块\n所在的生物群系。\n每格取样 4 × 4 格。\n灰色表示该高度带没有岛体。",va="top",fontsize=11,linespacing=1.6)
figure.savefig(WORLD.parent / "island-biome-preview.png", dpi=145, bbox_inches="tight")
print(f"Full chunks: {chunk_count}")
print("Chunks with tree palettes by band:", [len(band) for band in tree_chunks])
