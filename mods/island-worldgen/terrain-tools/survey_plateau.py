"""Project actual saved terrain columns and compare altitude-band overlap."""

from pathlib import Path

import matplotlib

matplotlib.use("Agg")
from matplotlib import font_manager, pyplot as plt
from matplotlib.colors import ListedColormap
from matplotlib.patches import Patch
import numpy as np

from read_terrain import EMPTY, GROUND, LIQUIDS, chunks


LAB = Path(__file__).resolve().parent
ROOT = LAB.parents[2]
AFTER = LAB / "neoforge-server" / "worldgen-plateau-generated"
BEFORE = ROOT / "island-biome-test"
SIDE = 512
HALF = SIDE // 2
BANDS = ((107, 675), (675, 1550), (1550, 2650), (2650, 3600))
NAMES = ("低空", "中层", "高空", "极高空")
COLORS = ("#327a64", "#8d9f36", "#5585bf", "#9463ad")
positions = np.arange(4096, dtype=np.int64)


def solid_block(name):
    return name not in EMPTY | LIQUIDS and not name.endswith(("_leaves", "_log"))


def load_terrain(world):
    known = np.zeros((SIDE, SIDE), dtype=bool)
    occupied = np.zeros((len(BANDS), SIDE, SIDE), dtype=bool)
    profiles = [np.zeros((end - start, SIDE), dtype=bool) for start, end in BANDS]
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
            y = section["Y"] * 16 - GROUND
            bands = [(i, max(y, lo), min(y + 16, hi)) for i, (lo, hi) in enumerate(BANDS) if y < hi and y + 16 > lo]
            if not bands:
                continue
            solid = np.array([solid_block(entry["Name"]) for entry in states["palette"]])
            if not solid.any():
                continue
            if "data" not in states:
                blocks = np.full((16, 16, 16), solid[0], dtype=bool)
            else:
                bits = max(4, (len(solid) - 1).bit_length())
                per = 64 // bits
                words = np.asarray(states["data"], dtype=np.int64).view(np.uint64)
                indices = (words[positions // per] >> ((positions % per) * bits).astype(np.uint64)) & np.uint64((1 << bits) - 1)
                blocks = solid[indices].reshape((16, 16, 16))
            for i, lo, hi in bands:
                view = blocks[lo-y:hi-y]
                occupied[i, z:z+16, x:x+16] |= view.any(axis=0)
                profiles[i][lo-BANDS[i][0]:hi-BANDS[i][0], x:x+16] |= view.any(axis=1)
    return known, occupied, profiles


before_known, before_mask, _ = load_terrain(BEFORE)
after_known, after_mask, after_profiles = load_terrain(AFTER)
common = before_known & after_known
before_overlap = int((common & (before_mask.sum(axis=0) > 1)).sum())
after_overlap = int((common & (after_mask.sum(axis=0) > 1)).sum())
if not common.any() or not all(plane.any() for plane in after_mask):
    raise RuntimeError(f"Missing samples: common={common.sum()} layers={[int(p.sum()) for p in after_mask]}")
if after_overlap:
    raise RuntimeError(f"Altitude bands still overlap: {after_overlap} columns")

font = Path("C:/Windows/Fonts/msyh.ttc")
if font.exists():
    font_manager.fontManager.addfont(str(font))
    plt.rcParams["font.family"] = font_manager.FontProperties(fname=str(font)).get_name()
plt.rcParams["axes.unicode_minus"] = False
figure, axes = plt.subplots(3, 2, figsize=(10.4, 9.0), layout="constrained", gridspec_kw={"height_ratios": [3, 1.35, 1.35]})
figure.suptitle("空岛地形 0.2.0 · Minecraft 1.21.1 实际生成区块", fontsize=16)
palette = ListedColormap(["#edf0f4", *COLORS, "#bd4d42"])
for axis, mask, title, overlap in [(axes[0, 0], before_mask, "旧版俯视", before_overlap), (axes[0, 1], after_mask, "新版俯视", after_overlap)]:
    map_data = np.zeros((SIDE, SIDE), dtype=np.uint8)
    for index, plane in enumerate(mask, start=1):
        map_data[plane & common] = index
    map_data[common & (mask.sum(axis=0) > 1)] = 5
    axis.imshow(map_data, extent=(-HALF, HALF, HALF, -HALF), interpolation="none", cmap=palette, vmin=0, vmax=5)
    axis.set_title(f"{title} · {overlap:,} 列跨层重叠")
    axis.set_xlabel("X")
    axis.set_ylabel("Z")
axes[0, 1].legend(handles=[Patch(color=color, label=name) for color, name in zip(COLORS, NAMES)] + [
    Patch(color="#bd4d42", label="跨层重叠")
], loc="upper right", fontsize=7, framealpha=.92)
for index, axis in enumerate(axes.flat[2:]):
    profile = after_profiles[index]
    rows = np.flatnonzero(profile.any(axis=1))
    lo, hi = max(0, rows[0]-12), min(profile.shape[0], rows[-1]+13)
    axis.imshow(profile[lo:hi], extent=(-HALF, HALF, BANDS[index][0]+lo, BANDS[index][0]+hi),
                origin="lower", aspect="equal", interpolation="none", cmap=ListedColormap(["#edf0f4", COLORS[index]]))
    axis.set_title(f"{NAMES[index]} · 新版 X/Y 投影")
    axis.set_xlabel("X")
    axis.set_ylabel("相对地表标高")
figure.savefig(ROOT / "island-plateau-preview.png", dpi=150, bbox_inches="tight")
print(f"Common horizontal columns: {int(common.sum())}; overlaps: {before_overlap} -> {after_overlap}")
print("Columns per band:", [int(plane.sum()) for plane in after_mask])
print("Ground-relative extents:", [(int(np.flatnonzero(profile.any(axis=1))[0]) + BANDS[i][0],
                                   int(np.flatnonzero(profile.any(axis=1))[-1]) + BANDS[i][0])
                                  for i, profile in enumerate(after_profiles)])
