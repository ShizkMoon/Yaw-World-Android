#!/usr/bin/env python3
"""Insert zero padding just before the APK Signing Block and fix up the zip offsets.

Usage: pad_apk.py <input.apk> <output.apk> <pad-bytes>
"""

import struct
import sys

SIG_BLOCK_MAGIC = b"APK Sig Block 42"
EOCD_MAGIC = b"PK\x05\x06"
ZIP64_EOCD_MAGIC = b"PK\x06\x06"


def main() -> None:
    if len(sys.argv) != 4:
        raise SystemExit(__doc__)
    data = open(sys.argv[1], "rb").read()
    pad = int(sys.argv[3])

    eocd = data.rfind(EOCD_MAGIC)
    cd_start = struct.unpack_from("<I", data, eocd + 16)[0]
    insert_at = cd_start
    if data[cd_start - 16:cd_start] == SIG_BLOCK_MAGIC:
        size = struct.unpack_from("<Q", data, cd_start - 24)[0]
        insert_at = cd_start - size - 8

    out = bytearray(data[:insert_at] + b"\x00" * pad + data[insert_at:])
    new_eocd = eocd + pad
    struct.pack_into("<I", out, new_eocd + 16, cd_start + pad)
    zip64 = out.rfind(ZIP64_EOCD_MAGIC, 0, new_eocd)
    if zip64 >= 0:
        struct.pack_into("<Q", out, zip64 + 48, cd_start + pad)
    with open(sys.argv[2], "wb") as fh:
        fh.write(out)
    print(f"{len(data)} -> {len(out)} bytes")


if __name__ == "__main__":
    main()
