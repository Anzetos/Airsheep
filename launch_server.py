"""Deploy and run the Airsheep dedicated test server on Windows."""

import argparse
import hashlib
import os
import subprocess
import sys
import tempfile
from pathlib import Path
from urllib.request import Request, urlopen

from common import (
    SERVER as INSTANCE, abort, add_rebuild_argument, exclusive_lock, load_index, playtest_artifacts, read_json,
    run_visible, shared_java, sync_files,
)


LOCAL = INSTANCE / ".playtest"
NEOFORGE_MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge"
EULA_URL = "https://www.minecraft.net/eula"


def fetch(url):
    request = Request(url, headers={"User-Agent": "Airsheep-Playtest/1"})
    with urlopen(request, timeout=60) as response:
        return response.read()


def install_server(java, minecraft, neoforge, repair):
    args_file = Path(f"libraries/net/neoforged/neoforge/{neoforge}/win_args.txt")
    marker = LOCAL / f"{minecraft}-neoforge-{neoforge}.ready"
    jvm_args = INSTANCE / "user_jvm_args.txt"
    if repair or not all(path.is_file() for path in (marker, INSTANCE / args_file, jvm_args)):
        marker.unlink(missing_ok=True)
        jar_name = f"neoforge-{neoforge}-installer.jar"
        url = f"{NEOFORGE_MAVEN}/{neoforge}/{jar_name}"
        print(f"安装 NeoForge 服务端 {neoforge}", flush=True)
        with tempfile.TemporaryDirectory(dir=LOCAL) as directory:
            package = Path(directory) / jar_name
            expected = fetch(url + ".sha1").decode("ascii").strip()
            content = fetch(url)
            if hashlib.sha1(content).hexdigest() != expected:
                abort(f"{jar_name} 的 SHA-1 校验失败")
            package.write_bytes(content)
            run_visible([java, "-jar", str(package), "--installServer"], cwd=INSTANCE)
        if not (INSTANCE / args_file).is_file() or not jvm_args.is_file():
            abort(f"NeoForge 安装器未生成服务端启动参数：{INSTANCE / args_file}")
        marker.touch()
    return args_file


def initialize_settings():
    properties = INSTANCE / "server.properties"
    if not properties.exists():
        properties.write_text("online-mode=false\nenforce-secure-profile=false\n", encoding="ascii")
    eula = INSTANCE / "eula.txt"
    if not eula.exists():
        eula.write_text(f"# {EULA_URL}\neula=false\n", encoding="ascii")
    return eula


def confirm_eula(eula):
    accepted = False
    for line in eula.read_text(encoding="utf-8").splitlines():
        key, separator, value = line.strip().partition("=")
        if separator and key.strip() == "eula":
            accepted = value.strip().lower() == "true"
    if accepted:
        return
    instructions = f"请阅读 {EULA_URL}。同意后可在交互终端确认，或在 {eula} 中设置 eula=true"
    if sys.stdin is None or not sys.stdin.isatty():
        abort(instructions)
    print(f"首次启动需要确认 Minecraft EULA：{EULA_URL}", flush=True)
    try:
        reply = input("已阅读并同意请输入 yes：")
    except EOFError:
        abort(instructions)
    if reply.strip().lower() != "yes":
        abort("未确认 Minecraft EULA，服务器尚未启动")
    eula.write_text(f"# {EULA_URL}\neula=true\n", encoding="ascii")


def play(index, args):
    minecraft = index["dependencies"]["minecraft"]
    neoforge = index["dependencies"]["neoforge"]
    java = shared_java()
    args_file = install_server(java, minecraft, neoforge, args.repair)

    state = LOCAL / "managed-files.json"
    previous = read_json(state) if state.is_file() else {}
    artifacts = playtest_artifacts(index, args)
    mods = [entry for entry in index["files"] if entry["path"].startswith("mods/")
            and entry.get("env", {}).get("server", "required") in {"required", "optional"}]
    sync_files(INSTANCE, LOCAL, mods, artifacts, previous)
    eula = initialize_settings()
    if args.prepare:
        print(f"服务端实例已部署：{INSTANCE}", flush=True)
        return 0

    confirm_eula(eula)
    print(f"启动 Minecraft {minecraft} / NeoForge {neoforge} 测试服务器。停止时在控制台输入 stop。", flush=True)
    return subprocess.run([java, "@user_jvm_args.txt", f"@{args_file.as_posix()}", "nogui"],
                          cwd=INSTANCE).returncode


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prepare", action="store_true", help="部署并同步服务端文件后退出")
    parser.add_argument("--repair", action="store_true", help="重新运行 NeoForge 服务端安装器")
    add_rebuild_argument(parser)
    args = parser.parse_args()
    if os.name != "nt":
        abort("测试服务器的部署和启动目前支持 Windows")

    index = load_index()
    LOCAL.mkdir(parents=True, exist_ok=True)
    with exclusive_lock(LOCAL / "instance.lock"):
        return play(index, args)


if __name__ == "__main__":
    sys.exit(main())
