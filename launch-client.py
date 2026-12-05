"""Deploy and launch the isolated Airsheep Minecraft playtest on Windows."""

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
from contextlib import contextmanager
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import Request, urlopen
from uuid import UUID
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parent
INSTANCE = ROOT / ".minecraft-client"
LOCAL = INSTANCE / ".playtest"
INDEX = ROOT / "package.json"
BUILD = ROOT / "build"
MOD = "mods/airsheep-worldgen.jar"
LIBRARY = "minecraft-launcher-lib==8.0"
CONTENT_DIRS = {"mods", "resourcepacks", "shaderpacks"}
WINDOWS_RESERVED = re.compile(r"(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|(?:COM|LPT)[1-9¹²³])(?:\.|$)", re.I)


def abort(message):
    print(message, file=sys.stderr, flush=True)
    raise SystemExit(1)


def run_visible(command, **kwargs):
    result = subprocess.run(command, **kwargs)
    if result.returncode:
        raise SystemExit(result.returncode)


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def content_path(value):
    parts = value.split("/")
    if (len(parts) < 2 or parts[0] not in CONTENT_DIRS
            or any(part in {"", ".", ".."} or part.endswith((".", " "))
                   or WINDOWS_RESERVED.match(part) or re.search(r'[<>:"\\|?*\x00-\x1f]', part)
                   for part in parts)):
        abort(f"无效的整合包路径：{value}")
    return value


def load_index():
    index = read_json(INDEX)
    if index["formatVersion"] != 1 or index["game"] != "minecraft":
        abort("需要第 1 版 Modrinth Minecraft 清单")
    dependencies = index["dependencies"]
    if set(dependencies) != {"minecraft", "neoforge"} or not all(
        re.fullmatch(r"\d+(?:\.\d+)+(?:-beta)?", version) for version in dependencies.values()
    ):
        abort("请指定 Minecraft 和 NeoForge 的固定版本")
    used_paths = {MOD.casefold()}
    for entry in index["files"]:
        path = content_path(entry["path"])
        key = path.casefold()
        if key in used_paths:
            abort(f"整合包路径重复或已保留：{path}")
        used_paths.add(key)
        if not all(re.fullmatch(rf"[a-f0-9]{{{length}}}", entry["hashes"][kind])
                   for kind, length in (("sha1", 40), ("sha512", 128))):
            abort(f"哈希格式无效：{path}")
        if entry["fileSize"] <= 0 or not entry["downloads"] or not all(
            urlsplit(url).scheme == "https" and urlsplit(url).hostname for url in entry["downloads"]
        ):
            abort(f"文件大小或 HTTPS 下载地址无效：{path}")
    return index


def latest_build(version):
    pattern = f"island-worldgen-neoforge-{version}-*.jar"
    candidates = (path for path in BUILD.glob(pattern) if path.is_file())
    return max(candidates, key=lambda path: (path.stat().st_mtime_ns, path.name), default=None)


def check_mod(path):
    with ZipFile(path) as jar:
        jar.getinfo("META-INF/neoforge.mods.toml")
        jar.getinfo("com/airsheep/worldgen/IslandSpawn.class")


def installed_mod(version, previous):
    source = latest_build(version)
    if source:
        check_mod(source)
        return source
    fallback = INSTANCE / MOD
    if previous.get("minecraft") == version and fallback.is_file():
        check_mod(fallback)
        print(f"警告：build 目录没有新的 Airsheep 构建产物，继续使用实例里的 {previous['artifact']}。", flush=True)
        return fallback
    return None


def matches(path, entry):
    if not path.is_file() or path.stat().st_size != entry["fileSize"]:
        return False
    hashes = {name: hashlib.new(name) for name in ("sha1", "sha512") if name in entry["hashes"]}
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            for digest in hashes.values():
                digest.update(block)
    return all(digest.hexdigest() == entry["hashes"][name] for name, digest in hashes.items())


def download(entry, destination):
    for url in entry["downloads"]:
        try:
            request = Request(url, headers={"User-Agent": "Airsheep-Playtest/1"})
            with urlopen(request, timeout=60) as response, destination.open("wb") as output:
                remaining = entry["fileSize"]
                while block := response.read(min(remaining + 1, 1024 * 1024)):
                    remaining -= len(block)
                    if remaining < 0:
                        raise ValueError("下载超过清单所列大小")
                    output.write(block)
            if matches(destination, entry):
                return
            raise ValueError("下载未通过大小或哈希校验")
        except (OSError, ValueError) as error:
            print(f"下载失败：{url} ({error})", file=sys.stderr, flush=True)
    abort(f"无法取得必需文件：{entry['path']}")


def atomic_json(path, data, staging):
    temporary = staging / path.name
    temporary.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    temporary.replace(path)


def initial_shader_config(entries):
    shaders = [Path(entry["path"]).name for entry in entries
               if entry["path"].startswith("shaderpacks/")]
    if len(shaders) == 1:
        return f"enableShaders=true\nshaderPack={shaders[0]}\n"
    return None


def instance_path(value):
    path = INSTANCE / content_path(value)
    if not path.resolve().is_relative_to(INSTANCE.resolve()):
        abort(f"文件路径指向实例外部：{path}")
    return path


def synchronize(index, optional, source, previous):
    selected = []
    for entry in index["files"]:
        mode = entry.get("env", {}).get("client", "required")
        if mode == "required" or (mode == "optional" and entry["path"] in optional):
            selected.append(entry)
    paths = {entry["path"] for entry in selected}
    if missing := optional - paths:
        abort(f"清单没有可安装的客户端条目：{', '.join(sorted(missing))}")

    state_path = LOCAL / "managed-files.json"
    unused = set(previous.get("files", [])) - paths
    # On Windows a case-only rename still points to the active file.
    active = {path.casefold() for path in paths | {MOD}}
    obsolete = [instance_path(path) for path in sorted(unused) if path.casefold() not in active]
    target = instance_path(MOD)
    state = {**previous, "files": sorted(paths)}
    if source is not None and source != target:
        state.update(minecraft=index["dependencies"]["minecraft"], artifact=source.name)

    with tempfile.TemporaryDirectory(dir=LOCAL) as directory:
        staging = Path(directory)
        replacements = []
        for number, entry in enumerate(selected):
            destination = instance_path(entry["path"])
            if not matches(destination, entry):
                print(f"下载 {entry['path']}", flush=True)
                temporary = staging / str(number)
                download(entry, temporary)
                replacements.append((temporary, destination))
        if source is not None and source != target:
            temporary = staging / "airsheep.jar"
            shutil.copyfile(source, temporary)
            check_mod(temporary)
            replacements.append((temporary, target))

        # Keep the old and new paths tracked if an update is interrupted.
        atomic_json(state_path, {**previous, "files": sorted(paths | unused)}, staging)
        for temporary, destination in replacements:
            destination.parent.mkdir(parents=True, exist_ok=True)
            temporary.replace(destination)
        for path in obsolete:
            try:
                path.unlink()
            except FileNotFoundError:
                pass
            else:
                print(f"移除已退出清单的文件：{path.relative_to(INSTANCE).as_posix()}", flush=True)
        atomic_json(state_path, state, staging)
        settings = INSTANCE / "config" / "iris.properties"
        config = initial_shader_config(selected)
        if config and not settings.exists():
            settings.parent.mkdir(parents=True, exist_ok=True)
            temporary = staging / "iris.properties"
            temporary.write_text(config, encoding="utf-8")
            temporary.replace(settings)
    if source is not None:
        print(f"Airsheep 模组：{state['artifact']}", flush=True)


def launcher_python():
    tooling = LOCAL / "tooling"
    python = tooling / "Scripts" / "python.exe"
    if not python.is_file():
        run_visible([sys.executable, "-m", "venv", str(tooling)])
    probe = f"from importlib.metadata import version; assert version('minecraft-launcher-lib') == '{LIBRARY.split('==')[1]}'"
    if subprocess.run([str(python), "-c", probe], capture_output=True).returncode:
        run_visible([str(python), "-m", "pip", "--disable-pip-version-check", "install", LIBRARY])
    return python


def install_status(status):
    if not re.fullmatch(r"Download [0-9a-f]{40}", status):
        print(status, flush=True)


def rebuild_worldgen(minecraft, base, java):
    artifact_version = (ROOT / ".terrain-lab" / "version.txt").read_text(encoding="utf-8").strip()
    artifact = BUILD / f"island-worldgen-neoforge-{minecraft}-{artifact_version}.jar"
    javac = Path(java).with_name("javac.exe")
    compiler = str(javac) if javac.is_file() else shutil.which("javac")
    if not compiler:
        abort("找不到用于重新构建的 javac，请将 Java 21 JDK 的 bin 目录加入 PATH")

    server = read_json(base)["downloads"]["server"]
    bundle = LOCAL / f"minecraft-server-{minecraft}.jar"
    entry = {"path": bundle.name, "fileSize": server["size"],
             "hashes": {"sha1": server["sha1"]}, "downloads": [server["url"]]}
    if not matches(bundle, entry):
        print(f"下载原版构建依赖：{bundle.name}", flush=True)
        with tempfile.TemporaryDirectory(dir=LOCAL) as directory:
            temporary = Path(directory) / bundle.name
            download(entry, temporary)
            temporary.replace(bundle)

    run_visible([sys.executable, str(ROOT / "build.py"), "--module", "island-worldgen",
                 "--server-jar", str(bundle), "--client-libraries", str(INSTANCE / "libraries"),
                 "--javac", compiler], cwd=ROOT)
    check_mod(artifact)
    return artifact


@contextmanager
def exclusive_lock(path):
    import msvcrt

    with path.open("a+b") as lock:
        try:
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError as error:
            abort(f"无法锁定 {path}：{error}")
        yield


def migrate_instance():
    legacy = ROOT / ".minecraft-test"
    source = legacy / "instance"
    if INSTANCE.exists() or not source.is_dir():
        return
    with exclusive_lock(legacy / "instance.lock"):
        if INSTANCE.exists() or not source.is_dir():
            return
        if source.resolve() != source or INSTANCE.resolve() != INSTANCE:
            abort("测试实例迁移路径必须位于仓库内，且不能是重定向路径")
        state_directory = source / LOCAL.name
        if state_directory.resolve() != state_directory:
            abort("测试实例的状态目录不能是重定向路径")
        state_directory.mkdir(exist_ok=True)
        for path in (legacy / "managed-files.json", *legacy.glob("*.ready")):
            if path.is_file():
                shutil.copy2(path, state_directory / path.name)
        source.rename(INSTANCE)
        print(f"已迁移测试实例及存档：{INSTANCE}", flush=True)


def play(index, args):
    import minecraft_launcher_lib as launcher

    dependencies = index["dependencies"]
    minecraft = dependencies["minecraft"]
    neoforge = dependencies["neoforge"]
    state = LOCAL / "managed-files.json"
    previous = read_json(state) if state.is_file() else {}

    loader = launcher.mod_loader.get_mod_loader("neoforge")
    version = loader.get_installed_version(minecraft, neoforge)
    marker = LOCAL / f"{minecraft}-{version}.ready"
    base = INSTANCE / "versions" / minecraft / f"{minecraft}.json"
    profile = INSTANCE / "versions" / version / f"{version}.json"
    callback = {"setStatus": install_status}

    base_data = read_json(base) if base.is_file() else {}
    java_component = base_data.get("javaVersion", {}).get("component")
    java = launcher.runtime.get_executable_path(java_component, INSTANCE) if java_component else None
    assets_index = INSTANCE / "assets" / "indexes" / f"{base_data.get('assets')}.json"
    if (args.repair or java is None or not all(path.is_file() for path in
                                              (marker, profile, base.with_suffix(".jar"), assets_index))):
        marker.unlink(missing_ok=True)
        if java is None:
            launcher.install.install_minecraft_version(minecraft, INSTANCE, callback=callback)
            java = launcher.runtime.get_executable_path(read_json(base)["javaVersion"]["component"], INSTANCE)
            if java is None:
                abort("找不到 Minecraft 所需的 Java 运行时")
        try:
            loader.install(minecraft, INSTANCE, loader_version=neoforge, java=java, callback=callback)
        except subprocess.CalledProcessError as error:
            # minecraft-launcher-lib captures both streams from the installer.
            for stream, output in ((sys.stdout, error.stdout), (sys.stderr, error.stderr)):
                if output:
                    stream.flush()
                    stream.buffer.write(output)
                    stream.buffer.flush()
            raise SystemExit(error.returncode) from None
        marker.touch()

    if args.rebuild:
        source = rebuild_worldgen(minecraft, base, java)
    else:
        source = installed_mod(minecraft, previous)
    synchronize(index, set(args.optional), source, previous)
    if source is None:
        message = f"游戏环境已部署。缺少 Airsheep 构建产物，请先运行 build.py，客户端库路径为 {INSTANCE / 'libraries'}。"
        if not args.prepare:
            abort(message)
        print(message, flush=True)
        return 0
    if args.prepare:
        print(f"测试实例已就绪：{INSTANCE}", flush=True)
        return 0

    identity = hashlib.md5(f"OfflinePlayer:{args.username}".encode("utf-8"), usedforsecurity=False)
    options = {"username": args.username, "uuid": UUID(bytes=identity.digest(), version=3).hex,
               "token": "", "jvmArguments": ["-Xmx4G"], "disableMultiplayer": True}
    command = launcher.command.get_minecraft_command(version, INSTANCE, options)
    print(f"启动 Minecraft {minecraft} / NeoForge {neoforge}，离线用户名 {args.username}", flush=True)
    return subprocess.run(command, cwd=INSTANCE).returncode


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prepare", action="store_true", help="部署及同步，暂不启动游戏")
    parser.add_argument("--repair", action="store_true", help="重新运行 NeoForge 安装器")
    parser.add_argument("--rebuild", action="store_true", help="从当前源码重新构建并安装浮岛模组")
    parser.add_argument("--username", default="Anzetos", help="本地单人测试用户名（默认 Anzetos）")
    parser.add_argument("--optional", action="append", default=[], metavar="PATH", help="安装清单里的选装文件，可重复指定")
    args = parser.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_]{3,16}", args.username):
        parser.error("用户名需要 3–16 个字母、数字或下划线")

    index = load_index()
    if os.name != "nt":
        abort("游戏部署和启动目前支持 Windows")

    migrate_instance()
    LOCAL.mkdir(parents=True, exist_ok=True)
    if Path(sys.prefix).resolve() != (LOCAL / "tooling").resolve():
        # The child holds the instance lock through deployment and gameplay.
        with exclusive_lock(LOCAL / "tooling.lock"):
            python = launcher_python()
        return subprocess.run([str(python), str(Path(__file__).resolve()), *sys.argv[1:]]).returncode

    with exclusive_lock(LOCAL / "instance.lock"):
        return play(index, args)


if __name__ == "__main__":
    sys.exit(main())
