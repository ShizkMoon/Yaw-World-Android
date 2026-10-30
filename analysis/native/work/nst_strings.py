#!/usr/bin/env python3
"""Classify obfuscated ASCII string tables inside libnetseckit-4.2.4.so.

The library stores short strings as printable runs with the high bit already
cleared (e.g. "Jghg8ehe8)a").  This scans for runs whose alphabet is a small
subset, then tries every single-byte XOR and both bit-reversal orders.
"""
import re, sys, collections

img = open(sys.argv[1], "rb").read()
runs = [m.group() for m in re.finditer(rb"[ -~]{8,32}", img)]

def obf_score(s):
    # obfuscated runs carry '8','9','@' style digits and few real words
    return sum(chr(c).isdigit() for c in s) / len(s)

cands = [r for r in runs if obf_score(r) > 0.25]
print(f"# total printable runs: {len(runs)}; candidate obfuscated: {len(cands)}")
print("\n## single-byte XOR search (no key yields an English/URL/JNI-looking string)")
ok = 0
for r in cands[:40]:
    for k in range(1, 256):
        d = bytes(c ^ k for c in r)
        if re.search(rb"(Lcom/|Ljava|java|net/|http|com\.|getApplication)", d):
            print(f"  key={k:#04x} {r!r} -> {d!r}")
            ok += 1
print(f"  hits: {ok}")
print("\n## bit-reversal / nibble-swap probes")
for r in cands[:40]:
    n = int.from_bytes(r, "big")
    rev = int(f"{n:0{len(r)*8}b}"[::-1], 2).to_bytes(len(r), "little")
    print(f"  {r!r} -> rev {bytes(c & 0x7f for c in rev)!r}")
print("\n## ASCII-0x89 style tables (decoded char = (byte-0x89)^0x31) sample")
tbl = img[img.find(b"Jghg8ehe8)a")-80:img.find(b"Jghg8ehe8)a")+200]
print(" raw:", tbl[:120])
