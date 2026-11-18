"""Reproduce the envelope `k` field from a NetsecKRand log.

Each `[run N]` block in a NetsecKRand log carries the session key the native
generated, the PKCS#1 padding it drew from /dev/urandom (already reconstructed,
zero bytes replaced by the one-byte redraws), and the `k` it emitted. RSA is a
public operation, so the wrap is checkable in the forward direction:

    k == pow(00 02 || PS || 00 || key, 65537, N)

and the check needs no private key.

Usage: verify-k-wrap.py <log> [<log> ...]
       verify-k-wrap.py --selftest
"""
import base64
import re
import sys

# 1024-bit RSA key libnetseckit assembles at runtime and hands to poly.a.f.
MODULUS = int(
    "b9a6a953cec18d664d51c611f83b8c7724d4c357b15b547eba98f7d6e6fd6d"
    "9c8cb8b72ef1bfc0c6306e199ff4efb2dc252567983800c7762f2e176d6525"
    "a06fcef3ed5448627c75d9abcdb97c8f61198b43a1a55098237f35fb3674a"
    "9adf3d5c3ae1b65dd26713ba4ee98e09342dfb9a2a8c5d89a37a3562d900c"
    "86ce36899f",
    16,
)
EXPONENT = 65537

# The same SPKI sits in .rodata at file offset 0x171990 (vaddr 0x181990); it is a
# different key and does not produce `k`.
STATIC_MODULUS = int(
    "ccb3a6c585be65adfff1ab0b4d70a5475b4f5ca0c6ed2c09abf51b62eef9d2"
    "9d5ae816e2c7244cf132a3d0788b41cabd45bb844040c47f6aafe89279f9de"
    "408eb92695b1df669c30aeb2bb3b1a61310f194a7b6a4d00a4c46674f5148"
    "4d0613d9226478267c8812ae8ea37ad42dd25d0e176bc411af6b8c4e271e"
    "73a5c2d3c59",
    16,
)

BLOCK = 128
KEY_LEN = 16
PS_LEN = BLOCK - 3 - KEY_LEN


def pkcs1_v15_pad(key, ps):
    """EME-PKCS1-v1_5: 00 02 || PS || 00 || M, PS nonzero, len(PS) = 128-3-16."""
    if len(key) != KEY_LEN:
        raise ValueError(f"session key must be {KEY_LEN} bytes, got {len(key)}")
    if len(ps) != PS_LEN:
        raise ValueError(f"padding must be {PS_LEN} bytes, got {len(ps)}")
    if 0 in ps:
        raise ValueError("padding contains a zero byte")
    return b"\x00\x02" + ps + b"\x00" + key


def wrap(key, ps, modulus=MODULUS, exponent=EXPONENT):
    """k = RSA(EME-PKCS1-v1_5(key)), 128 bytes big-endian."""
    block = pkcs1_v15_pad(key, ps)
    value = pow(int.from_bytes(block, "big"), exponent, modulus)
    return value.to_bytes(BLOCK, "big")


def parse_log(path):
    """Returns [(run, key, ps, k)] from a NetsecKRand log."""
    with open(path, encoding="utf-8", errors="replace") as handle:
        text = handle.read()
    runs = {}
    for match in re.finditer(r"^\[run (\d+)\] (key|k|ps)[= ](.*)$", text, re.MULTILINE):
        run, field, value = match.groups()
        if field == "k" and value.startswith("repeated"):
            continue
        runs.setdefault(int(run), {})[field] = value
    out = []
    for run in sorted(runs):
        entry = runs[run]
        if not {"key", "k", "ps"} <= entry.keys():
            continue
        key = entry["key"].encode()
        kmatch = re.search(r"hex=([0-9a-f]*)", entry["ps"])
        ps = bytes.fromhex(kmatch.group(1)) if kmatch else b""
        k = base64.b64decode(entry["k"])
        out.append((run, key, ps, k))
    return out


def check(path):
    pairs = parse_log(path)
    if not pairs:
        print(f"{path}: no [run] blocks")
        return False
    ok = True
    for run, key, ps, k in pairs:
        if len(ps) != PS_LEN:
            print(f"{path} run {run}: padding {len(ps)} bytes, expected {PS_LEN}")
            ok = False
            continue
        got = wrap(key, ps)
        same = got == k
        ok = ok and same
        print(f"{path} run {run}: key={key.decode('latin-1')!r} "
              f"ps={len(ps)}B k={k[:6].hex()}... recomputed={got[:6].hex()}... "
              f"{'MATCH' if same else 'MISMATCH'}")
        for name, modulus in (("runtime", MODULUS), ("static", STATIC_MODULUS)):
            other = wrap(key, ps, modulus)
            if other == k:
                print(f"  {name} modulus: matches")
    return ok


def selftest():
    """Fixed vector: catches a mis-typed modulus without needing a log."""
    key = b"ECkm'nuE5l0gygTQ"
    ps = bytes.fromhex(
        "59cce65af39af629bafbf27c20ba0c1a1fd4356b8dde623db024a051a09f121c"
        "c58e5aca6adc1dffe48ab8cd16f4052fa2aae87cc21d28d6b377064916ec3567"
        "9fb378a227a21df1ac8784e946af0581abb742127138f3387e9618ff5641e275"
        "441b2029e09e4a0e3d14f3ee6c"
    )
    expected = base64.b64decode(
        "mUVMPdm1fbXTTNfylSKh5Wwzjik+Mb2Wk/uICL/5YjdkQj/CEV/f1BMf6+XBrG67fvE"
        "A6MCjUwf5OsEmH+2XMtiL5pK8UY+93Wm6dMT8t3UydeurErcui60Ike7QS9ukFyoH"
        "LYlkTJLQWlfuVx1ygcTwiyAEElBSsJEJlwgr1KY="
    )
    got = wrap(key, ps)
    print(f"selftest: {'ok' if got == expected else 'FAILED'}")
    return got == expected


def main():
    args = sys.argv[1:]
    if not args:
        print(__doc__)
        return 2
    if args == ["--selftest"]:
        return 0 if selftest() else 1
    results = [check(path) for path in args]
    print(f"all logs verified: {all(results)}")
    return 0 if all(results) else 1


sys.exit(main())
