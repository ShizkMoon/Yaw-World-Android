#!/usr/bin/env python3
"""把原生层（docs/21）得出的网关事实补进 analysis/api/endpoint-catalog.json 的 evidence 字段。

约束（按任务简报）：只写 evidence，不改结构 —— 端点记录的 key 集合、顶层 key 集合、
数组长度、其它字段的值都不动，只在每个端点的 evidence 对象里增加一个 `native_gateway`。

事实来源（全部为 jadx 反编译 + 文档 §3）：
  * NativeNetworkGatewayUrls.resolve()      domain -> host
  * NativeNetworkGatewayUrls.isNormal()     url.contains(NORMAL_URL[i])
  * NativeNetworkPlainBodyPaths              两个明文 body 路径
  * NativeNetworkGatewayBodyNormalizer       api/obs/temporary 的 body 先 trim
  * NativeNetworkGatewayCipher.encryptString / decryptResponse
  * NeteaseManager                          永远走易盾 0 号通道

用法: ./work/venv/bin/python work/patch_catalog_evidence.py          （cwd = analysis/native）
      ./work/venv/bin/python work/patch_catalog_evidence.py --check  # 只校验不写
"""
import json
import shutil
import sys
import os

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
CATALOG = os.path.join(ROOT, "analysis/api/endpoint-catalog.json")
BACKUP = os.path.join(os.path.dirname(__file__), "..", "reports", "endpoint-catalog.before-native.json")

NORMAL_URL = [
    "api/v76/datacollection/verify", "api/v70260/datacollection/ad/pv",
    "api/v76/startup/pv", "api/v76/datacollection/err_log",
    "api/v76/datacollection/share", "api/v76/datacollection/pv",
    "https://aip.baidubce.com/oauth/2.0/token",
    "https://aip.baidubce.com/rest/2.0/face/v3/detect",
    "api/v620/datacollection/geetest/deviceVerify",
    "api/yqb/v650/encryptData", "api/baodai/v650/encryptData",
    "policyBase/baseAPI/sportResource", "policyBase/baseAPI/sportMyPagePolicy",
    "ec-scene/api/getPidAndTid", "api/lujijin/v61200/encryptData",
    "api/bingbird/v1/unionlogin", "api/v70100/run/facecheck/save",
    "api/v70240/run/pv", "api/v70380/run/alipay/auth",
]
HOSTS = {
    "run": "https://run.gxapp.iydsj.com",
    "discovery": "https://discovery.gxapp.iydsj.com",
    "dataCollection": "https://datapoint.gxapp.iydsj.com",
    "activity": "http://api.physictool.iydsj.com",
    "partner": "https://partner.iydsj.com",
}
PLAIN_EXACT = {"/api/v4/upload/image/2", "/api/v70300/dynamic/exposure"}
OBS_FRAGMENT = "api/obs/temporary"


def gateway(path, domain, method):
    url = HOSTS.get(domain, "") + path
    is_normal = any(p in url for p in NORMAL_URL)
    plain_body = path in PLAIN_EXACT
    trim = OBS_FRAGMENT in path.lower()
    if trim:
        body = "trim_then_encrypt"
    elif plain_body:
        body = "not_encrypted"
    elif method == "POST":
        body = "encrypted"
    else:
        body = "n/a (no body)"
    return {
        "resolved_url": url,
        "is_normal": is_normal,
        "header_sign": "plain" if is_normal else "netease_whitebox_envelope",
        "request_body": body,
        "response_decryption": "off" if is_normal else "on",
        "netease_channel": 0,
        "source": "docs/21-native-layer-reverse.md §3.3; analysis/native/reports/catalog-isnormal-analysis.txt",
    }


def snapshot(d):
    """用于校验结构未变的指纹：只取 key 形状与除 evidence 之外的值。"""
    top = {k: (len(v) if isinstance(v, (list, dict)) else v) for k, v in d.items()}
    eps = [tuple(sorted(e.keys())) for e in d["endpoints"]]
    ev = [tuple(sorted(e["evidence"].keys())) for e in d["endpoints"]]
    others = [json.dumps({k: v for k, v in e.items() if k != "evidence"}, sort_keys=True, ensure_ascii=False)
              for e in d["endpoints"]]
    return top, eps, ev, others


def main():
    check = "--check" in sys.argv
    raw = open(CATALOG, encoding="utf-8").read()
    cat = json.loads(raw)
    before = snapshot(cat)

    if not check:
        shutil.copyfile(CATALOG, os.path.abspath(BACKUP))

    changed = 0
    for e in cat["endpoints"]:
        ev = e.setdefault("evidence", {})
        new = gateway(e["path"], e["domain"], e.get("method") or "GET")
        if ev.get("native_gateway") != new:
            ev["native_gateway"] = new
            changed += 1

    if check:
        print(f"[check] 待更新端点: {changed}")
        return

    out = json.dumps(cat, ensure_ascii=False, indent=2) + "\n"
    open(CATALOG, "w", encoding="utf-8").write(out)

    # 结构校验：端点 key 集合、顶层长度、除 evidence 外的所有值必须原样
    after = snapshot(json.load(open(CATALOG, encoding="utf-8")))
    assert after[0] == before[0], "顶层结构变化"
    assert after[1] == before[1], "端点 key 集合变化"
    assert after[3] == before[3], "evidence 之外的字段被改动"
    gained = {tuple(sorted(set(a) - set(b))) for a, b in zip(after[2], before[2])}
    print(f"[ok] 更新 {changed} 个端点的 evidence；新增 key 集合: {gained}")
    print(f"[ok] 备份: {os.path.relpath(BACKUP, ROOT)}")


if __name__ == "__main__":
    main()
