#!/usr/bin/env python3
"""Differential audit: official libnetseckit channel 0 envelope vs the Rust core.

Reads the capture DiffDriver writes (envelope, session key, zero IV, the exact
plaintext the cipher consumed, the /dev/urandom reads behind the RSA padding),
runs `campus_encrypt_debug` on the same body bytes through the Rust cdylib, and
compares the two envelopes leg by leg.

Every leg is checked against an implementation that is neither side's:
PyCryptodome for AES-128-CBC and hashlib for MD5. The RSA leg is checked
forward on the official side (known padding, modulus parsed out of
core/src/crypto.rs); the Rust side is structural only, because the client never
holds the private key.

Usage:
  python tools/unidbg/src/unidbg-envelope-diff.py \
      --official .tmp/unidbg-diff/official.json \
      --core-dll core/target/release/campusrun_core.dll \
      --core-src core/src/crypto.rs \
      --out .tmp/unidbg-diff/diff.json
"""

import argparse
import base64
import ctypes
import hashlib
import json
import re
import sys
from pathlib import Path

from Crypto.Cipher import AES

ZERO_IV = bytes(16)
RSA_E = 65537
K_LEG_LEN = 128
# keyDataFour = 0-4 junk chars + a run of consecutive key chars
# (.agents/knowledge/native-so-boundaries.md; official capture: key
# `$yV}qz#s(vZt5+y)`, field `yV}qz#s(vZt5`).
KD4_MAX_JUNK = 4
KD4_MAX_SLICE = 12
# Total length window of every keyData field, from core/src/crypto.rs
# RESPONSE_KEY_DATA_LEN: the response-key routine at libnetseckit 0x3b4b8 returns
# -2 outside 8..=12, and the server runs that routine over the wrapper of the
# request it received. A field outside the window still decrypts and then costs
# the whole response (HTTP 200, empty body), which is why the length is checked
# here and not just the junk/slice shape.
KD4_LEN_WINDOW = (8, 12)


# --------------------------------------------------------------------- helpers

def b64d(s):
    return base64.b64decode(s)


def md5_hex(data):
    return hashlib.md5(data).hexdigest()


def pkcs7_strip(data):
    if not data or len(data) % 16:
        return None
    pad = data[-1]
    if not 1 <= pad <= 16 or data[-pad:] != bytes([pad]) * pad:
        return None
    return data[:-pad]


def aes_cbc_encrypt(key, plain, iv=ZERO_IV):
    return AES.new(key, AES.MODE_CBC, iv).encrypt(plain)


def aes_cbc_decrypt(key, cipher, iv=ZERO_IV):
    return AES.new(key, AES.MODE_CBC, iv).decrypt(cipher)


def core_modulus(core_src):
    """RSA_MODULUS from core/src/crypto.rs: the key the Rust leg encrypts with."""
    text = core_src.read_text(encoding="utf-8")
    body = re.search(r"pub const RSA_MODULUS: \[u8; 128\] = \[(.*?)\];", text, re.S)
    if not body:
        raise SystemExit(f"RSA_MODULUS not found in {core_src}")
    values = [int(v, 16) for v in re.findall(r"0x([0-9a-fA-F]{2})", body.group(1))]
    if len(values) != 128:
        raise SystemExit(f"RSA_MODULUS has {len(values)} bytes, expected 128")
    return int.from_bytes(bytes(values), "big")


def padding_from_reads(reads):
    """PKCS#1 PS: the 109-byte draw, zero bytes replaced by the 1-byte redraws."""
    if not reads:
        return None
    longest = max(reads, key=lambda r: r["count"])
    if longest["count"] != K_LEG_LEN - 3 - 16:
        return None
    ps = bytearray.fromhex(longest["hex"])
    redraws = [int(r["hex"], 16) for r in reads if r["count"] == 1 and int(r["hex"], 16) != 0]
    at = 0
    for i, value in enumerate(ps):
        if value != 0:
            continue
        if at >= len(redraws):
            return None
        ps[i] = redraws[at]
        at += 1
    return bytes(ps)


def wrapper_template(text):
    """The wrapper JSON with every random value replaced by a placeholder.

    Byte-level comparison of the deterministic skeleton: field order, field
    names, quoting, the platform constant, and whatever sits after the closing
    brace.
    """
    out = text
    for field, placeholder in (
        ("data", "<DATA>"),
        ("keyDataFour", "<KD4>"),
        ("keyDataOne", "<KD1>"),
        ("keyDataThree", "<KD3>"),
        ("keyDataTwo", "<KD2>"),
    ):
        out = re.sub(r'("%s":)("(?:[^"\\]|\\.)*")' % field, r"\1" + f'"{placeholder}"', out, count=1)
    out = re.sub(r'("timeStamp":)\d+', r"\1<TS>", out, count=1)
    return out


def key_slice(field, key):
    """How much of `field` is a substring of the session key, and where."""
    best = ""
    at = -1
    for i in range(len(field)):
        for j in range(i + len(best) + 1, len(field) + 1):
            if field[i:j] in key:
                best = field[i:j]
                at = key.index(best)
    return best, at


def key_data_four_shape(field, key):
    """Split keyDataFour into (junk, key slice), or None if it is not that shape.

    The official field opens with 0-4 printable junk characters and ends with one
    contiguous run of key characters, never the whole key.
    """
    if not field:
        return None
    for junk_len in range(0, KD4_MAX_JUNK + 1):
        junk, rest = field[:junk_len], field[junk_len:]
        if any(not 0x21 <= ord(c) <= 0x7e for c in junk):
            return None
        if 1 <= len(rest) <= KD4_MAX_SLICE and len(rest) < len(key) and rest in key:
            return {"junk": junk, "junk_len": junk_len, "slice": rest,
                    "slice_len": len(rest), "key_at": key.index(rest)}
    return None


# ------------------------------------------------------------------ rust side

class Core:
    def __init__(self, dll):
        self.lib = ctypes.CDLL(str(dll))
        self.lib.campus_encrypt_debug.argtypes = [ctypes.c_char_p]
        self.lib.campus_encrypt_debug.restype = ctypes.c_void_p
        self.lib.campus_encrypt.argtypes = [ctypes.c_char_p]
        self.lib.campus_encrypt.restype = ctypes.c_void_p
        self.lib.campus_free.argtypes = [ctypes.c_void_p]
        self.lib.campus_free.restype = None

    def _call(self, fn, payload):
        raw = ctypes.c_char_p(json.dumps(payload).encode("utf-8"))
        ptr = fn(raw)
        if not ptr:
            raise SystemExit("core returned NULL")
        try:
            return json.loads(ctypes.string_at(ptr).decode("utf-8"))
        finally:
            self.lib.campus_free(ptr)

    def encrypt(self, body, channel="0"):
        return self._call(self.lib.campus_encrypt, {"body": body, "channel": channel})

    def encrypt_debug(self, body, channel="0"):
        return self._call(self.lib.campus_encrypt_debug, {"body": body, "channel": channel})


# --------------------------------------------------------------------- checks

def envelope_member_order(envelope_text):
    """Member names of the raw envelope string, in the order the library wrote them.

    The values are base64, hex, digits and `101`, so no quote inside a value can
    be mistaken for a member name.
    """
    return re.findall(r'"([A-Za-z]+)":', envelope_text)


def envelope_shape(env, label):
    """Field presence, encodings and lengths; shared by both sides."""
    out = {
        "fields": list(env.keys()),
        "p": env.get("p"),
        "t": env.get("t"),
        "h_len": len(env.get("h", "")),
        "h_lower_hex": bool(re.fullmatch(r"[0-9a-f]{32}", env.get("h", ""))),
        "k_len": len(b64d(env.get("k", ""))) if env.get("k") else 0,
        "k_b64_len": len(env.get("k", "")),
        "k_b64_padded": env.get("k", "").endswith("="),
        "d_len": len(b64d(env.get("d", ""))) if env.get("d") else 0,
        "d_multiple_of_16": len(b64d(env.get("d", ""))) % 16 == 0 if env.get("d") else False,
    }
    return out


def analyse_official(case, modulus):
    env = json.loads(case["envelope"])
    key = bytes.fromhex(case["sessionKeyHex"])
    d = b64d(env["d"])
    k = b64d(env["k"])
    plain_padded = b64d(case["plainB64"])

    plain = aes_cbc_decrypt(key, d)
    unpadded = pkcs7_strip(plain)
    wrapper = unpadded.decode("utf-8", "replace") if unpadded is not None else None
    ps = padding_from_reads(case["urandomReads"])
    k_forward = None
    if ps is not None:
        block = b"\x00\x02" + ps + b"\x00" + key
        k_forward = pow(int.from_bytes(block, "big"), RSA_E, modulus).to_bytes(K_LEG_LEN, "big")

    result = {
        "key": case["sessionKey"],
        "key_hex": case["sessionKeyHex"],
        "iv": case["ivHex"],
        "init_calls": case["initCalls"],
        "urandom_reads": [(r["open"], r["count"]) for r in case["urandomReads"]],
        "ps_len": None if ps is None else len(ps),
        "ps_zero": None if ps is None else ps.count(0),
        "envelope": env,
        # The wire order is the order of the raw string the library returned.
        # `envelopeFieldOrder` is not it: DiffDriver builds that from a fastjson
        # JSONObject, which is a HashMap, so it reads `p,d,t,h,k` for any envelope
        # with these five members.
        "envelope_field_order": envelope_member_order(case["envelope"]),
        "shape": envelope_shape(env, "official"),
        "d": d,
        "k": k,
        "plain_padded": plain_padded,
        "wrapper": wrapper,
        "plain_reconstructed_equals_decrypt": b64d(case["plainB64"]) == plain,
        "h_matches_md5": wrapper is not None and md5_hex(unpadded) == env["h"],
        "aes_replay_matches_d": plain is not None and aes_cbc_encrypt(key, plain_padded) == d,
        "pkcs7_valid": unpadded is not None,
        "k_forward_ok": k_forward is not None and k_forward == k,
        "k_forward_hex": None if k_forward is None else k_forward[:8].hex(),
        "trailing": None if unpadded is None else unpadded[-1:].decode("latin-1"),
        "json_len": None if unpadded is None else len(unpadded),
        "wrapper_template": None if wrapper is None else wrapper_template(wrapper),
        "block_count": case["blockCount"],
    }
    return result


def analyse_rust(body, modulus, core):
    debug = core.encrypt_debug(body)
    env = json.loads(debug["envelope"])
    key = debug["sessionKey"].encode("utf-8")
    wrapper = debug["wrapper"].encode("utf-8")
    d = b64d(env["d"])
    k = b64d(env["k"])

    decrypted = aes_cbc_decrypt(key, d)
    unpadded = pkcs7_strip(decrypted)
    plain = unpadded.decode("utf-8", "replace") if unpadded is not None else None
    fields = json.loads(plain) if plain else {}

    # The plaintext the plain `campus_encrypt` would produce for the same body,
    # separate call, separate key: structure only.
    plain_env = core.encrypt(body)
    plain_shape = envelope_shape(plain_env, "rust-plain")

    result = {
        "key": debug["sessionKey"],
        "key_hex": key.hex(),
        "envelope": env,
        "envelope_field_order": list(env.keys()),
        "shape": envelope_shape(env, "rust"),
        "plain_call_shape": plain_shape,
        "wrapper": plain,
        "d": d,
        "k": k,
        "json_len": len(wrapper),
        "trailing": unpadded[-1:].decode("latin-1") if unpadded else None,
        "h_matches_md5": unpadded is not None and md5_hex(unpadded) == env["h"],
        "aes_replay_matches_d": unpadded is not None and aes_cbc_encrypt(key, decrypted) == d,
        "pkcs7_valid": unpadded is not None,
        "data_field_is_body_b64": fields.get("data") == base64.b64encode(
            body.encode("utf-8")).decode("ascii"),
        "platform": fields.get("platform"),
        "time_stamp": fields.get("timeStamp"),
        "key_data_four": fields.get("keyDataFour"),
        "key_data_one": fields.get("keyDataOne"),
        "key_data_two": fields.get("keyDataTwo"),
        "key_data_three": fields.get("keyDataThree"),
        "k_below_modulus": int.from_bytes(k, "big") < modulus,
        "k_not_raw_key": k != key,
        "block_count": len(d) // 16,
        "wrapper_template": None if plain is None else wrapper_template(plain),
        "wrapper_fields": list(fields.keys()),
    }
    return result


def compare(official, rust, body):
    body_b64 = base64.b64encode(body.encode("utf-8")).decode("ascii")
    checks = []

    def add(name, ok, detail=""):
        checks.append({"check": name, "ok": bool(ok), "detail": detail})

    p = official["shape"]
    r = rust["shape"]
    # The wire order the official library writes: p,d,t,h,k.
    official_order = official["envelope_field_order"]
    add("envelope_field_set", set(official_order) == set(r["fields"]), f"{official_order} vs {r['fields']}")
    add("envelope_field_order", rust["envelope_field_order"] == official_order,
        f"{official_order} vs {rust['envelope_field_order']}")
    add("envelope_p", p["p"] == r["p"], f"{p['p']} vs {r['p']}")
    add("envelope_t", p["t"] == r["t"], f"{p['t']} vs {r['t']}")
    add("h_len_32", p["h_len"] == r["h_len"] == 32, f"{p['h_len']} vs {r['h_len']}")
    add("h_lower_hex", p["h_lower_hex"] and r["h_lower_hex"])
    add("k_len_128", p["k_len"] == r["k_len"] == K_LEG_LEN, f"{p['k_len']} vs {r['k_len']}")
    add("k_b64_padded", p["k_b64_padded"] and r["k_b64_padded"])
    # `d` is the PKCS#7 length of a plaintext whose four random fields vary in
    # width (official totals run 40..46), so on a short body the two sides can
    # land in adjacent 16-byte buckets. Anything beyond one block means extra
    # bytes went in or came out, which is the divergence this leg is for.
    add("d_len_within_one_block", abs(p["d_len"] - r["d_len"]) <= 16,
        f"{p['d_len']} vs {r['d_len']}")
    # PKCS#7 always adds 1..16 bytes, so an exact multiple still gains a block.
    add("d_len_pads_plaintext",
        p["d_len"] == (official["json_len"] // 16 + 1) * 16
        and r["d_len"] == (rust["json_len"] // 16 + 1) * 16,
        f"{p['d_len']} for {official['json_len']} vs {r['d_len']} for {rust['json_len']}")
    add("d_multiple_of_16", p["d_multiple_of_16"] and r["d_multiple_of_16"])
    add("official_decrypt_loop", official["aes_replay_matches_d"] and official["h_matches_md5"])
    add("rust_decrypt_loop", rust["aes_replay_matches_d"] and rust["h_matches_md5"])
    add("official_data_field", official["wrapper"] is not None
        and json.loads(official["wrapper"])["data"] == body_b64)
    add("rust_data_field", rust["data_field_is_body_b64"])
    add("wrapper_field_order", official["wrapper"] is not None
        and rust["wrapper_fields"] == list(json.loads(official["wrapper"]).keys()),
        f"{list(json.loads(official['wrapper']).keys()) if official['wrapper'] else None}"
        f" vs {rust['wrapper_fields']}")
    add("wrapper_template_equal", official["wrapper_template"] == rust["wrapper_template"],
        "placeholder-substituted byte comparison")
    add("platform_2", json.loads(official["wrapper"])["platform"] == rust["platform"] == 2)
    add("timestamp_digits", len(str(json.loads(official["wrapper"])["timeStamp"]))
        == len(str(rust["time_stamp"])) == 10)
    add("official_ps_109", official["ps_len"] == K_LEG_LEN - 3 - 16, str(official["ps_len"]))
    add("official_k_forward", official["k_forward_ok"],
        f"pow(00 02||PS||00||key, 65537, N)[:8]={official['k_forward_hex']}")
    add("rust_k_below_modulus", rust["k_below_modulus"] and rust["k_not_raw_key"])
    add("plain_encrypt_call_consistent", rust["plain_call_shape"]["k_len"] == K_LEG_LEN
        and rust["plain_call_shape"]["h_len"] == 32)

    kd4 = official["wrapper"] and json.loads(official["wrapper"])["keyDataFour"]
    slice_len, key_at = (None, None)
    if kd4:
        best, at = key_slice(kd4, official["key"])
        slice_len, key_at = len(best), at
    add("official_key_data_four_contains_key",
        bool(kd4) and key_at is not None and (slice_len or 0) >= 1,
        f"{kd4!r} holds {slice_len} key chars at offset {key_at}")
    # Both sides: 0-4 junk chars, then one contiguous key slice of 1-12 chars.
    official_kd4 = key_data_four_shape(kd4, official["key"]) if kd4 else None
    rust_kd4_field = rust["key_data_four"] or ""
    rust_kd4 = key_data_four_shape(rust_kd4_field, rust["key"])
    add("official_key_data_four_shape", official_kd4 is not None,
        "" if official_kd4 is None else
        f"{official_kd4['junk']!r} + key[{official_kd4['key_at']}:{official_kd4['key_at'] + official_kd4['slice_len']}]")
    add("rust_key_data_four_shape", rust_kd4 is not None,
        f"{rust_kd4_field!r}" if rust_kd4 is None else
        f"{rust_kd4['junk']!r} + key[{rust_kd4['key_at']}:{rust_kd4['key_at'] + rust_kd4['slice_len']}]")
    # The dimension the shape checks above miss: length. Both sides have to sit
    # inside the window the server's response-key routine accepts, otherwise the
    # request decrypts and the server answers 200 with an empty body.
    add("key_data_four_len_window",
        bool(kd4) and KD4_LEN_WINDOW[0] <= len(kd4) <= KD4_LEN_WINDOW[1]
        and KD4_LEN_WINDOW[0] <= len(rust_kd4_field) <= KD4_LEN_WINDOW[1],
        f"{len(kd4 or '')} vs {len(rust_kd4_field)} chars, window "
        f"{KD4_LEN_WINDOW[0]}..{KD4_LEN_WINDOW[1]}")
    add("key_data_one_two_three_hex",
        all(re.fullmatch(r"[0-9a-f]{8,12}", rust[f"key_data_{f}"] or "")
            for f in ("one", "two", "three")))

    differing = [c["check"] for c in checks if not c["ok"]]
    return {"checks": checks, "failed": differing}


# ------------------------------------------------------------------------ main

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--official", type=Path, default=Path(".tmp/unidbg-diff/official.json"))
    ap.add_argument("--core-dll", type=Path, default=Path("core/target/release/campusrun_core.dll"))
    ap.add_argument("--core-src", type=Path, default=Path("core/src/crypto.rs"))
    ap.add_argument("--out", type=Path, default=Path(".tmp/unidbg-diff/diff.json"))
    args = ap.parse_args()

    capture = json.loads(args.official.read_text(encoding="utf-8"))
    modulus = core_modulus(args.core_src)
    core = Core(args.core_dll)

    report = {
        "officialCapture": str(args.official),
        "coreDll": str(args.core_dll),
        "coreDllModulusFirst8": f"{modulus:0256x}"[:8],
        "salt5Official": capture.get("salt5"),
        "salt5Core": None,
        "cases": [],
    }
    # The Rust core's own secret key table, for the same cross-check the runner does.
    src = args.core_src.read_text(encoding="utf-8")
    table = re.search(r"pub const SECRET_KEYS: \[&str; 9\] = \[(.*?)\];", src, re.S)
    if table:
        keys = re.findall(r'"((?:[^"\\]|\\.)*)"', table.group(1))
        report["salt5Core"] = keys[5] if len(keys) > 5 else None

    seen = {}
    for case in capture["cases"]:
        # DiffDriver records the path it was handed; the capture and the body
        # files usually sit in the same directory, so fall back to that one.
        body_file = Path(case["bodyFile"])
        if not body_file.is_file():
            body_file = args.official.parent / body_file.name
        body = body_file.read_bytes().decode("utf-8")
        sha = hashlib.sha256(body.encode("utf-8")).hexdigest()
        if sha != case["bodySha256"]:
            raise SystemExit(f"{body_file}: sha256 drifted since the capture")
        official = analyse_official(case, modulus)
        if body_file.name not in seen:
            seen[body_file.name] = analyse_rust(body, modulus, core)
        rust = seen[body_file.name]
        cmp_ = compare(official, rust, body)
        report["cases"].append({
            "name": case["name"],
            "bodyFile": str(body_file),
            "bodyBytes": case["bodyBytes"],
            "bodySha256": sha,
            "official": {k: v for k, v in official.items()
                         if k not in ("d", "k", "plain_padded")},
            "rust": {k: v for k, v in rust.items() if k not in ("d", "k")},
            "compare": cmp_,
        })

    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    # Console summary: one row per case, then the failed checks.
    print(f"{'case':<22}{'d_o':>6}{'d_r':>6}{'blocks':>7}{'k_o':>5}{'k_r':>5}"
          f"{'h_o':>5}{'h_r':>5}{'ps':>4}{'kfwd':>6}{'tmpl':>6}  failed")
    for c in report["cases"]:
        o, r, cmp_ = c["official"], c["rust"], c["compare"]
        print(f"{c['name']:<22}{o['shape']['d_len']:>6}{r['shape']['d_len']:>6}"
              f"{o['block_count']:>7}{o['shape']['k_len']:>5}{r['shape']['k_len']:>5}"
              f"{o['shape']['h_len']:>5}{r['shape']['h_len']:>5}"
              f"{o['ps_len']:>4}{str(o['k_forward_ok'])[0]:>6}"
              f"{str(o['wrapper_template'] == r['wrapper_template'])[0]:>6}"
              f"  {','.join(cmp_['failed']) or '-'}")
    print()
    print("salt5 official:", report["salt5Official"])
    print("salt5 core    :", report["salt5Core"])
    print("modulus first8:", report["coreDllModulusFirst8"])
    print("wrote", args.out)
    return 1 if any(c["compare"]["failed"] for c in report["cases"]) else 0


if __name__ == "__main__":
    sys.exit(main())
