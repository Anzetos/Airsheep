"""Shared manifest and instance operations for the Airsheep launchers."""

import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile
from contextlib import contextmanager
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import Request, urlopen
from uuid import uuid4
from zipfile import ZipFile

from build import BUILD, ROOT, discover_modules, jars_in, module_owner

INDEX = ROOT / "package.json"
LIBRARY = "minecraft-launcher-lib==8.0"
TOOLING = BUILD / "tooling"
CLIENT = BUILD / ".minecraft-client"
SERVER = BUILD / ".minecraft-server"
BRIDGE = BUILD / ".minecraft-bridge"
JAVA_VERSION = "21.0.13+9"
JAVA_HOME = BUILD / "java" / f"jdk-{JAVA_VERSION}"
JAVA_ARCHIVE = f"OpenJDK21U-jdk_x64_windows_hotspot_{JAVA_VERSION.replace('+', '_')}.zip"
JAVA_URL = f"https://github.com/adoptium/temurin21-binaries/releases/download/jdk-{JAVA_VERSION}/{JAVA_ARCHIVE}"
JAVA_SHA256 = "a4dbaa05fca4bd89d84584e58c459bd732efebb1722af80ab13c6516832004f9"
CONTENT_DIRS = {"mods", "resourcepacks", "shaderpacks"}
BRIDGE_JAR = "mineclient-bridge-neoforge-1.21.1-1.1.8.jar"
TEST_BRIDGE = {
    "path": f"mods/{BRIDGE_JAR}",
    "fileSize": 132059,
    "hashes": {"sha256": "6f87231a72ce9319b1df6876c1cd519d40854c8a48c869db5526ada9ae8060fa"},
    "downloads": [f"https://github.com/Campione01/MineClient-Bridge/releases/download/v1.1.8/{BRIDGE_JAR}"],
}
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
    used_paths = set()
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


def module_artifacts(index, allow_missing=False):
    artifacts = {}
    missing = []
    occupied = {entry["path"].casefold() for entry in index["files"]}
    modules = discover_modules()
    files = {name: [] for name in modules}
    for jar in jars_in(BUILD):
        owner = module_owner(jar, modules)
        if owner in files:
            files[owner].append(jar)
    for name, jars in files.items():
        if not jars:
            missing.append(f"{BUILD / name.replace('/', '-')}-*.jar")
            continue
        if len(jars) != 1:
            abort(f"模块 {name} 有多个 JAR，请用 build.py --module {name} 重新构建")
        jar = jars[0]
        destination = content_path(f"mods/{jar.name}")
        if destination.casefold() in occupied:
            abort(f"整合包中存在重复的模组安装路径：{destination}")
        occupied.add(destination.casefold())
        artifacts[destination] = jar
    if missing:
        message = "缺少自制模组构建产物，请先运行 build.py"
        if not allow_missing:
            abort(message)
        print(message, flush=True)
        # Leave the previously installed mods alone until the missing output is built.
        return None
    return artifacts


def add_rebuild_argument(parser):
    parser.add_argument("--rebuild", action="store_true", help="从当前源码重新构建并安装全部自制模组")


def playtest_artifacts(index, args):
    if args.rebuild:
        run_visible([sys.executable, str(ROOT / "build.py")], cwd=ROOT)
    return module_artifacts(index, allow_missing=args.prepare and not args.rebuild)


def check_mod(path):
    with ZipFile(path) as jar:
        jar.getinfo("META-INF/neoforge.mods.toml")


def matches(path, entry):
    if not path.is_file() or path.stat().st_size != entry["fileSize"]:
        return False
    hashes = {name: hashlib.new(name) for name in ("sha1", "sha256", "sha512") if name in entry["hashes"]}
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


@contextmanager
def instance_staging(parent):
    # Files moved out of a Python temporary directory can retain its owner-only Windows ACL.
    root = parent.resolve()
    directory = root / f"staging-{uuid4().hex}"
    directory.mkdir()
    try:
        yield directory
    finally:
        if directory.resolve() == directory:
            shutil.rmtree(directory)


def instance_path(instance, value):
    path = instance / content_path(value)
    if not path.resolve().is_relative_to(instance.resolve()):
        abort(f"文件路径指向实例外部：{path}")
    return path


def install_test_bridge(instance, local):
    destination = instance_path(instance, TEST_BRIDGE["path"])
    if matches(destination, TEST_BRIDGE):
        return

    with instance_staging(local) as directory:
        staging = directory / BRIDGE_JAR
        download(TEST_BRIDGE, staging)
        check_mod(staging)
        destination.parent.mkdir(parents=True, exist_ok=True)
        staging.replace(destination)
    print(f"已安装测试组件：{BRIDGE_JAR}", flush=True)


def launcher_python():
    BUILD.mkdir(exist_ok=True)
    python = TOOLING / "Scripts" / "python.exe"
    with exclusive_lock(BUILD / "tooling.lock"):
        if not python.is_file():
            run_visible([sys.executable, "-m", "venv", str(TOOLING)])
        probe = f"from importlib.metadata import version; assert version('minecraft-launcher-lib') == '{LIBRARY.split('==')[1]}'"
        if subprocess.run([str(python), "-c", probe], capture_output=True).returncode:
            run_visible([str(python), "-m", "pip", "--disable-pip-version-check", "install", LIBRARY])
    return python


def install_status(status):
    if status != "Install java runtime" and not re.fullmatch(r"Download [0-9a-f]{40}", status):
        print(status, flush=True)


def shared_java():
    java = JAVA_HOME / "bin" / "java.exe"
    compiler = java.with_name("javac.exe")
    ready = JAVA_HOME / f"{JAVA_SHA256}.ready"
    if ready.is_file() and java.is_file() and compiler.is_file():
        return java

    JAVA_HOME.parent.mkdir(parents=True, exist_ok=True)
    with exclusive_lock(JAVA_HOME.parent / "install.lock"):
        if ready.is_file() and java.is_file() and compiler.is_file():
            return java
        print(f"安装共享 Java：Temurin {JAVA_VERSION}（Windows x64）", flush=True)
        with tempfile.TemporaryDirectory(dir=JAVA_HOME.parent) as directory:
            staging = Path(directory)
            archive = staging / JAVA_ARCHIVE
            digest = hashlib.sha256()
            with urlopen(JAVA_URL, timeout=60) as response, archive.open("wb") as output:
                while block := response.read(1024 * 1024):
                    digest.update(block)
                    output.write(block)
            if digest.hexdigest() != JAVA_SHA256:
                abort(f"共享 JDK 下载未通过 SHA-256 校验：{JAVA_URL}")
            with ZipFile(archive) as package:
                for tool in (java, compiler):
                    package.getinfo(tool.relative_to(JAVA_HOME.parent).as_posix())
                ready.unlink(missing_ok=True)
                package.extractall(JAVA_HOME.parent)
            ready.touch()
    return java


@contextmanager
def exclusive_lock(path):
    import msvcrt

    with path.open("a+b") as lock:
        try:
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError as error:
            abort(f"无法锁定 {path}：{error}")
        yield


def sync_files(instance, local, selected, artifacts, previous):
    previous_paths = set(previous.get("files", []))
    local_paths = previous_paths if artifacts is None else artifacts.keys()
    paths = {entry["path"] for entry in selected} | local_paths
    artifacts = artifacts or {}
    state_path = local / "managed-files.json"
    unused = previous_paths - paths
    # On Windows a case-only rename still points to the active file.
    active = {path.casefold() for path in paths}
    obsolete = [instance_path(instance, path) for path in sorted(unused) if path.casefold() not in active]

    with instance_staging(local) as staging:
        replacements = []
        for number, entry in enumerate(selected):
            destination = instance_path(instance, entry["path"])
            if not matches(destination, entry):
                print(f"下载 {entry['path']}", flush=True)
                temporary = staging / str(number)
                download(entry, temporary)
                replacements.append((temporary, destination))
        for number, (name, source) in enumerate(artifacts.items()):
            temporary = staging / f"module-{number}.jar"
            shutil.copyfile(source, temporary)
            check_mod(temporary)
            replacements.append((temporary, instance_path(instance, name)))

        # Keep the old and new paths tracked if an update is interrupted.
        atomic_json(state_path, {"files": sorted(paths | unused)}, staging)
        for temporary, destination in replacements:
            destination.parent.mkdir(parents=True, exist_ok=True)
            temporary.replace(destination)
        for path in obsolete:
            try:
                path.unlink()
            except FileNotFoundError:
                pass
            else:
                print(f"移除已退出清单的文件：{path.relative_to(instance).as_posix()}", flush=True)
        atomic_json(state_path, {"files": sorted(paths)}, staging)
    for source in artifacts.values():
        print(f"已同步自制模组：{source.name}", flush=True)
