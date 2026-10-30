#!/usr/bin/env python3
"""Build a licence APK: original manifest + resources.arsc + synthetic entries + signing block.

Usage: build_license.py <source.apk> <out.apk> name=size[:fill] [name=size[:fill]...]
"""

import struct
import sys
import zipfile

SIG_BLOCK_MAGIC = b"APK Sig Block 42"
EOCD_MAGIC = b"PK\x05\x06"
ZIP64_EOCD_MAGIC = b"PK\x06\x06"


def main() -> None:
    if len(sys.argv) < 4:
        raise SystemExit(__doc__)
    src_path, out_path = sys.argv[1], sys.argv[2]

    raw = open(src_path, "rb").read()
    eocd = raw.rfind(EOCD_MAGIC)
    cd_start = struct.unpack_from("<I", raw, eocd + 16)[0]
    size = struct.unpack_from("<Q", raw, cd_start - 24)[0]
    block = raw[cd_start - size - 8:cd_start]

    with zipfile.ZipFile(src_path) as src:
        manifest = src.read("AndroidManifest.xml")
        arsc = src.read("resources.arsc")
        extras = []
        for spec in sys.argv[3:]:
            name, _, rest = spec.partition("=")
            if rest.startswith("@/"):
                extras.append((name, open(rest[1:], "rb").read()))
            elif rest.startswith("@"):
                extras.append((name, src.read(rest[1:])))
            else:
                size_str, _, fill = rest.partition(":")
                if fill:
                    payload = (fill * (int(size_str) // len(fill) + 1))[: int(size_str)]
                    extras.append((name, payload.encode()))
                else:
                    extras.append((name, bytes(int(size_str))))

    with zipfile.ZipFile(out_path, "w", zipfile.ZIP_DEFLATED) as dst:
        for name, payload in extras:
            dst.writestr(name, payload)
        dst.writestr("resources.arsc", arsc)
        dst.writestr("AndroidManifest.xml", manifest)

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
    print(f"wrote {out_path} ({len(out)} bytes)")


if __name__ == "__main__":
    main()
