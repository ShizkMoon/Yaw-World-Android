#!/usr/bin/env python3
"""Build a minimal APK containing selected entries of a source APK plus its signing block.

Used to find out which parts of the original APK the NetEase SDK actually reads
before it hands out whitebox crypto output.

Usage: make_license_apk.py <source.apk> <output.apk> <entry> [entry...]
"""

import fnmatch
import struct
import sys
import zipfile

SIG_BLOCK_MAGIC = b"APK Sig Block 42"
EOCD_MAGIC = b"PK\x05\x06"
ZIP64_EOCD_MAGIC = b"PK\x06\x06"
CD_MAGIC = b"PK\x01\x02"


def find_eocd(data: bytes) -> int:
    pos = data.rfind(EOCD_MAGIC)
    if pos < 0:
        raise SystemExit("EOCD not found")
    return pos


def cd_offset(data: bytes, eocd: int) -> int:
    return struct.unpack_from("<I", data, eocd + 16)[0]


def extract_sig_block(data: bytes) -> bytes:
    eocd = find_eocd(data)
    cd_start = cd_offset(data, eocd)
    if data[cd_start - 16:cd_start] != SIG_BLOCK_MAGIC:
        raise SystemExit("signing block not found")
    size = struct.unpack_from("<Q", data, cd_start - 24)[0]
    return data[cd_start - size - 8:cd_start]


def embed(target: bytes, block: bytes) -> bytes:
    eocd = find_eocd(target)
    cd_start = cd_offset(target, eocd)
    if target[cd_start:cd_start + 4] != CD_MAGIC:
        raise SystemExit("target CD offset is wrong")
    out = bytearray(target[:cd_start] + block + target[cd_start:])
    new_eocd = eocd + len(block)
    struct.pack_into("<I", out, new_eocd + 16, cd_start + len(block))
    zip64 = out.rfind(ZIP64_EOCD_MAGIC, 0, new_eocd)
    if zip64 >= 0:
        struct.pack_into("<Q", out, zip64 + 48, cd_start + len(block))
    return bytes(out)


def main() -> None:
    if len(sys.argv) < 4:
        raise SystemExit(__doc__)
    source_path, out_path, patterns = sys.argv[1], sys.argv[2], sys.argv[3:]
    raw = open(source_path, "rb").read()
    block = extract_sig_block(raw)

    with zipfile.ZipFile(source_path) as src:
        names = [n for n in src.namelist() if any(fnmatch.fnmatch(n, p) for p in patterns)]
        print(f"selected {len(names)} entries: {names[:12]}")
        with zipfile.ZipFile(out_path, "w", zipfile.ZIP_DEFLATED) as dst:
            for name in names:
                dst.writestr(name, src.read(name))

    data = embed(open(out_path, "rb").read(), block)
    with open(out_path, "wb") as fh:
        fh.write(data)
    print(f"wrote {out_path} ({len(data)} bytes)")


if __name__ == "__main__":
    main()
