"""Build Airsheep mod modules using the entry points under mods/."""

import argparse
import subprocess
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parent
BUILD_SCRIPTS = ROOT / "mods"
BUILD = ROOT / "build"


def discover_modules():
    return {
        script.parent.relative_to(BUILD_SCRIPTS).as_posix(): script
        for script in sorted(BUILD_SCRIPTS.rglob("build.py"))
        if script.parent != BUILD_SCRIPTS
    }


def jars_in(directory):
    if not directory.is_dir():
        return []
    return sorted(path for path in directory.iterdir() if path.is_file() and path.suffix.lower() == ".jar")


def module_owner(jar, modules):
    filename = jar.name.casefold()
    return max((name for name in modules if filename.startswith(name.replace("/", "-").casefold() + "-")),
               key=len, default=None)


def module_jars(name, modules):
    result = {}
    for jar in jars_in(BUILD):
        if module_owner(jar, modules) == name:
            stat = jar.stat()
            result[jar] = (stat.st_ino, stat.st_mtime_ns, stat.st_size)
    return result


def main() -> int:
    parser = argparse.ArgumentParser(
        description=__doc__,
        epilog="Other arguments are passed to each selected module. "
        "Run a module's build.py with --help for its own options.",
        allow_abbrev=False,
    )
    parser.add_argument("--module", action="append", metavar="PATH",
                        help="Module path relative to mods/; repeat to select multiple modules")
    parser.add_argument("--list", action="store_true", help="List available modules")
    args, module_args = parser.parse_known_args()

    scripts = discover_modules()
    if not scripts:
        parser.error(f"No module build entries found under {BUILD_SCRIPTS}")
    if len({name.replace("/", "-").casefold() for name in scripts}) != len(scripts):
        parser.error("Module names must have distinct JAR filename prefixes")

    if args.list:
        print("\n".join(scripts))
        return 0

    selected = dict.fromkeys(args.module) if args.module else scripts
    unknown = selected.keys() - scripts.keys()
    if unknown:
        parser.error(f"Unknown modules: {', '.join(sorted(unknown))}. See --list.")

    BUILD.mkdir(exist_ok=True)
    for name in selected:
        before = module_jars(name, scripts)
        print(f"Building {name}", flush=True)
        result = subprocess.run([sys.executable, str(scripts[name]), *module_args])
        if result.returncode:
            print(f"Build failed for {name}", file=sys.stderr)
            return result.returncode

        after = module_jars(name, scripts)
        changed = [jar for jar, state in after.items() if before.get(jar) != state]
        if len(after) == 1 and not changed:
            continue
        if len(changed) != 1:
            prefix = name.replace("/", "-")
            print(f"Expected one new or updated {prefix}-*.jar in {BUILD}", file=sys.stderr)
            return 1
        for old in after.keys() - {changed[0]}:
            old.unlink()
    return 0


if __name__ == "__main__":
    sys.exit(main())
