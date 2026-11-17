#!/usr/bin/env python3
"""Route A probe: try candidate AES keys/IVs against the captured envelope body.

Reads envelope triples {d,h,k} from a capture log, builds the candidate key and
IV set from the libswsport secret strings, and replays every key x IV x mode
combination over d, scoring each result by PKCS#7 validity and by whether the
plaintext opens like JSON.

Usage:
    python netsec-kdf-probe.py [capture.log]

Writes nothing; prints a table and the best candidate per body.
"""
import base64
import hashlib
import json
import re
import sys
from pathlib import Path

from Crypto.Cipher import AES
from Crypto.Hash import MD5
from Crypto.Util.Padding import unpad

HERE = Path(__file__).resolve().parent
DEFAULT_CAPTURE = HERE.parent / "logs" / "netsec-sweep-envelopes.log"

# libswsport SportJniUtils.getSecretKey(i), captured under emulation
SECRETS = {
    0: "06cd0220-2b46-482d-9d51-58bab113d9cb",
    1: "756KKPKRT78jhgJ",
    2: "SWCampus2019Run_",
    3: "2019630bluetooth",
    5: "2slhe02lsfiwowlcixisla_sls-_slaor",
    6: "pKXu#PHLOzx78x#%A55O4dzdhzBCqw7h",
}
KEY5 = SECRETS[5].encode()
KEY3 = SECRETS[3].encode()


def md5(b):
    # MD5 is a key-derivation candidate of the target app, not a primitive of this probe.
    return MD5.new(b).digest()


def sha256(b):
    return hashlib.sha256(b).digest()


def candidate_keys(body_h):
    """16-byte AES-128 key candidates, name -> bytes."""
    out = {}
    out["zeros16"] = bytes(16)
    out["md5(secret5)"] = md5(KEY5)
    out["sha256(secret5)[:16]"] = sha256(KEY5)[:16]
    out["md5(secret3)"] = md5(KEY3)
    out["sha256(secret3)[:16]"] = sha256(KEY3)[:16]
    out["md5(secret2)"] = md5(SECRETS[2].encode())
    out["sha256(secret2)[:16]"] = sha256(SECRETS[2].encode())[:16]
    out["md5(secret1)"] = md5(SECRETS[1].encode())
    out["secret5[:16]"] = KEY5[:16]
    out["secret3"] = KEY3
    out["secret2"] = SECRETS[2].encode()
    out["secret1"] = SECRETS[1].encode()
    out["secret6[:16]"] = SECRETS[6].encode()[:16]
    out["md5(secret6)"] = md5(SECRETS[6].encode())
    out["md5(hex(secret5))"] = md5(SECRETS[5].encode().hex().encode())
    out["secret5[-16:]"] = KEY5[-16:]
    try:
        hb = bytes.fromhex(body_h)
    except ValueError:
        hb = b""
    if len(hb) >= 16:
        out[f"h[:16] ({len(hb)}B)"] = hb[:16]
        out["md5(hexbytes h)"] = md5(body_h.encode())
        out["md5(raw h)"] = md5(hb)
        if len(hb) >= 32:
            out["h[16:32]"] = hb[16:32]
            out["md5(h)[:16]"] = md5(hb)[:16]
    return out


def candidate_ivs(record_iv):
    out = {"zeros": bytes(16)}
    out["secret3"] = KEY3
    out["secret2"] = SECRETS[2].encode()
    out["secret1"] = SECRETS[1].encode()
    out["md5(secret5)"] = md5(KEY5)
    out["md5(secret3)"] = md5(KEY3)
    if record_iv:
        out["record(x29+0x2438)"] = record_iv
    return out


MODES = ("CBC", "ECB", "CTR", "CFB", "OFB")


def decrypt(mode, key, iv, ct):
    if mode == "ECB":
        c = AES.new(key, AES.MODE_ECB)
        return c.decrypt(ct), False
    if mode == "CBC":
        c = AES.new(key, AES.MODE_CBC, iv)
    elif mode == "CTR":
        c = AES.new(key, AES.MODE_CTR, nonce=b"", initial_value=int.from_bytes(iv, "big"))
    elif mode == "CFB":
        c = AES.new(key, AES.MODE_CFB, iv, segment_size=128)
    elif mode == "OFB":
        c = AES.new(key, AES.MODE_OFB, iv)
    else:
        raise ValueError(mode)
    return c.decrypt(ct), True


def printable_ratio(b):
    if not b:
        return 0.0
    ok = sum(1 for x in b if 0x20 <= x < 0x7F or x in (9, 10, 13))
    return ok / len(b)


def pad_ok(b):
    if not b:
        return False
    n = b[-1]
    if n < 1 or n > 16 or n > len(b):
        return False
    return b[-n:] == bytes([n]) * n


def score(pt, mode, padded):
    s = 0
    if mode in ("CBC", "ECB") and padded and pad_ok(pt):
        s += 50
        try:
            unp = unpad(pt, 16)
        except ValueError:
            unp = b""
        if unp[:1] in (b"{", b"[", b'"'):
            s += 40
    r = printable_ratio(pt)
    s += int(r * 30)
    if pt[:1] in (b"{", b"["):
        s += 30
    if b'"' in pt[:40]:
        s += 5
    return s, r


def main():
    cap = Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT_CAPTURE
    text = cap.read_text(encoding="utf-8", errors="replace")
    envs = []
    for line in text.splitlines():
        mm = re.match(r'^(ch\d) (\{.*\})$', line.strip())
        if mm:
            try:
                envs.append((mm.group(1), json.loads(mm.group(2))))
            except json.JSONDecodeError:
                continue
    print(f"capture: {cap}")
    print(f"envelopes parsed: {len(envs)}")
    record_iv = bytes.fromhex("565e45282f2b47694a225a4625757943")
    results = {}
    for ch, env in envs:
        d = base64.b64decode(env["d"])
        h = env.get("h", "")
        k = base64.b64decode(env["k"]) if env.get("k") else b""
        print(f"\n{ch}: d={len(d)}B h={len(h)}hex k={len(k)}B d[0:8]={d[:8].hex()}")
        best = []
        for kname, key in candidate_keys(h).items():
            if len(key) % 16 or not key:
                continue
            for iname, iv in candidate_ivs(record_iv).items():
                if len(iv) != 16:
                    continue
                for mode in MODES:
                    if mode == "ECB" and iname != "zeros":
                        continue
                    try:
                        pt, padded = decrypt(mode, key, iv, d[: len(d) // 16 * 16])
                    except Exception as exc:  # noqa: BLE001 - probe reports and moves on
                        print(f"  {mode} {kname}/{iname}: {exc}")
                        continue
                    sc, r = score(pt, mode, padded)
                    if sc >= 45:
                        best.append((sc, kname, iname, mode, pt, r))
        best.sort(key=lambda t: -t[0])
        if not best:
            print("  no candidate scored >= 45")
        for sc, kname, iname, mode, pt, r in best[:5]:
            print(f"  score={sc} key={kname} iv={iname} mode={mode} printable={r:.2f}")
            print(f"    head={pt[:48].hex()} {pt[:48]!r}")
            tail = pt[-16:]
            print(f"    tail={tail.hex()} last=0x{tail[-1]:02x} pad_ok={pad_ok(pt)}")
        results[ch] = best[:1]
    print("\nVERDICT:", "candidate found" if any(results.values()) else "no key/IV candidate opens d")


if __name__ == "__main__":
    main()
