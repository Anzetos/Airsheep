"""Build the Airsheep terrain prototype from local Minecraft and NeoForge files."""

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path
from uuid import uuid4


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / ".terrain-lab"
VERSION = (SOURCE / "version.txt").read_text(encoding="utf-8").strip()
GENERATORS = ("prepare_world.py", "prepare_biomes.py", "prepare_plateau_islands.py")


def argfile_path(path):
    return '"' + Path(path).as_posix() + '"'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server-jar", type=Path, required=True, help="Vanilla Minecraft 1.21.1 server bundle")
    parser.add_argument("--client-libraries", type=Path, required=True, help="Libraries directory of an installed NeoForge 1.21.1 client")
    parser.add_argument("--javac", default="javac", help="Path to the Java 21 compiler")
    args = parser.parse_args()
    server = args.server_jar.resolve()
    libraries = args.client_libraries.resolve()
    if not server.is_file():
        parser.error(f"Server bundle not found: {server}")
    srg = sorted((libraries / "net/minecraft/client").glob("1.21.1-*/client-1.21.1-*-srg.jar"))
    if len(srg) != 1:
        parser.error("Expected one patched Minecraft 1.21.1 client SRG JAR in the client libraries")

    jars = [srg[0], *sorted(jar for jar in libraries.rglob("*.jar") if jar != srg[0] and "-natives-" not in jar.name)]
    build = ROOT / "build"
    output = build / f"island-worldgen-neoforge-1.21.1-{VERSION}.jar"
    build.mkdir(exist_ok=True)
    work = build / f"worldgen-{uuid4().hex}"
    work.mkdir()
    try:
        lab = work / ".terrain-lab"
        lab.mkdir()
        for name in (*GENERATORS, "package_worldgen_mod.py", "sky-islands-upstream.json", "sky-world-MIT.txt"):
            shutil.copy2(SOURCE / name, lab / name)
        shutil.copytree(SOURCE / "resources", lab / "resources")
        shutil.copyfile(server, lab / "minecraft-server-1.21.1.jar")
        for name in GENERATORS:
            subprocess.run([sys.executable, lab / name], check=True)

        classes = work / "classes"
        classes.mkdir()
        java_sources = sorted((SOURCE / "src").rglob("*.java"))
        classpath = os.pathsep.join(path.as_posix() for path in jars)
        compiler_args = work / "javac.args"
        compiler_args.write_text(
            "\n".join(["-encoding", "UTF-8", "-proc:none", "--release", "21",
                       "-classpath", f'"{classpath}"', "-d", argfile_path(classes),
                       *(argfile_path(path) for path in java_sources)]),
            encoding="utf-8",
        )
        subprocess.run([args.javac, "@" + str(compiler_args)], check=True)
        pack = lab / "neoforge-server/worldgen-contours-preview/datapacks/island-terrain-test"
        archive = work / output.name
        subprocess.run([sys.executable, lab / "package_worldgen_mod.py", "--pack", pack,
                        "--classes", classes, "--output", archive, "--version", VERSION], check=True)
        archive.replace(output)
    finally:
        if work.resolve().parent == build.resolve():
            shutil.rmtree(work)


if __name__ == "__main__":
    main()
