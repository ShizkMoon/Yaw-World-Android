#!/usr/bin/env python3
"""Decrypt and verify a libnetseckit channel 0 envelope.

The body `d` is AES-128-CBC over a JSON wrapper, the key is a per-request
16-byte printable-ASCII string that the cipher context holds in its first four
round-key words, and the IV is 16 zero bytes. `h` is the MD5 of the wrapper
plaintext. `k` is a 128-byte RSA-1024 value under the public key embedded in
libnetseckit at .so+0x171990.

Sources for the key, in order of preference:
  1. --key STRING (16 chars, exactly as it appears in the context)
  2. --trace LOG (a NetsecKeyTrace run log; the key is read from the [ctx] dump,
     where the 44 round-key words sit at stride 8, big-endian)
  3. NETSEC_KEY in the environment

Usage:
    python netsec-envelope-decrypt.py --trace logs/netsec-key-trace.txt
    python netsec-envelope-decrypt.py --key "5s'kg3J;R6iFFB1K" --envelope '{"d":...}'
    python netsec-envelope-decrypt.py --trace logs/netsec-key-trace.txt --all

--all decrypts every envelope in a sweep capture (logs/netsec-sweep-envelopes.log)
and reports how many open with this key, which should be only the matching one.
"""
import argparse
import base64
import json
import os
import re
import sys
from pathlib import Path

from Crypto.Cipher import AES
from Crypto.Hash import MD5
from Crypto.Util.Padding import unpad

HERE = Path(__file__).resolve().parent
DEFAULT_SO = HERE.parent.parent.parent / "analysis" / "libs" / "lib" / "arm64-v8a" / "libnetseckit-4.2.4.so"
DEFAULT_TRACE = HERE.parent / "logs" / "netsec-key-trace.txt"
DEFAULT_SWEEP = HERE.parent / "logs" / "netsec-sweep-envelopes.log"

MODULUS_DER_OFFSET = 0x171990
ZERO_IV = bytes(16)


def key_from_ctx_dump(log_text):
    """Rebuild the AES key from the first four round-key words of the [ctx] dump."""
    rows = {}
    for m in re.finditer(r"^  ([0-9a-f]{3})  ((?:[0-9a-f]{2} ){15}[0-9a-f]{2})", log_text, re.M):
        rows[int(m.group(1), 16)] = bytes.fromhex(m.group(2).replace(" ", ""))
    ctx = bytearray(0x420)
    for off, block in rows.items():
        ctx[off:off + 16] = block
    if not rows:
        raise SystemExit("no [ctx] dump in the trace log")
    words = [int.from_bytes(ctx[i * 8:i * 8 + 4], "little") for i in range(44)]
    return b"".join(w.to_bytes(4, "big") for w in words[:4])


def envelope_from_log(log_text):
    for line in log_text.splitlines():
        if line.startswith("envelope="):
            return json.loads(line[len("envelope="):])
    raise SystemExit("no envelope= line in the trace log")


def expand_schedule(key):
    sbox = bytes.fromhex(
        "637c777bf26b6fc53001672bfed7ab76ca82c97dfa5947f0add4a2af9ca472c0"
        "b7fd9326363ff7cc34a5e5f171d8311504c723c31896059a071280e2eb27b275"
        "09832c1a1b6e5aa0523bd6b329e32f8453d100ed20fcb15b6acbbe394a4c58cf"
        "d0efaafb434d338545f9027f503c9fa851a3408f929d38f5bcb6da2110fff3d2"
        "cd0c13ec5f974417c4a77e3d645d197360814fdc222a908846eeb814de5e0bdb"
        "e0323a0a4906245cc2d3ac629195e479e7c8376d8dd54ea96c56f4ea657aae08"
        "ba78252e1ca6b4c6e8dd741f4bbd8b8a703eb5664803f60e613557b986c11d9e"
        "e1f8981169d98e949b1e87e9ce5528df8ca1890dbfe6426841992d0fb054bb16")
    words = [list(key[i:i + 4]) for i in range(0, 16, 4)]
    rcon = 1
    for i in range(4, 44):
        t = list(words[i - 1])
        if i % 4 == 0:
            t = t[1:] + t[:1]
            t = [sbox[b] for b in t]
            t[0] ^= rcon
            rcon = ((rcon << 1) ^ 0x1b) & 0xff if rcon & 0x80 else rcon << 1
        words.append([a ^ b for a, b in zip(words[i - 4], t, strict=True)])
    return bytes(b for word in words for b in word)


def md5_hex(data):
    """MD5 is the app's body digest (envelope field h), not a choice of this script."""
    return MD5.new(data).hexdigest()


def decrypt(envelope, key):
    d = base64.b64decode(envelope["d"])
    plain = AES.new(key, AES.MODE_CBC, ZERO_IV).decrypt(d)
    try:
        body = unpad(plain, 16)
    except ValueError:
        return d, None, None
    check = AES.new(key, AES.MODE_CBC, ZERO_IV).encrypt(plain)
    return d, body, check


def rsa_modulus(so_path):
    if not so_path.exists():
        return None
    der = so_path.read_bytes()[MODULUS_DER_OFFSET:MODULUS_DER_OFFSET + 0xa2]
    at = der.find(b"\x02\x81\x81\x00")
    if at < 0:
        return None
    return int.from_bytes(der[at + 4:at + 4 + 128], "big")


def describe(envelope, key, so_path, verbose=True):
    d, body, check = decrypt(envelope, key)
    if body is None:
        print(f"  d={len(d)}B: PKCS#7 tail invalid under key {key!r}; wrong key")
        return False
    h_ok = md5_hex(body) == envelope["h"]
    roundtrip = check == d
    k = base64.b64decode(envelope["k"])
    n = rsa_modulus(so_path)
    if verbose:
        print(f"  key       {key.decode('ascii', 'replace')!r} ({len(key)} bytes)")
        print(f"  d         {len(d)} bytes, IV {ZERO_IV.hex()}, AES-128-CBC")
        print(f"  plaintext {len(body)} bytes, re-encrypt reproduces d: {roundtrip}")
        print(f"  h         {envelope['h']}  md5(plaintext) {md5_hex(body)}  match: {h_ok}")
        print(f"  k         {len(k)} bytes, < embedded RSA-1024 modulus: "
              f"{n is not None and int.from_bytes(k, 'big') < n}")
        print(f"  body      {body.decode('utf-8', 'replace').strip()}")
        fields = json.loads(body)
        print(f"  fields    {sorted(fields)}")
    return h_ok and roundtrip


def sweep_report(path, key, so_path):
    hits = 0
    total = 0
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        m = re.match(r"^(ch\d) (\{.*\})$", line.strip())
        if not m:
            continue
        total += 1
        try:
            env = json.loads(m.group(2))
        except json.JSONDecodeError:
            continue
        d, body, _ = decrypt(env, key)
        ok = body is not None and md5_hex(body) == env["h"]
        if ok:
            hits += 1
            print(f"  {m.group(1)}: opens with this key ({len(d)}B body)")
    print(f"  {hits} of {total} captured envelopes open with this key")
    return hits


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--trace", type=Path, default=None, help="NetsecKeyTrace log to read key and envelope from")
    ap.add_argument("--key", default=None, help="16-character session key")
    ap.add_argument("--envelope", default=None, help="envelope JSON string")
    ap.add_argument("--so", type=Path, default=DEFAULT_SO)
    ap.add_argument("--all", action="store_true", help="also test the key against every captured sweep envelope")
    ap.add_argument("--sweep", type=Path, default=DEFAULT_SWEEP)
    args = ap.parse_args()

    key = None
    envelope = None
    if args.trace:
        text = args.trace.read_text(encoding="utf-8", errors="replace")
        key = key_from_ctx_dump(text)
        envelope = envelope_from_log(text)
    if args.key:
        key = args.key.encode()
    if args.envelope:
        envelope = json.loads(args.envelope)
    if key is None:
        env_key = os.environ.get("NETSEC_KEY")
        if env_key:
            key = env_key.encode()
    if key is None or envelope is None:
        raise SystemExit("need a key (--key/--trace/NETSEC_KEY) and an envelope (--envelope/--trace)")
    if len(key) != 16:
        raise SystemExit(f"key must be 16 bytes, got {len(key)}")

    print(f"key source: {'trace ' + str(args.trace) if args.trace else 'argument'}")
    ok = describe(envelope, key, args.so)
    print(f"verdict: {'verified' if ok else 'failed'}")
    if args.all:
        sweep_report(args.sweep, key, args.so)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
