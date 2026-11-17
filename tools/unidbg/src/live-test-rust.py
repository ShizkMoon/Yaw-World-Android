"""Live-test the Rust campusrun-core envelope encrypt against the real server."""
import hashlib
import json
import subprocess
import time
import uuid

import requests

CORE_EXE = "core/target/debug/test_encrypt.exe"
BASE = "http://run.gxapp.iydsj.com"
SALT = "2slhe02lsfiwowlcixisla_sls-_slaor"


def _load_session() -> dict:
    try:
        with open("runner/state/session.json") as f:
            return json.load(f)
    except (FileNotFoundError, json.JSONDecodeError) as e:
        print(f"session: {e}")
        return {}


SESSION: dict = _load_session()
UID = SESSION.get("uid", 0)
TOKEN = SESSION.get("token", "")
DEVICE = SESSION.get("device", {})


def rust_encrypt(body: str) -> str:
    p = subprocess.run(
        [CORE_EXE, body],
        check=False,
        capture_output=True,
        text=True,
        cwd="C:/Repos/sports-world-campus-analysis",
    )
    return p.stdout.strip()


def token_sign(uid: int, token: str, ts: str) -> str:
    raw = f"timeStamp={ts}&token={token}&uid={uid}{SALT}".encode()
    return hashlib.new("md5", raw, usedforsecurity=False).hexdigest()


def build_headers(ts: str) -> dict:
    h = {}
    h["Accept"] = "application/json"
    h["Content-Type"] = "application/json"
    h["appVersion"] = DEVICE.get("appVersion", "")
    h["osType"] = "0"
    h["DeviceId"] = DEVICE.get("deviceId", "")
    h["osVersion"] = DEVICE.get("osVersion", "")
    h["deviceName"] = DEVICE.get("deviceName", "")
    h["IMEI"] = ""
    h["logicPixel"] = DEVICE.get("logicPixel", "")
    h["physicPixel"] = DEVICE.get("physicPixel", "")
    h["androidId"] = ""
    h["blMac"] = ""
    h["wifiMac"] = ""
    h["cpuModel"] = DEVICE.get("cpuModel", "")
    h["isRoot"] = "0"
    h["appUpdateTime"] = DEVICE.get("appUpdateTime", "")
    h["appInstallTime"] = DEVICE.get("appInstallTime", "")
    h["nonce"] = str(uuid.uuid4())
    h["timeStamp"] = ts
    h["CustomDeviceId"] = ""
    h["uid"] = str(UID)
    h["token"] = TOKEN
    h["tokenSign"] = token_sign(UID, TOKEN, ts)
    return h


def main() -> None:
    ts = str(int(time.time() * 1000))
    headers = build_headers(ts)

    sign_json = json.dumps(headers)
    headers["headerSign"] = rust_encrypt(sign_json)

    body_plain = json.dumps({"rrid": 1368305053})
    wire_body = rust_encrypt(body_plain)
    print(f"wire_body={wire_body[:80]}...")

    url = BASE + "/api/v70260/runnings/get_one_record"
    try:
        resp = requests.post(url, data=wire_body.encode(), headers=headers, timeout=15)
        print(f"HTTP {resp.status_code} len={len(resp.content)}")
        print(repr(resp.content[:400]))
    except requests.RequestException as e:
        print(f"error: {e}")


if __name__ == "__main__":
    main()
