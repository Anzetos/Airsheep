"""Build the independent NeoForge Sky Islands module."""

import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile

from world_data import write_data


MODULE = Path(__file__).resolve().parent
ROOT = MODULE.parents[1]
CLIENT = ROOT / "build" / ".minecraft-client"
VERSION = "1.21.1"
METADATA = """
modLoader="javafml"
loaderVersion="[4,)"
license="All Rights Reserved"
[[mods]]
modId="sky_islands"
version="$VERSION"
displayName="Sky Islands"
description="Overworld biomes fractured into floating islands."
[[dependencies.sky_islands]]
modId="minecraft"
type="required"
versionRange="[1.21.1]"
ordering="NONE"
side="BOTH"
[[dependencies.sky_islands]]
modId="neoforge"
type="required"
versionRange="[21.1,21.2)"
ordering="NONE"
side="BOTH"
"""


def quote(path):
    return f'"{Path(path).as_posix()}"'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--minecraft-jar", type=Path, default=CLIENT / "versions/1.21.1/1.21.1.jar")
    parser.add_argument("--client-libraries", type=Path, default=CLIENT / "libraries")
    parser.add_argument("--javac")
    args = parser.parse_args()
    libraries = args.client_libraries.resolve()
    srg = sorted(libraries.glob("net/minecraft/client/1.21.1-*/client-1.21.1-*-srg.jar"))
    if not args.minecraft_jar.is_file() or len(srg) != 1:
        parser.error("Prepare a Minecraft 1.21.1 NeoForge client or supply the Minecraft JAR and library paths")
    compiler = args.javac
    if compiler is None and os.name == "nt":
        sys.path.insert(0, str(ROOT))
        from common import shared_java
        compiler = str(shared_java().with_name("javac.exe"))

    version = (MODULE / "version.txt").read_text(encoding="utf-8").strip()
    build = ROOT / "build"
    build.mkdir(exist_ok=True)
    output = build / f"sky-islands-neoforge-{VERSION}-{version}.jar"
    jars = [srg[0], *sorted(jar for jar in libraries.rglob("*.jar")
                          if jar != srg[0] and "-natives-" not in jar.name)]
    with tempfile.TemporaryDirectory(dir=build, prefix="sky-islands-") as directory:
        work = Path(directory)
        classes = work / "classes"
        classes.mkdir()
        classpath = os.pathsep.join(jar.as_posix() for jar in jars)
        argfile = work / "javac.args"
        argfile.write_text("\n".join([
            "-encoding", "UTF-8", "-proc:none", "--release", "21", "-classpath", f'"{classpath}"',
            "-d", quote(classes), *(quote(source) for source in sorted((MODULE / "src").rglob("*.java"))),
        ]), encoding="utf-8")
        subprocess.run([compiler or "javac", f"@{argfile}"], check=True)

        data = work / "data-pack"
        with ZipFile(args.minecraft_jar) as vanilla:
            write_data(vanilla, data)
        archive = work / output.name
        with ZipFile(archive, "w", ZIP_DEFLATED) as jar:
            jar.writestr("META-INF/neoforge.mods.toml", METADATA.replace("$VERSION", version).lstrip())
            for root in (classes, data):
                for file in sorted(root.rglob("*")):
                    if file.is_file():
                        jar.write(file, file.relative_to(root).as_posix())
        archive.replace(output)
    print(f"Built {output}")


if __name__ == "__main__":
    main()
