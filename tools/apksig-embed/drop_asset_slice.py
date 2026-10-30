#!/usr/bin/env python3
"""Drop a slice of the sorted assets/* entry list and re-attach the signing block.

Usage: drop_asset_slice.py <src.apk> <out.apk> <start> <end>
"""

import struct
import sys
import zipfile

SIG_BLOCK_MAGIC = b"APK Sig Block 42"
EOCD_MAGIC = b"PK\x05\x06"
ZIP64_EOCD_MAGIC = b"PK\x06\x06"


def main() -> None:
    if len(sys.argv) != 5:
        raise SystemExit(__doc__)
    src_path, out_path, start, end = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])

    raw = open(src_path, "rb").read()
    eocd = raw.rfind(EOCD_MAGIC)
    cd_start = struct.unpack_from("<I", raw, eocd + 16)[0]
    size = struct.unpack_from("<Q", raw, cd_start - 24)[0]
    block = raw[cd_start - size - 8:cd_start]

    with zipfile.ZipFile(src_path) as src:
        names = src.namelist()
        assets = sorted(n for n in names if n.startswith("assets/"))
        drop = set(assets[start:end])
        keep = [n for n in names if n not in drop]
        with zipfile.ZipFile(out_path, "w", zipfile.ZIP_DEFLATED) as dst:
            for name in keep:
                dst.writestr(name, src.read(name))

    data = open(out_path, "rb").read()
    eocd = data.rfind(EOCD_MAGIC)
    cd_start = struct.unpack_from("<I", data, eocd + 16)[0]
    out = bytearray(data[:cd_start] + block + data[cd_start:])
    new_eocd = eocd + len(block)
    struct.pack_into("<I", out, new_eocd + 16, cd_start + len(block))
    zip64 = out.rfind(ZIP64_EOCD_MAGIC, 0, new_eocd)
    if zip64 >= 0:
        struct.pack_into("<Q", out, zip64 + 48, cd_start + len(block))
    open(out_path, "wb").write(bytes(out))
    print(f"dropped assets[{start}:{end}] = {len(drop)} entries, {len(out)} bytes")


if __name__ == "__main__":
    main()
