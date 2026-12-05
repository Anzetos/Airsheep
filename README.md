# Airsheep

Airsheep 是基于 Minecraft 1.21.1 和 NeoForge 的空岛飞船整合包原型。玩家驾驶蒸汽飞船在不同高度的空域间探索、补给和升级。地表是坠落后的高风险恢复区，航程则逐步向高空推进。

## 当前原型

- 主世界包含荒芜地表和四层浮空岛，岛体与群系随世界种子生成。
- 岛底使用自然岩层包住基岩夹层。湖泊和短溪仅在地形能够封住水流的位置生成。
- 新世界优先在第二层空域寻找安全出生点。按 **M** 查看附近空岛的三维航图，有命令权限时可选中岛屿并按 **Enter** 传送。
- 航图基于已加载区块。站点、爬升主干和战役尚未接入 Minecraft 世界生成。

## 源码与文档

| 路径 | 内容 |
| --- | --- |
| [策划案](docs/空岛飞船整合包策划案.md) | 战役推进、空域划分、飞船、站点和遭遇设计 |
| [模组源码](.terrain-lab/src/) | 世界出生点、基岩夹层、水体和游戏内航图 |
| [地形生成脚本](.terrain-lab/) | Python 数据包生成器、模组打包器、方块采样与分析脚本 |
| [本地化资源](.terrain-lab/resources/) | 游戏内航图的中英文文本 |
| [空岛分布原型](prototypes/island-distribution.html) | 在浏览器中按种子查看示意地形 |
| [三维站点航图原型](prototypes/sky-station-atlas.html) | 在浏览器中查看站点、跨层航线和绕行成本 |

两个浏览器原型可以从本地直接打开。它们独立于游戏世界，原型坐标只用于设计讨论。地形分析脚本使用本地实验存档作为输入。

## 本地构建

需要 Python 3.10 或更新版本、Java 21 JDK、一份原版 Minecraft 1.21.1 服务端 JAR，以及已经安装并启动过的 Minecraft 1.21.1 NeoForge 客户端。本原型使用 NeoForge 21.1 系列，客户端库需包含安装器生成的 Minecraft SRG JAR。

```powershell
python build.py --server-jar "路径/minecraft-server-1.21.1.jar" --client-libraries "路径/.minecraft/libraries"
```

如果 `javac` 不在 PATH 中，可以用 `--javac` 指定 Java 21 编译器路径。构建产物位于 `build/island-worldgen-neoforge-1.21.1-0.9.0.jar`。将它放进 NeoForge 实例的 `mods` 文件夹后，新建普通世界即可体验。

## 上游署名

早期地形实验使用了 KURONAMI 的 Sky World 轮廓数据，随源码附有 [上游 MIT 许可](.terrain-lab/sky-world-MIT.txt)。构建时所用的 Minecraft 和 NeoForge 文件来自本地安装。
