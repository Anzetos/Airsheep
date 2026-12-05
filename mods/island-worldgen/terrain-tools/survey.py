"""Draw the generated chunk coverage by altitude and choose review positions."""

from pathlib import Path

import matplotlib

matplotlib.use("Agg")
from matplotlib import font_manager, pyplot as plt
import numpy as np

from read_terrain import WORLD, GROUND, sample


font = Path("C:/Windows/Fonts/msyh.ttc")
if font.exists():
    font_manager.fontManager.addfont(str(font))
    plt.rcParams["font.family"] = font_manager.FontProperties(fname=str(font)).get_name()
plt.rcParams["axes.unicode_minus"] = False
completed, histogram, tops = sample()
all_chunks = set().union(*[set(band) for band in tops])
if completed == 0 or any(not band for band in tops):
    raise RuntimeError(f"Missing generated terrain: {completed} full chunks; {[len(band) for band in tops]}")
x0 = min(x for x, _ in all_chunks)
x1 = max(x for x, _ in all_chunks)
z0 = min(z for _, z in all_chunks)
z1 = max(z for _, z in all_chunks)
extent = [16*x0, 16*(x1+1), 16*(z1+1), 16*z0]
names = ("地表 · 标高约 0", "低空", "中层", "高空", "极高空")
commands = ("surface", "low", "middle", "high", "extreme")
figure, axes = plt.subplots(2, 3, figsize=(11.4, 7.9), layout="constrained")
figure.suptitle("Minecraft 1.21.1 空岛地形测试 · 种子 20261204", fontsize=17)
for index, (axis, band) in enumerate(zip(axes.flat, tops)):
    image = np.full((z1-z0+1, x1-x0+1), np.nan)
    for x, z in all_chunks:
        image[z-z0, x-x0] = min(band.values()) - 16
    for (x, z), altitude in band.items():
        image[z-z0, x-x0] = altitude
    axis.set_title(f"{names[index]} · {len(band)} 个含实体地形区块", fontsize=11)
    axis.set_facecolor("#e9edf2")
    palette = plt.get_cmap("terrain" if index == 0 else "YlGn").copy()
    palette.set_under("#e9edf2")
    artist = axis.imshow(image, extent=extent, cmap=palette, interpolation="none", vmin=min(band.values()), vmax=max(band.values())+1)
    axis.set_xlabel("X")
    axis.set_ylabel("Z")
    figure.colorbar(artist, ax=axis, shrink=.67, label="顶部标高")
    camera_x, camera_z = min(band, key=lambda point: point[0] ** 2 + point[1] ** 2)
    camera_y = GROUND + band[camera_x, camera_z] + (73 if index else 96)
    function = WORLD / "datapacks" / "island-terrain-test" / "data" / "island_test" / "function" / f"{commands[index]}.mcfunction"
    function.write_text(f"gamemode spectator @s\ntp @s {camera_x*16+8} {camera_y} {camera_z*16+8} 0 35\n", encoding="utf-8")
    print(commands[index], len(band), (camera_x*16+8, camera_y, camera_z*16+8), min(band.values()), max(band.values()))
axes.flat[5].axis("off")
axes.flat[5].text(.03, .78, "读取服务端写入的区块。\n每格表示一个 16 × 16 水平区块，\n颜色表示该高度带内的最高实体方块。\n灰底表示没有取到该层的实体地形。", va="top", fontsize=11, linespacing=1.6)
print("Full chunks:", completed, "Surface lava blocks:", histogram[0]["minecraft:lava"])
figure.savefig(WORLD.parent / "island-terrain-preview.png", dpi=145, bbox_inches="tight")
