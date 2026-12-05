"""Build Airsheep mod modules using the entry points under mod-builds/."""

import argparse
import subprocess
import sys
from pathlib import Path


BUILD_SCRIPTS = Path(__file__).resolve().parent / "mod-builds"


def main() -> int:
    parser = argparse.ArgumentParser(
        description=__doc__,
        epilog="Other arguments are passed to each selected module. "
        "Run a module's build.py with --help for its own options.",
        allow_abbrev=False,
    )
    parser.add_argument("--module", action="append", metavar="PATH",
                        help="Module path relative to mod-builds/; repeat to select multiple modules")
    parser.add_argument("--list", action="store_true", help="List available modules")
    args, module_args = parser.parse_known_args()

    scripts = {
        script.parent.relative_to(BUILD_SCRIPTS).as_posix(): script
        for script in sorted(BUILD_SCRIPTS.rglob("build.py"))
        if script.parent != BUILD_SCRIPTS
    }
    if not scripts:
        parser.error(f"No module build entries found under {BUILD_SCRIPTS}")

    if args.list:
        print("\n".join(scripts))
        return 0

    selected = dict.fromkeys(args.module) if args.module else scripts
    unknown = selected.keys() - scripts.keys()
    if unknown:
        parser.error(f"Unknown modules: {', '.join(sorted(unknown))}. See --list.")

    for name in selected:
        print(f"Building {name}", flush=True)
        result = subprocess.run([sys.executable, str(scripts[name]), *module_args])
        if result.returncode:
            print(f"Build failed for {name}", file=sys.stderr)
            return result.returncode
    return 0


if __name__ == "__main__":
    sys.exit(main())
