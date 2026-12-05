"""Package the tested terrain preset as an automatically loaded NeoForge mod."""

from argparse import ArgumentParser
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


parser = ArgumentParser()
parser.add_argument("--pack", type=Path, required=True)
parser.add_argument("--output", type=Path, required=True)
parser.add_argument("--version", required=True)
parser.add_argument("--classes", type=Path, required=True)
args = parser.parse_args()
if not (args.classes / "com/airsheep/worldgen/IslandSpawn.class").is_file():
    parser.error(f"Compiled IslandSpawn.class not found under: {args.classes}")
PACK = args.pack
PRESET = PACK / "data" / "island_test" / "worldgen" / "world_preset" / "natural_islands.json"
MOD = args.output

metadata = """modLoader="javafml"
loaderVersion="[4,)"
license="MIT"

[[mods]]
modId="island_test"
version="MOD_VERSION"
displayName="Island Worldgen"
description='''Makes the ground and four multi-biome floating-island bands the default terrain in newly created worlds.'''

[[dependencies.island_test]]
modId="neoforge"
type="required"
versionRange="[21.1,21.2)"
ordering="NONE"
side="BOTH"

[[dependencies.island_test]]
modId="minecraft"
type="required"
versionRange="[1.21.1,1.21.2)"
ordering="NONE"
side="BOTH"
"""

with ZipFile(MOD, "w", ZIP_DEFLATED) as jar:
    for path in sorted(args.classes.rglob("*.class")):
        jar.write(path, path.relative_to(args.classes).as_posix())
    jar.writestr("META-INF/neoforge.mods.toml", metadata.replace("MOD_VERSION", args.version))
    jar.write(PRESET, "data/minecraft/worldgen/world_preset/normal.json")
    for path in sorted(PACK.rglob("*")):
        if path.is_file():
            jar.write(path, path.relative_to(PACK).as_posix())

print(MOD)
