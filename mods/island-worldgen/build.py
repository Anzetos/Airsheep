"""Build the Airsheep terrain prototype from local Minecraft and NeoForge files."""

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path
from uuid import uuid4


SOURCE = Path(__file__).resolve().parent
ROOT = SOURCE.parents[1]
TOOLS = SOURCE / "terrain-tools"
VERSION = (SOURCE / "version.txt").read_text(encoding="utf-8").strip()
MINECRAFT = "1.21.1"
CLIENT = ROOT / "build" / ".minecraft-client"
CLIENT_JAR = CLIENT / "versions" / MINECRAFT / f"{MINECRAFT}.jar"
GENERATORS = ("prepare_world.py", "prepare_biomes.py", "prepare_plateau_islands.py")


def argfile_path(path):
    return '"' + Path(path).as_posix() + '"'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--minecraft-jar", "--server-jar", type=Path,
                        help="Vanilla Minecraft 1.21.1 client JAR or server bundle (default: installed test client)")
    parser.add_argument("--client-libraries", type=Path, help="Libraries directory of an installed NeoForge 1.21.1 client")
    parser.add_argument("--javac", help="Path to the Java 21 compiler")
    args = parser.parse_args()
    libraries = args.client_libraries.resolve() if args.client_libraries else CLIENT / "libraries"
    minecraft_jar = args.minecraft_jar.resolve() if args.minecraft_jar else CLIENT_JAR
    if not minecraft_jar.is_file():
        parser.error(f"Minecraft JAR not found: {minecraft_jar}; provide --minecraft-jar or prepare the test client")
    srg = sorted((libraries / "net/minecraft/client").glob("1.21.1-*/client-1.21.1-*-srg.jar"))
    if len(srg) != 1:
        parser.error(f"Expected one patched Minecraft 1.21.1 client SRG JAR in {libraries}; specify --client-libraries if needed")

    javac = args.javac or "javac"
    if args.javac is None and os.name == "nt":
        sys.path.insert(0, str(ROOT))
        from common import shared_java

        javac = str(shared_java().with_name("javac.exe"))

    jars = [srg[0], *sorted(jar for jar in libraries.rglob("*.jar") if jar != srg[0] and "-natives-" not in jar.name)]
    build = ROOT / "build"
    output = build / f"island-worldgen-neoforge-{MINECRAFT}-{VERSION}.jar"
    build.mkdir(exist_ok=True)
    work = build / f"worldgen-{uuid4().hex}"
    work.mkdir()
    try:
        # Use the same relative layout for direct and staged terrain tools.
        module = work / SOURCE.relative_to(ROOT)
        lab = module / TOOLS.name
        lab.mkdir(parents=True)
        for name in (*GENERATORS, "vanilla_jar.py", "package_worldgen_mod.py", "sky-islands-upstream.json", "sky-world-MIT.txt"):
            shutil.copy2(TOOLS / name, lab / name)
        shutil.copytree(SOURCE / "resources", module / "resources")
        for name in GENERATORS:
            subprocess.run([sys.executable, lab / name, minecraft_jar], check=True)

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
        subprocess.run([javac, "@" + str(compiler_args)], check=True)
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
