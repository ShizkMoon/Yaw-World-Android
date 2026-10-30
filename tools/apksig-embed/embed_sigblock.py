#!/usr/bin/env python3
"""Copy the APK Signing Block from one APK into another.

The NetEase SDK opens the host APK at ApplicationInfo.sourceDir and reads its
signing certificate, but (verified experimentally) does not check the content
digests carried in that block. That means the official block can be attached to
an unrelated APK and the certificate lookup still succeeds.

Usage: embed_sigblock.py <signed-source.apk> <target.apk> <output.apk>
"""

import struct
import sys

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
    magic_at = cd_start - 16
    if data[magic_at:cd_start] != SIG_BLOCK_MAGIC:
        raise SystemExit("APK Signing Block magic not found before central directory")
    block_size = struct.unpack_from("<Q", data, magic_at - 8)[0]
    start = cd_start - block_size - 8
    if start < 0:
        raise SystemExit("corrupt signing block size")
    return data[start:cd_start]


def strip_sig_block(data: bytes) -> bytes:
    """Remove the APK Signing Block (if any) from an APK, keeping it a valid zip."""
    eocd = find_eocd(data)
    cd_start = cd_offset(data, eocd)
    magic_at = cd_start - 16
    if magic_at < 0 or data[magic_at:cd_start] != SIG_BLOCK_MAGIC:
        return data
    block_size = struct.unpack_from("<Q", data, magic_at - 8)[0]
    start = cd_start - block_size - 8
    out = bytearray(data[:start] + data[cd_start:])
    new_eocd = eocd - (cd_start - start)
    struct.pack_into("<I", out, new_eocd + 16, start)
    zip64 = out.rfind(ZIP64_EOCD_MAGIC, 0, new_eocd)
    if zip64 >= 0:
        struct.pack_into("<Q", out, zip64 + 48, start)
    return bytes(out)


def embed(target: bytes, block: bytes) -> bytes:
    target = strip_sig_block(target)
    eocd = find_eocd(target)
    cd_start = cd_offset(target, eocd)
    if target[cd_start:cd_start + 4] != CD_MAGIC:
        raise SystemExit("target central directory offset does not point at a CD")

    out = bytearray(target[:cd_start] + block + target[cd_start:])
    new_eocd = eocd + len(block)
    struct.pack_into("<I", out, new_eocd + 16, cd_start + len(block))

    # Keep a Zip64 end-of-central-directory record in sync when present.
    zip64 = out.rfind(ZIP64_EOCD_MAGIC, 0, new_eocd)
    if zip64 >= 0:
        struct.pack_into("<Q", out, zip64 + 48, cd_start + len(block))
    return bytes(out)


def main() -> None:
    if len(sys.argv) != 4:
        raise SystemExit(__doc__)
    source = open(sys.argv[1], "rb").read()
    target = open(sys.argv[2], "rb").read()
    block = extract_sig_block(source)
    result = embed(target, block)
    with open(sys.argv[3], "wb") as fh:
        fh.write(result)
    print(f"signing block: {len(block)} bytes; output: {len(result)} bytes")


if __name__ == "__main__":
    main()
