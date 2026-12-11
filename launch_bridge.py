"""Launch the shared Airsheep client for AI testing, or control an active test."""

import ctypes
from ctypes import wintypes
import http.client
import ipaddress
import json
import os
from pathlib import Path
import subprocess
import sys
import time
from uuid import uuid4

from launch_client import client_parser, run_client
from common import BRIDGE, CLIENT, abort, atomic_json, instance_staging, read_json


SESSION = BRIDGE / "session.json"
CONFIG = CLIENT / "config" / "mineclient-bridge.json"
TOKEN = CONFIG.with_suffix(".token")
READ = ("status", "capabilities", "state", "screen", "keymaps", "frame")
WRITE = ("key", "raw-key", "look", "mouse", "text", "command", "release-all", "close")


class StartupInfo(ctypes.Structure):
    _fields_ = [
        ("size", wintypes.DWORD), ("reserved", wintypes.LPWSTR),
        ("desktop", wintypes.LPWSTR), ("title", wintypes.LPWSTR),
        ("window", wintypes.DWORD * 7), ("show", wintypes.WORD), ("reserved_size", wintypes.WORD),
        ("reserved_data", ctypes.c_void_p), ("stdin", wintypes.HANDLE),
        ("stdout", wintypes.HANDLE), ("stderr", wintypes.HANDLE),
    ]


class ProcessInfo(ctypes.Structure):
    _fields_ = [("process", wintypes.HANDLE), ("thread", wintypes.HANDLE),
                ("pid", wintypes.DWORD), ("tid", wintypes.DWORD)]


def bridge_address():
    try:
        config = read_json(CONFIG) if CONFIG.is_file() else {}
    except (ValueError, OSError):
        config = {}
    if not isinstance(config, dict):
        config = {}
    if config.get("enabled") is False:
        abort(f"MineClient Bridge 在 {CONFIG} 中已关闭")
    host = config.get("host", "127.0.0.1")
    try:
        address = ipaddress.ip_address(host)
        host = str(address) if address.is_loopback else "127.0.0.1"
    except ValueError:
        host = "127.0.0.1"
    port = config.get("port")
    return host, port if type(port) is int and 1 <= port <= 65535 else 38121


def exchange(session, action, data=None):
    address = ipaddress.ip_address(session["host"])
    if not address.is_loopback:
        raise ValueError("Bridge 会话必须位于本机回环地址")
    token = TOKEN.read_text(encoding="ascii").strip()
    if len(token) != 64 or any(char not in "0123456789abcdefABCDEF" for char in token):
        raise ValueError("MineClient Bridge 令牌文件格式无效")
    connection = http.client.HTTPConnection(str(address), session["port"], timeout=12)
    try:
        headers = {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}
        body = None if action in READ else json.dumps(data or {}, allow_nan=False).encode("utf-8")
        query = f"?radius={data['radius']}" if action == "state" and data else ""
        connection.request("GET" if action in READ else "POST", f"/control/{action}{query}", body, headers)
        response = connection.getresponse()
        limit = (32 if action == "frame" else 2) * 1024 * 1024
        payload = response.read(limit + 1)
        if len(payload) > limit:
            raise ValueError("Bridge 响应超过大小限制")
        if response.status != 200:
            detail = payload.decode("utf-8", errors="replace").replace(token, "[redacted]")
            raise ValueError(f"Bridge HTTP {response.status}: {detail[:512]}")
        return payload if action == "frame" else json.loads(payload)
    finally:
        connection.close()


def checked_status(session):
    status = exchange(session, "status")
    if (status.get("protocol") != "mineclient-bridge" or not status.get("bridge_running")
            or not status.get("input_isolation", {}).get("enabled")
            or any(status.get(key) != session[key] for key in ("process_id", "run_id", "desktop_name", "runtime_root"))):
        raise ValueError("Bridge 回应与本次启动的隔离客户端不匹配")
    return status


def control(args):
    action, data = args.request, args.data
    deadline = time.monotonic() + args.wait
    while True:
        try:
            session = read_json(SESSION)
            status = checked_status(session)
            break
        except (OSError, ValueError, KeyError, http.client.HTTPException) as error:
            if time.monotonic() >= deadline:
                abort(f"无法连接 Airsheep Bridge 会话：{error}")
            time.sleep(.25)

    # Only readiness is retried. A timed-out input may already be queued in Minecraft.
    try:
        result = status if action == "status" else exchange(session, action, data)
        if action == "frame":
            if not result.startswith(b"\x89PNG\r\n\x1a\n"):
                raise ValueError("Bridge 未返回 PNG 截图")
            output = (args.output or BRIDGE / "captures" / f"{uuid4().hex}.png").resolve()
            output.parent.mkdir(parents=True, exist_ok=True)
            with output.open("xb") as image:
                image.write(result)
            result = {"path": str(output), "bytes": len(result)}
        print(json.dumps(result, ensure_ascii=True))
    except (OSError, ValueError, http.client.HTTPException) as error:
        abort(str(error))
    return 0


def launch(command):
    host, port = bridge_address()
    BRIDGE.mkdir(parents=True, exist_ok=True)
    run_id = f"airsheep-{uuid4().hex[:12]}"
    evidence = BRIDGE / "captures"
    evidence.mkdir(exist_ok=True)
    identity = {"run_id": run_id, "desktop_name": run_id, "runtime_root": str(CLIENT.resolve())}
    # CreateProcess inherits the launcher environment with only these bridge-specific changes.
    for key in ("ENABLED", "HOST", "PORT", "TOKEN"):
        os.environ.pop(f"MINECLIENT_BRIDGE_{key}", None)
    for key, value in identity.items():
        os.environ[f"MINECLIENT_BRIDGE_{key.upper()}"] = value
    os.environ["MINECLIENT_BRIDGE_EVIDENCE_ROOT"] = str(evidence)
    os.environ["MINECLIENT_BRIDGE_ISOLATED_INPUT"] = "true"

    user = ctypes.WinDLL("user32", use_last_error=True)
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    user.CreateDesktopW.argtypes = [wintypes.LPCWSTR, wintypes.LPCWSTR, ctypes.c_void_p,
                                    wintypes.DWORD, wintypes.DWORD, ctypes.c_void_p]
    user.CreateDesktopW.restype = wintypes.HANDLE
    user.CloseDesktop.argtypes = [wintypes.HANDLE]
    kernel.CreateProcessW.argtypes = [wintypes.LPCWSTR, wintypes.LPWSTR, ctypes.c_void_p, ctypes.c_void_p,
                                      wintypes.BOOL, wintypes.DWORD, ctypes.c_void_p, wintypes.LPCWSTR,
                                      ctypes.POINTER(StartupInfo), ctypes.POINTER(ProcessInfo)]
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    kernel.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]

    desktop = user.CreateDesktopW(run_id, None, None, 0, 0x01FF, None)
    if not desktop:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        with instance_staging(BRIDGE) as staging:
            args_file = staging / "java-arguments.txt"
            args_file.write_text("".join(json.dumps(arg, ensure_ascii=False) + "\n" for arg in command[1:]),
                                 encoding="utf-8")
            startup = StartupInfo()
            startup.size = ctypes.sizeof(startup)
            startup.desktop = rf"WinSta0\{run_id}"
            process = ProcessInfo()
            native_command = ctypes.create_unicode_buffer(subprocess.list2cmdline([command[0], f"@{args_file}"]))
            if not kernel.CreateProcessW(command[0], native_command, None, None, False,
                                         subprocess.CREATE_NO_WINDOW, None, str(CLIENT),
                                         ctypes.byref(startup), ctypes.byref(process)):
                raise ctypes.WinError(ctypes.get_last_error())
            kernel.CloseHandle(process.thread)
            session = {**identity, "host": host, "port": port, "process_id": process.pid}
            try:
                atomic_json(SESSION, session, staging)
                print(f"Bridge 已启动，使用 {CLIENT}。用 --request status --wait 120 等待连接。", flush=True)
            finally:
                try:
                    return_code = wait_for_exit(kernel, process.process, session)
                finally:
                    SESSION.unlink(missing_ok=True)
                    kernel.CloseHandle(process.process)
            return return_code
    finally:
        user.CloseDesktop(desktop)


def wait_for_exit(kernel, handle, session):
    while True:
        try:
            result = kernel.WaitForSingleObject(handle, 250)
            if result == 0:
                code = wintypes.DWORD()
                if not kernel.GetExitCodeProcess(handle, ctypes.byref(code)):
                    raise ctypes.WinError(ctypes.get_last_error())
                return code.value
            if result != 258:
                raise ctypes.WinError(ctypes.get_last_error())
        except KeyboardInterrupt:
            try:
                checked_status(session)
                exchange(session, "close")
            except (OSError, ValueError, http.client.HTTPException) as error:
                print(f"Bridge 暂时无法退出，客户端仍持有实例锁：{error}", file=sys.stderr, flush=True)


def main():
    parser = client_parser(__doc__)
    parser.add_argument("--request", choices=READ + WRITE, help="向当前 AI 测试客户端发送单次请求")
    parser.add_argument("--data", type=json.loads, help="请求的 JSON 对象")
    parser.add_argument("--output", type=Path, help="frame 输出路径（默认保存至 .minecraft-bridge/captures）")
    parser.add_argument("--wait", type=int, default=0, metavar="SECONDS", help="等待 Bridge 就绪的秒数")
    args = parser.parse_args()
    if args.wait < 0:
        parser.error("--wait 不能为负数")
    if args.request:
        if args.prepare or args.repair or args.rebuild or args.username or args.optional:
            parser.error("--request 仅用于控制已启动的客户端")
        if args.output is not None and args.request != "frame":
            parser.error("--output 仅用于 frame")
        if args.data is not None:
            if not isinstance(args.data, dict) or args.request in READ and args.request != "state":
                parser.error("--data 需要该请求支持的 JSON 对象")
            if args.request == "state" and (set(args.data) != {"radius"}
                    or type(args.data["radius"]) is not int or not 1 <= args.data["radius"] <= 32):
                parser.error("state 只接受 1–32 的 radius")
        return control(args)
    if args.data is not None or args.output is not None or args.wait:
        parser.error("--data、--output 和 --wait 需要 --request")
    return run_client(parser, args, Path(__file__), launch)


if __name__ == "__main__":
    sys.exit(main())
