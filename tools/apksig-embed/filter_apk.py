#!/usr/bin/env python3
"""Rewrite an APK keeping only entries that do not match the given exclusion patterns,
then re-attach the original signing block.

Usage: filter_apk.py <src.apk> <out.apk> <exclude-glob> [...]
"""

import fnmatch
import struct
import sys
import zipfile

SIG_BLOCK_MAGIC = b"APK Sig Block 42"
EOCD_MAGIC = b"PK\x05\x06"
ZIP64_EOCD_MAGIC = b"PK\x06\x06"
CD_MAGIC = b"PK\x01\x02"


def extract_sig_block(data: bytes) -> bytes:
    eocd = data.rfind(EOCD_MAGIC)
    cd_start = struct.unpack_from("<I", data, eocd + 16)[0]
    if data[cd_start - 16:cd_start] != SIG_BLOCK_MAGIC:
        raise SystemExit("signing block not found")
    size = struct.unpack_from("<Q", data, cd_start - 24)[0]
    return data[cd_start - size - 8:cd_start]


def embed(data: bytes, block: bytes) -> bytes:
    eocd = data.rfind(EOCD_MAGIC)
    cd_start = struct.unpack_from("<I", data, eocd + 16)[0]
    if data[cd_start:cd_start + 4] != CD_MAGIC:
        raise SystemExit("bad CD offset")
    out = bytearray(data[:cd_start] + block + data[cd_start:])
    new_eocd = eocd + len(block)
    struct.pack_into("<I", out, new_eocd + 16, cd_start + len(block))
    zip64 = out.rfind(ZIP64_EOCD_MAGIC, 0, new_eocd)
    if zip64 >= 0:
        struct.pack_into("<Q", out, zip64 + 48, cd_start + len(block))
    return bytes(out)


def main() -> None:
    if len(sys.argv) < 4:
        raise SystemExit(__doc__)
    src_path, out_path, patterns = sys.argv[1], sys.argv[2], sys.argv[3:]
    block = extract_sig_block(open(src_path, "rb").read())

    with zipfile.ZipFile(src_path) as src:
        keep = [n for n in src.namelist()
                if not any(fnmatch.fnmatch(n, p) for p in patterns)]
        dropped = len(src.namelist()) - len(keep)
        with zipfile.ZipFile(out_path, "w", zipfile.ZIP_DEFLATED) as dst:
            for name in keep:
                dst.writestr(name, src.read(name))

    result = embed(open(out_path, "rb").read(), block)
    with open(out_path, "wb") as fh:
        fh.write(result)
    print(f"dropped {dropped} entries, wrote {len(result)} bytes")


if __name__ == "__main__":
    main()
