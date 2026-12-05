"""Compare exact X/Y cuts through generated 0.2.0 and 0.3.0 islands."""

from pathlib import Path

import matplotlib

matplotlib.use("Agg")
from matplotlib import font_manager, pyplot as plt
from matplotlib.colors import ListedColormap
import numpy as np

from read_terrain import EMPTY, GROUND, LIQUIDS, chunks


LAB = Path(__file__).resolve().parent
ROOT = LAB.parents[2]
SERVER = LAB / "neoforge-server"
SIDE = 512
HALF = SIDE // 2
CENTERS = (300, 1050, 2050, 3250)
NAMES = ("低空", "中层", "高空", "极高空")
BOTTOM, TOP = -116, 38
positions = np.arange(4096, dtype=np.int64)


def load(world):
    loaded = np.zeros((SIDE, SIDE), dtype=bool)
    terrain = [np.zeros((TOP - BOTTOM, SIDE, SIDE), dtype=bool) for _ in CENTERS]
    for chunk in chunks(world):
        if chunk.get("Status") != "minecraft:full":
            continue
        x, z = chunk["xPos"] * 16 + HALF, chunk["zPos"] * 16 + HALF
        if not (0 <= x <= SIDE - 16 and 0 <= z <= SIDE - 16):
            continue
        loaded[z:z+16, x:x+16] = True
        for section in chunk.get("sections", ()):
            states = section.get("block_states")
            if not states:
                continue
            y = section["Y"] * 16 - GROUND
            bands = [(i, center, max(y, center + BOTTOM), min(y + 16, center + TOP))
                     for i, center in enumerate(CENTERS) if y < center + TOP and y + 16 > center + BOTTOM]
            if not bands:
                continue
            solid = np.array([entry["Name"] not in EMPTY | LIQUIDS
                              and not entry["Name"].endswith(("_leaves", "_log"))
                              for entry in states["palette"]])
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
            for i, center, lo, hi in bands:
                terrain[i][lo-center-BOTTOM:hi-center-BOTTOM, z:z+16, x:x+16] = blocks[lo-y:hi-y]
    return loaded, terrain


before_loaded, before = load(SERVER / "worldgen-plateau-generated")
after_loaded, after = load(SERVER / "worldgen-taper-generated")
common = before_loaded & after_loaded
columns = np.stack([band.any(axis=0) for band in after])
overlaps = int((columns.sum(axis=0) > 1).sum())
if overlaps or not columns.any() or not common.any():
    raise RuntimeError(f"Overlap={overlaps}, sampled columns={common.sum()}")

cuts = []
for i, (old, new) in enumerate(zip(before, after)):
    for z in range(16, SIDE - 16, 2):
        thickness = new[:, z, :].sum(axis=0)
        old_thickness = old[:, z, :].sum(axis=0)
        filled = (thickness > 0) & common[z]
        edges = np.flatnonzero(np.diff(np.r_[False, filled, False])).reshape(-1, 2)
        for x0, x1 in edges:
            span = x1 - x0
            has_left = x0 > 1 and common[z, x0 - 1]
            has_right = x1 < SIDE - 1 and common[z, x1]
            if span < 35 or not (has_left or has_right):
                continue
            edge_columns = list(range(x0, x0+5)) if has_left else []
            if has_right:
                edge_columns.extend(range(x1-5, x1))
            edge = float(thickness[edge_columns].mean())
            core = int(thickness[x0:x1].max())
            old_edge = float(old_thickness[edge_columns].mean())
            if core < 12 or edge >= core * .75:
                continue
            score = core - edge * 3 + min(span, 220) * .08 + old_edge * .55 + (10 if has_left and has_right else 0)
            cuts.append((score, i, z, x0, x1, edge, core, old_edge))
if not cuts:
    raise RuntimeError("No comparable island cross-section in the common area")

_, band, z, left, right, rim, core, prior_rim = max(cuts)
center = CENTERS[band]
left = max(0, left - 23)
right = min(SIDE, right + 23)
font = Path("C:/Windows/Fonts/msyh.ttc")
if font.exists():
    font_manager.fontManager.addfont(str(font))
    plt.rcParams["font.family"] = font_manager.FontProperties(fname=str(font)).get_name()
plt.rcParams["axes.unicode_minus"] = False
figure, axes = plt.subplots(2, 1, figsize=(10.5, 5.5), layout="constrained")
figure.suptitle(f"{NAMES[band]}同位置地形截面 · Z = {z-HALF}", fontsize=16)
for axis, terrain, title in zip(axes, (before[band], after[band]), ("0.2.0 · 旧版", "0.3.0 · 薄边深底")):
    axis.imshow(terrain[:, z, left:right], origin="lower", interpolation="none", aspect="equal",
                extent=(left-HALF,right-HALF,center+BOTTOM,center+TOP),
                cmap=ListedColormap(["#e9eff5", "#486e61"]))
    axis.set_title(title, fontsize=12)
    axis.set_xlabel("X")
    axis.set_ylabel("相对地表标高")
figure.savefig(ROOT / "island-taper-cross-section.png", dpi=150, bbox_inches="tight")
print("Common columns:", int(common.sum()), "overlap:", overlaps)
print("Ground-relative band thickness extents:", [int(np.ptp(np.flatnonzero(band.any(axis=(1,2)))))+1
                                                     for band in after if band.any()])
print(f"Section: relative band={center}, Z={z-HALF}, mean rim={rim:.1f}, deepest column={core}, previous rim={prior_rim:.1f}")
