# 登录态提取：把模拟器 debug 包的 SharedPreferences 变成 Windows 侧实验用的登录参数文件。
# 本脚本是 Windows 侧的提取者（产物供 .scratch/ 草稿验证使用），三态：
#   1) .agents/secrets/session.json 存在且 token 非空 -> 直接用（打印脱敏摘要，退出 0）
#   2) 文件缺失 / 失效 / --force                      -> 确保模拟器在线，adb run-as 拉两份
#      prefs 存进 .agents/secrets/，解析后写参数文件
#   3) app 未登录（session 键缺失或 token 空）        -> 退出码 2，提示走 fill-login 技能
# token 只落盘（.agents/secrets/，gitignore），从不进 stdout；账号只打印掩码。
# 参数文件形状见本目录 SKILL.md 的「产物形状」一节。

import argparse
import json
import os
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

# 摘要文案含中文，Windows 控制台默认 cp1252 会崩，统一走 UTF-8
sys.stdout.reconfigure(encoding="utf-8")
sys.stderr.reconfigure(encoding="utf-8")

# scripts/ -> extract-session/ -> skills/ -> .agents/，与 fill-login 同一布局
AGENTS_DIR = os.path.normpath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
SECRETS_DIR = os.path.join(AGENTS_DIR, "secrets")
PARAMS_FILE = os.path.join(SECRETS_DIR, "session.json")
STORE_FILE = os.path.join(SECRETS_DIR, "session_store.xml")
IDENTITY_FILE = os.path.join(SECRETS_DIR, "device_identity.xml")

PKG = "com.campusrun.client.debug"

SDK = os.environ.get(
    "ANDROID_SDK_ROOT",
    r"C:\Users\Administrator\AppData\Local\Android\Sdk",
)
ADB = os.environ.get("ADB", os.path.join(SDK, "platform-tools", "adb.exe"))
EMULATOR = os.environ.get("EMULATOR", os.path.join(SDK, "emulator", "emulator.exe"))
AVD = os.environ.get("AVD_NAME", "campusrun_test")

BOOT_TIMEOUT_SECONDS = 240
ADB_TIMEOUT_SECONDS = 60


def adb(*args, timeout=ADB_TIMEOUT_SECONDS):
    """跑 adb，捕获原始字节（exec-out 不过 pty，行尾与编码都原样），失败抛 RuntimeError。"""
    cmd = [ADB]
    if os.environ.get("ANDROID_SERIAL"):
        cmd += ["-s", os.environ["ANDROID_SERIAL"]]
    cmd += list(args)
    res = subprocess.run(cmd, capture_output=True, timeout=timeout)
    if res.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args[:3])} failed: {res.stderr.decode(errors='replace').strip()[:200]}")
    return res.stdout


def device_states():
    """{'serial': state}，跳过 adb devices 输出的表头与守护进程提示行。"""
    out = adb("devices").decode(errors="replace")
    states = {}
    for line in out.splitlines():
        parts = line.strip().split("\t")
        if len(parts) == 2 and parts[1] in ("device", "offline", "unauthorized"):
            states[parts[0]] = parts[1]
    return states


def wait_for_boot(serial):
    """设备出现后再等 sys.boot_completed=1，避免 stat 早期把还在开机的设备当可用。"""
    deadline = time.time() + BOOT_TIMEOUT_SECONDS
    while time.time() < deadline:
        try:
            out = adb("-s", serial, "shell", "getprop", "sys.boot_completed").decode().strip()
            if out == "1":
                return
        except RuntimeError:
            pass  # 设备刚挂上短暂 offline，轮询重试
        time.sleep(3)
    raise RuntimeError(f"emulator {serial} did not finish booting in {BOOT_TIMEOUT_SECONDS}s")


def ensure_device():
    """拿一个可用的设备：显式 ANDROID_SERIAL 只校验；没有设备就拉起 AVD 并等开机。"""
    states = device_states()
    serial = os.environ.get("ANDROID_SERIAL")
    if serial:
        if states.get(serial) != "device":
            raise RuntimeError(f"{serial} is {states.get(serial, 'absent')}, not usable")
        return serial
    ready = [name for name, state in states.items() if state == "device"]
    if ready:
        return ready[0]
    if not os.path.isfile(EMULATOR):
        raise RuntimeError(
            f"no device attached and emulator binary not found at {EMULATOR}; "
            "start one yourself (android-emulator 工具或手动) and re-run"
        )
    print(f"ok    no device attached; starting emulator {AVD}")
    subprocess.Popen(
        [EMULATOR, "-avd", AVD],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        creationflags=getattr(subprocess, "DETACHED_PROCESS", 0),
    )
    deadline = time.time() + BOOT_TIMEOUT_SECONDS
    while time.time() < deadline:
        states = device_states()
        emulators = [name for name in states if name.startswith("emulator-") and states[name] == "device"]
        if emulators:
            wait_for_boot(emulators[0])
            return emulators[0]
        time.sleep(3)
    raise RuntimeError(f"no emulator came up in {BOOT_TIMEOUT_SECONDS}s")


def pull_prefs():
    """run-as 拉两份 prefs 原样字节存进 .agents/secrets/，返回 (store_bytes, identity_bytes)。"""
    try:
        store = adb("exec-out", "run-as", PKG, "cat", "shared_prefs/session_store.xml")
    except RuntimeError as error:
        if "No such file" in str(error):
            return None, None  # app 装了但从未登录过：连 session_store.xml 都还没有
        raise
    identity = adb("exec-out", "run-as", PKG, "cat", "shared_prefs/device_identity.xml")
    return store, identity


def string_entry(xml_bytes, key):
    """SharedPreferences XML 里 <string name="key"> 的文本（含实体解码），没有返回 None。"""
    root = ET.fromstring(xml_bytes)
    node = root.find(f".//string[@name='{key}']")
    return node.text if node is not None else None


def mask(account):
    """账号掩码：前三后二，中间 ***；太短就整体 ***。通用掩码（原与已退役 CLI 的 mask 同形）。"""
    if len(account) <= 4:
        return "***"
    return f"{account[:3]}***{account[-2:]}"


def parse_params(store_bytes, identity_bytes):
    """两份 XML -> 登录参数 dict；app 未登录（token 空）返回 None，其余形状漂移就地报错。"""
    session_text = string_entry(store_bytes, "session") if store_bytes is not None else None
    if session_text is None or not session_text.strip():
        return None
    user = json.loads(session_text)
    token = user.get("token")
    if not isinstance(token, str) or not token:
        return None
    uid = user.get("uid")
    if not isinstance(uid, int):
        raise RuntimeError("session_store.xml 的 UserSession.uid 不是数字，形状与已知版本不符")
    raw_unid = user.get("unid")
    try:
        unid = int(str(raw_unid)) if raw_unid not in (None, "") else 0
    except ValueError:
        unid = 0
    server = user.get("server")
    device_id = string_entry(identity_bytes, "device_id")
    if not device_id or not device_id.strip():
        raise RuntimeError("device_identity.xml 没有 device_id 条目，无法绑定设备身份")
    return {
        "token": token,
        "uid": uid,
        "account": str(user.get("account") or ""),
        "unid": unid,
        "server": server if isinstance(server, str) and server else None,
        "device_id": device_id.strip(),
    }


def load_params_file():
    """读现有参数文件；损坏或 token 空按无效处理（返回 None），交由拉取路径修复。"""
    try:
        with open(PARAMS_FILE, encoding="utf-8") as handle:
            params = json.load(handle)
    except (OSError, json.JSONDecodeError):
        return None
    if not isinstance(params, dict) or not params.get("token") or not params.get("device_id"):
        return None
    return params


def report(params, source):
    pulled = ""
    if os.path.isfile(STORE_FILE):
        pulled = f"，prefs 拉取于 {time.strftime('%Y-%m-%d %H:%M', time.localtime(os.path.getmtime(STORE_FILE)))}"
    print(
        f"ok    {source}: uid={params['uid']} account={mask(params['account'])} "
        f"unid={params['unid']} deviceId={params['device_id']}{pulled}"
    )


def check():
    """--check：只报告三件事（参数文件、设备、登录态），不写任何文件。"""
    params = load_params_file()
    if params:
        report(params, "params")
        return 0
    print(f"MISS  {PARAMS_FILE} 不存在或无效（token / device_id 缺失）")
    try:
        states = device_states()
        ready = [name for name, state in states.items() if state == "device"]
        if not ready:
            print("MISS  无可用设备（模拟器未开）")
            return 1
        store, _ = pull_prefs()
        session_text = string_entry(store, "session") if store is not None else None
        signed = bool(session_text and session_text.strip())
        print(f"ok    设备 {ready[0]} 在线；app {'已登录' if signed else '未登录'}")
    except RuntimeError as error:
        print(f"MISS  {error}")
        return 1
    return 1


def main():
    parser = argparse.ArgumentParser(
        description="把模拟器 debug 包的登录态提取 .agents/secrets/session.json（Windows 侧实验用登录参数）"
    )
    parser.add_argument("--force", action="store_true", help="已有参数文件也重新拉取")
    parser.add_argument("--check", action="store_true", help="只报告状态，不写文件")
    args = parser.parse_args()
    if args.check:
        return check()

    if not args.force:
        params = load_params_file()
        if params:
            report(params, "params")
            return 0

    serial = ensure_device()
    if os.environ.get("ANDROID_SERIAL") != serial:
        os.environ["ANDROID_SERIAL"] = serial
    print(f"ok    device {serial}")

    store, identity = pull_prefs()
    if store is None:
        print("MISS  app 还没有任何登录痕迹（session_store.xml 不存在）")
        print("      先跑 fill-login 技能填表并提交登录，然后重跑本脚本")
        return 2
    os.makedirs(SECRETS_DIR, exist_ok=True)
    with open(STORE_FILE, "wb") as handle:
        handle.write(store)
    with open(IDENTITY_FILE, "wb") as handle:
        handle.write(identity)

    params = parse_params(store, identity)
    if params is None:
        print("MISS  app 未登录（session 键缺失或 token 为空）")
        print("      先跑 .agents/skills/fill-login 填表并提交（滑块由 app 自动过），然后重跑本脚本")
        return 2

    with open(PARAMS_FILE, "w", encoding="utf-8") as handle:
        json.dump(params, handle, ensure_ascii=False, indent=2)
        handle.write("\n")
    report(params, "imported")
    return 0


if __name__ == "__main__":
    sys.exit(main())
