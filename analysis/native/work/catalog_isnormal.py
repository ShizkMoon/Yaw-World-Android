#!/usr/bin/env python3
"""对 analysis/api/endpoint-catalog.json 里每个端点判定 hybrid 网关的两条"明文"闸门。

判据全部取自 jadx 反编译的 business.dex（只读引用，不改动 catalog）：
  A. isNormal       NativeNetworkGatewayUrls.isNormal(url)  -> url.contains(NORMAL_URL[i])
                    NORMAL_URL 来自 net/CommonServerManager.java:36-54（19 条）
  B. plainBodyPath  NativeNetworkPlainBodyPaths.exactRelativePaths()
                    -> {"/api/v4/upload/image/2", "/api/v70300/dynamic/exposure"}
  C. obsBodyTrim    NativeNetworkGatewayBodyNormalizer 对 path 含 "api/obs/temporary"
                    （忽略大小写）的 bodyText 做 trim，其余原样

isNormal 决定三件事：headerSign 是否加密（false=加密）、body 是否加密、needDecryptResponse。
一条路径两次子串匹配（encoded 与 decoded）都算，宁可在报告里多列不可漏列。

用法: ./work/venv/bin/python work/catalog_isnormal.py   （cwd = analysis/native）
输出: 纯文本，写入 reports/catalog-isnormal-analysis.txt
"""
import json
import os

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
CATALOG = os.path.join(ROOT, "analysis/api/endpoint-catalog.json")

# net/CommonServerManager.java:36-54
NORMAL_URL = [
    "api/v76/datacollection/verify",
    "api/v70260/datacollection/ad/pv",
    "api/v76/startup/pv",
    "api/v76/datacollection/err_log",
    "api/v76/datacollection/share",
    "api/v76/datacollection/pv",
    "https://aip.baidubce.com/oauth/2.0/token",
    "https://aip.baidubce.com/rest/2.0/face/v3/detect",
    "api/v620/datacollection/geetest/deviceVerify",
    "api/yqb/v650/encryptData",
    "api/baodai/v650/encryptData",
    "policyBase/baseAPI/sportResource",
    "policyBase/baseAPI/sportMyPagePolicy",
    "ec-scene/api/getPidAndTid",
    "api/lujijin/v61200/encryptData",
    "api/bingbird/v1/unionlogin",
    "api/v70100/run/facecheck/save",
    "api/v70240/run/pv",
    "api/v70380/run/alipay/auth",
]

# hybrid/channel_runtime/net/NativeNetworkGatewayUrls.java resolve()
HOSTS = {
    "run": "https://run.gxapp.iydsj.com",
    "discovery": "https://discovery.gxapp.iydsj.com",
    "dataCollection": "https://datapoint.gxapp.iydsj.com",
    "activity": "http://api.physictool.iydsj.com",
    "partner": "https://partner.iydsj.com",
}

# NativeNetworkPlainBodyPaths.exactRelativePaths()
PLAIN_EXACT = ["/api/v4/upload/image/2", "/api/v70300/dynamic/exposure"]
PLAIN_FRAGMENTS = ["api/obs/temporary"]


def is_normal(url):
    """CommonServerManager.NORMAL_URL 的 contains 语义（两次子串匹配都算）。"""
    hits = [p for p in NORMAL_URL if p in url]
    return bool(hits), hits


def main():
    cat = json.load(open(CATALOG))
    eps = cat["endpoints"]
    out = []
    w = out.append

    w("# endpoint-catalog.json × hybrid 网关明文闸门 判定表")
    w("# 生成: analysis/native/work/catalog_isnormal.py（只读 catalog，不写回）")
    w(f"# catalog endpoints = {len(eps)}；NORMAL_URL = {len(NORMAL_URL)} 条；PLAIN_EXACT = {PLAIN_EXACT}")
    w("")

    hit_eps = []
    plain_eps = []
    obs_eps = []
    for e in eps:
        host = HOSTS.get(e["domain"])
        if host is None:
            w(f"!! 未知 domain {e['domain']!r} for {e['id']}")
            continue
        url = host + e["path"]
        normal, hits = is_normal(url)
        rec = {"id": e["id"], "url": url, "isNormal": normal, "hits": hits}
        if normal:
            hit_eps.append(rec)
        if e["path"] in PLAIN_EXACT:
            plain_eps.append(e["id"])
        if any(f in e["path"] for f in PLAIN_FRAGMENTS):
            obs_eps.append(e["id"])

    w(f"## A. 命中 NORMAL_URL 的端点（isNormal=true → headerSign/body 明文、响应不解密）")
    if not hit_eps:
        w(f"    0 / {len(eps)} 个端点命中。")
        w("    说明：catalog 里 69 个端点全部走加密通道（headerSign 为易盾密文、body 为密文、")
        w("    响应解密）；datacollection/verify、geetest、encryptData、alipay/auth、unionlogin")
        w("    这些明文接口不在 Dart AOT 内（与 absent_flows / login_boundary 一致 —— 登录与")
        w("    验证码链路由原生 Java/Kotlin + 独立 OkHttp 客户端承担）。")
    else:
        for r in hit_eps:
            w(f"    {r['id']}  {r['url']}  hits={r['hits']}")
        if len(hit_eps) != len(eps):
            w(f"    其余 {len(eps)-len(hit_eps)} 个端点 isNormal=false → 全加密。")
    w("")

    w("## B. 命中 plainBodyRelativePaths 的端点（body 不加密，但 headerSign 仍按 isNormal 处理）")
    for i in plain_eps:
        w(f"    {i}")
    if not plain_eps:
        w("    无")
    w("")

    w("## C. path 含 api/obs/temporary 的端点（body 先 trim 再加密）")
    for i in obs_eps:
        w(f"    {i}")
    if not obs_eps:
        w("    无")
    w("")

    w("## 相邻结论（供 catalog 的 transport 复用）")
    w("  - body 加密闸门: compose() 里为 `needEncryptBody && method==POST && normalizedBody.len>0`；")
    w("    Dart 侧传入的 needEncryptBody 恒为 false（见 docs/09 的 gatewayNeedEncryptBody 反演，")
    w("    `!skipBodyEncryption && !shouldEncryptBody(...) && !plainBodyPathMatches(...)` 恒为 false 分支），")
    w("    所以 hybrid 请求体本身以明文 JSON 发出，加密的只有 headerSign。")
    w("  - Dart→native 的 bodyText 先经 NativeNetworkGatewayBodyNormalizer：只有 C 组做 trim。")
    w("  - Content-Length 参与 headerSign 的 JSON，但签名后从 finalHeaders 删除。")
    w("")

    text = "\n".join(out) + "\n"
    print(text, end="")
    dst = os.path.join(os.path.dirname(__file__), "..", "reports", "catalog-isnormal-analysis.txt")
    open(os.path.abspath(dst), "w").write(text)


if __name__ == "__main__":
    main()
