"""Deploy and launch the Airsheep Minecraft client on Windows."""

import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path
from unittest.mock import patch
from uuid import UUID

from common import (
    CLIENT as INSTANCE, TOOLING, abort, add_rebuild_argument, atomic_json, exclusive_lock, install_status,
    install_test_bridge, instance_staging, launcher_python, load_index, playtest_artifacts, read_json, shared_java,
    sync_files,
)


LOCAL = INSTANCE / ".playtest"
DEFAULT_USERNAME = "Anzetos"
USERNAME_PATTERN = re.compile(r"[A-Za-z0-9_]{3,16}")


def launch_username(override):
    settings = INSTANCE / "username.txt"
    try:
        with settings.open("x", encoding="utf-8") as stream:
            stream.write(f"{DEFAULT_USERNAME}\n")
    except FileExistsError:
        pass

    if override is not None:
        return override
    name = settings.read_text(encoding="utf-8-sig").strip()
    if not USERNAME_PATTERN.fullmatch(name):
        abort(f"{settings} 中的用户名需要 3–16 个字母、数字或下划线")
    return name


def initial_shader_config(entries):
    shaders = [Path(entry["path"]).name for entry in entries
               if entry["path"].startswith("shaderpacks/")]
    if len(shaders) == 1:
        return f"enableShaders=true\nshaderPack={shaders[0]}\n"
    return None


def synchronize(index, optional, artifacts, previous):
    selected = []
    for entry in index["files"]:
        mode = entry.get("env", {}).get("client", "required")
        if mode == "required" or (mode == "optional" and entry["path"] in optional):
            selected.append(entry)
    paths = {entry["path"] for entry in selected}
    if missing := optional - paths:
        abort(f"清单没有可安装的客户端条目：{', '.join(sorted(missing))}")

    sync_files(INSTANCE, LOCAL, selected, artifacts, previous)
    settings = INSTANCE / "config" / "iris.properties"
    config = initial_shader_config(selected)
    if config and not settings.exists():
        settings.parent.mkdir(parents=True, exist_ok=True)
        with instance_staging(LOCAL) as directory:
            temporary = directory / "iris.properties"
            temporary.write_text(config, encoding="utf-8")
            temporary.replace(settings)


def install_client(launcher, loader, minecraft, neoforge, java, profile, loader_dir):
    from minecraft_launcher_lib._helper import inherit_json

    versions = INSTANCE.resolve() / "versions"
    if any(path.resolve() != versions / path.name for path in (profile.parent, loader_dir)):
        abort(f"客户端版本目录指向其他位置：{versions}")

    with instance_staging(LOCAL) as staging:
        backup = staging / "previous-profile.json"
        if profile.is_file():
            profile.replace(backup)
        try:
            # The installer needs the upstream vanilla profile and creates its own version directory.
            with patch.object(launcher.install, "install_jvm_runtime", lambda *args, **kwargs: None):
                loader.install(minecraft, INSTANCE, loader_version=neoforge, java=java,
                               callback={"setStatus": install_status})
            overlay = read_json(loader_dir / f"{loader_dir.name}.json")
            if overlay.get("inheritsFrom") != minecraft:
                abort(f"NeoForge 版本配置未继承 {minecraft}：{loader_dir}")
            merged = inherit_json(overlay, INSTANCE)
            del merged["inheritsFrom"]
            merged["id"] = minecraft
            merged["jar"] = minecraft

            natives = loader_dir / "natives"
            if natives.is_dir():
                shutil.copytree(natives, profile.parent / "natives", dirs_exist_ok=True)
            atomic_json(profile, merged, staging)
            shutil.rmtree(loader_dir)
        except BaseException:
            if backup.is_file():
                backup.replace(profile)
            raise


def play(index, args, start):
    import minecraft_launcher_lib as launcher

    dependencies = index["dependencies"]
    minecraft = dependencies["minecraft"]
    neoforge = dependencies["neoforge"]
    state = LOCAL / "managed-files.json"
    previous = read_json(state) if state.is_file() else {}

    loader = launcher.mod_loader.get_mod_loader("neoforge")
    version = loader.get_installed_version(minecraft, neoforge)
    marker = LOCAL / f"{minecraft}-{version}-merged.ready"
    profile = INSTANCE / "versions" / minecraft / f"{minecraft}.json"
    loader_dir = profile.parent.parent / version

    data = read_json(profile) if profile.is_file() else {}
    java = shared_java()
    assets_index = INSTANCE / "assets" / "indexes" / f"{data.get('assets')}.json"
    if args.repair or not all(path.is_file() for path in (marker, profile, profile.with_suffix(".jar"), assets_index)):
        marker.unlink(missing_ok=True)
        try:
            install_client(launcher, loader, minecraft, neoforge, java, profile, loader_dir)
        except subprocess.CalledProcessError as error:
            # minecraft-launcher-lib captures both streams from the installer.
            for stream, output in ((sys.stdout, error.stdout), (sys.stderr, error.stderr)):
                if output:
                    stream.flush()
                    stream.buffer.write(output)
                    stream.buffer.flush()
            raise SystemExit(error.returncode) from None
        marker.touch()

    artifacts = playtest_artifacts(index, args)
    synchronize(index, set(args.optional), artifacts, previous)
    install_test_bridge(INSTANCE, LOCAL)
    if args.prepare:
        print(f"测试实例已就绪：{INSTANCE}", flush=True)
        return 0

    username = launch_username(args.username)
    identity = hashlib.md5(f"OfflinePlayer:{username}".encode("utf-8"), usedforsecurity=False)
    options = {"username": username, "uuid": UUID(bytes=identity.digest(), version=3).hex,
               "token": "", "jvmArguments": ["-Xmx4G"], "executablePath": str(java)}
    command = launcher.command.get_minecraft_command(minecraft, INSTANCE, options)
    print(f"启动 Minecraft {minecraft} / NeoForge {neoforge}，离线用户名 {username}", flush=True)
    return start(command)


def client_parser(description):
    parser = argparse.ArgumentParser(description=description)
    parser.add_argument("--prepare", action="store_true", help="部署及同步，暂不启动游戏")
    parser.add_argument("--repair", action="store_true", help="重新运行 NeoForge 安装器")
    add_rebuild_argument(parser)
    parser.add_argument("--username", help="覆盖本次启动的离线用户名（省略时读取 username.txt）")
    parser.add_argument("--optional", action="append", default=[], metavar="PATH", help="安装清单里的选装文件，可重复指定")
    return parser


def run_client(parser, args, entry, start=None):
    if args.username is not None and not USERNAME_PATTERN.fullmatch(args.username):
        parser.error("用户名需要 3–16 个字母、数字或下划线")

    index = load_index()
    if os.name != "nt":
        abort("游戏部署和启动目前支持 Windows")

    LOCAL.mkdir(parents=True, exist_ok=True)
    if Path(sys.prefix).resolve() != TOOLING.resolve():
        # The child holds the instance lock through deployment and gameplay.
        python = launcher_python()
        return subprocess.run([str(python), str(entry.resolve()), *sys.argv[1:]]).returncode

    with exclusive_lock(LOCAL / "instance.lock"):
        if start is None:
            start = lambda command: subprocess.run(command, cwd=INSTANCE).returncode
        return play(index, args, start)


if __name__ == "__main__":
    parser = client_parser(__doc__)
    sys.exit(run_client(parser, parser.parse_args(), Path(__file__)))
