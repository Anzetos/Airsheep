"""Export the Airsheep playtest pack for local launcher import."""

import argparse
import json
from pathlib import Path
from tempfile import NamedTemporaryFile
from zipfile import BadZipFile, ZIP_DEFLATED, ZipFile

from common import BUILD, abort, check_mod, load_index, module_artifacts


def main():
    parser = argparse.ArgumentParser(description="导出供启动器本地导入的 Airsheep .mrpack")
    parser.add_argument("output", type=Path, nargs="?",
                        default=BUILD / "Airsheep.mrpack",
                        help="输出路径，默认 build/Airsheep.mrpack")
    args = parser.parse_args()
    if args.output.suffix.lower() != ".mrpack":
        parser.error("输出文件扩展名须为 .mrpack")

    index = load_index()
    artifacts = module_artifacts(index)

    for artifact in artifacts.values():
        try:
            check_mod(artifact)
        except (OSError, BadZipFile, KeyError) as error:
            abort(f"自制模组构建产物无效：{artifact} ({error})")

    temporary = None
    try:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with NamedTemporaryFile(dir=args.output.parent, suffix=".tmp", delete=False) as stream:
            temporary = Path(stream.name)
            with ZipFile(stream, "w", compression=ZIP_DEFLATED) as pack:
                pack.writestr("modrinth.index.json", json.dumps(index, ensure_ascii=False, indent=2) + "\n")
                for destination, artifact in artifacts.items():
                    pack.write(artifact, f"overrides/{destination}")
        temporary.replace(args.output)
    except OSError as error:
        abort(f"无法导出整合包：{error}")
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
    print(f"已导出 {args.output}，包含 {len(artifacts)} 个自制模组。")


if __name__ == "__main__":
    main()
