"""Read island height, thickness, and bedrock protection from saved chunks."""

from pathlib import Path

import matplotlib

matplotlib.use("Agg")
from matplotlib import font_manager, pyplot as plt
from matplotlib.colors import ListedColormap
from matplotlib.patches import Patch
import numpy as np

from read_terrain import chunks


LAB = Path(__file__).resolve().parent
ROOT = LAB.parents[2]
SERVER = LAB / "neoforge-server"
BOUNDS = ((-1552, -754), (-754, -400), (200, 530), (1400, 1710))
OLD_BOUNDS = ((-1552, -1150), *BOUNDS[1:])
NAMES = ("低空", "中层", "高空", "极高空")
SIDE = 512
HALF = SIDE // 2
POSITION = np.arange(4096, dtype=np.int64)


def material(name):
    if name == "minecraft:bedrock":
        return 2
    if name in {"minecraft:stone", "minecraft:dirt", "minecraft:grass_block", "minecraft:coarse_dirt",
                "minecraft:podzol", "minecraft:gravel", "minecraft:sand", "minecraft:snow_block",
                "minecraft:deepslate", "minecraft:tuff", "minecraft:calcite", "minecraft:basalt",
                "minecraft:andesite", "minecraft:granite", "minecraft:diorite", "minecraft:moss_block"} or name.endswith("_ore"):
        return 1
    return 0


def load(world, bands):
    known = np.zeros((SIDE, SIDE), dtype=bool)
    terrain = [np.zeros((hi - lo, SIDE, SIDE), dtype=np.uint8) for lo, hi in bands]
    for chunk in chunks(world):
        if chunk.get("Status") != "minecraft:full":
            continue
        x, z = chunk["xPos"] * 16 + HALF, chunk["zPos"] * 16 + HALF
        if not (0 <= x <= SIDE - 16 and 0 <= z <= SIDE - 16):
            continue
        known[z:z+16, x:x+16] = True
        for section in chunk.get("sections", ()):
            states = section.get("block_states")
            if not states:
                continue
            y = section["Y"] * 16
            intersections = [(i, max(y, lo), min(y + 16, hi)) for i, (lo, hi) in enumerate(bands) if y < hi and y + 16 > lo]
            if not intersections:
                continue
            palette = np.array([material(tag["Name"]) for tag in states["palette"]], dtype=np.uint8)
            if not palette.any():
                continue
            if "data" not in states:
                blocks = np.full((16, 16, 16), palette[0], dtype=np.uint8)
            else:
                bits = max(4, (len(palette) - 1).bit_length())
                per_word = 64 // bits
                words = np.asarray(states["data"], dtype=np.int64).view(np.uint64)
                indices = (words[POSITION // per_word] >> ((POSITION % per_word) * bits).astype(np.uint64)) & np.uint64((1 << bits) - 1)
                blocks = palette[indices].reshape((16, 16, 16))
            for index, lo, hi in intersections:
                offset = bands[index][0]
                terrain[index][lo-offset:hi-offset, z:z+16, x:x+16] = blocks[lo-y:hi-y]
    return known, terrain


old_known, old = load(SERVER / "worldgen-taper-generated", OLD_BOUNDS)
new_known, new = load(SERVER / "worldgen-bedrock-final-generated", BOUNDS)
common = old_known & new_known
assert common.any()
footprints = np.stack([section.any(axis=0) for section in new])
low_min = BOUNDS[0][0] + int(np.flatnonzero(new[0].any(axis=(1, 2)))[0])
overlaps = int((footprints.sum(axis=0) > 1).sum())
print("Shared columns:", int(common.sum()), "minimum low island Y:", low_min, "overlaps:", overlaps)
assert low_min >= -900 and overlaps == 0
for index, name in enumerate(NAMES):
    protected = (new[index] == 2).any(axis=0)
    total = int((footprints[index] & common).sum())
    guard = int((protected & footprints[index] & common).sum())
    before = int(np.count_nonzero(old[index], axis=0)[common].max())
    after = int(np.count_nonzero(new[index], axis=0)[common].max())
    print(name, "protected", guard, "/", total, "max thickness", before, "->", after)
    if guard != total:
        print("Unprotected columns", (np.argwhere(footprints[index] & common & ~protected)[:25] - HALF).tolist())

low = new[0]
score = np.count_nonzero(low, axis=(0, 2))
z = int(score.argmax())
profile = low[:, z]
active_y = np.flatnonzero(profile.any(axis=1))
active_x = np.flatnonzero(profile.any(axis=0))
left = max(0, int(active_x[0]) - 16)
right = min(SIDE, int(active_x[-1]) + 17)
bottom = min(-900, BOUNDS[0][0] + int(active_y[0]) - 12)
top = BOUNDS[0][0] + int(active_y[-1]) + 16
font = Path("C:/Windows/Fonts/msyh.ttc")
if font.exists():
    font_manager.fontManager.addfont(str(font))
    plt.rcParams["font.family"] = font_manager.FontProperties(fname=str(font)).get_name()
plt.rcParams["axes.unicode_minus"] = False
fig, ax = plt.subplots(figsize=(10, 4), layout="constrained")
palette = ListedColormap(["#eef2f7", "#5c8272", "#292a39"])
ax.imshow(profile[bottom-BOUNDS[0][0]:top-BOUNDS[0][0], left:right],
          extent=(left-HALF, right-HALF, bottom, top),
          cmap=palette, vmin=-.5, vmax=2.5, interpolation="none", origin="lower", aspect="equal")
ax.axhline(-900, linestyle="--", color="#ab5538", linewidth=1, label="低空岛高度下限 Y −900")
ax.legend(handles=[Patch(color="#292a39", label="基岩夹层"), ax.lines[0]], loc="lower right")
ax.set_title(f"低空岛实际 X/Y 截面 · Z = {z-HALF}")
ax.set_xlabel("X")
ax.set_ylabel("Minecraft 实际 Y")
fig.savefig(ROOT / "island-bedrock-section.png", dpi=150, bbox_inches="tight")
