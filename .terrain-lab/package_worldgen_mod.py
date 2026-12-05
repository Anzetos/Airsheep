"""Package the tested terrain preset as an automatically loaded NeoForge mod."""

from argparse import ArgumentParser
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


ROOT = Path(__file__).parent.parent
parser = ArgumentParser()
parser.add_argument("--pack", type=Path, default=ROOT / "island-biome-test" / "datapacks" / "island-terrain-test")
parser.add_argument("--output", type=Path, default=ROOT / "island-worldgen-neoforge-1.21.1.jar")
parser.add_argument("--version", help="Override the version in version.txt")
parser.add_argument("--classes", type=Path)
args = parser.parse_args()
PACK = args.pack
PRESET = PACK / "data" / "island_test" / "worldgen" / "world_preset" / "natural_islands.json"
MOD = args.output
version = args.version or Path(__file__).with_name("version.txt").read_text(encoding="utf-8").strip()

metadata = """modLoader="lowcodefml"
loaderVersion="[1,)"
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
    manifest = metadata.replace("MOD_VERSION", version)
    if args.classes:
        manifest = manifest.replace('modLoader="lowcodefml"', 'modLoader="javafml"').replace('loaderVersion="[1,)"', 'loaderVersion="[4,)"')
        for path in sorted(args.classes.rglob("*.class")):
            jar.write(path, path.relative_to(args.classes).as_posix())
    jar.writestr("META-INF/neoforge.mods.toml", manifest)
    jar.write(PRESET, "data/minecraft/worldgen/world_preset/normal.json")
    for path in sorted(PACK.rglob("*")):
        if path.is_file():
            jar.write(path, path.relative_to(PACK).as_posix())

print(MOD)
