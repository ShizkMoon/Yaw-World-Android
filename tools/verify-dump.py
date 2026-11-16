#!/usr/bin/env python3
"""Rebuild dex files from header-stripped anonymous memory segments.

The Netease NIS wrapper clears the leading 4 bytes ('dex\\n') of each decrypted
dex in memory, shifting checksum/signature/header 4 bytes earlier. This script
puts the magic back, checks file_size against the actual byte count and the
adler32 stored in the header, and reports markers that identify the payload.

Usage: verify-dump.py <outdir> <seg.bin> [<seg.bin> ...]
"""
import hashlib
import os
import struct
import sys
import zlib
from typing import Any

MARKERS = {
    'app.base_run_pimpl': b'Lcom/zjwh/android_wh_physicalfitness/mvi/sport/BaseRunPImpl;',
    'app.upload_format_entity': b'LUploadFormatEntity;',
    'app.gee_token': b'geeToken',
    'app.unauthorized': b'unauthorized',
    'app.all_loc_json': b'allLocJson',
    'nis.wrapper': b'Lcom/netease/nis/wrapper/',
    'nis.sdk': b'Lcom/netease/nis/',
    'flutter': b'io/flutter/',
}


def rebuild(path: str) -> tuple[bytes | None, dict[str, Any]]:
    with open(path, 'rb') as fh:
        raw = fh.read()
    if raw[:4] == b'dex\n':
        # already rebuilt: standard dex header layout
        kind = 'dex'
        ck_off, size_off = 0x08, 0x20
        cd_off, str_off = 0x60, 0x38
        dex = raw
    elif raw[:3] == b'038' and raw[3] == 0:
        # shell strips the magic, so every header field sits 4 bytes earlier
        kind = 'stripped'
        ck_off, size_off = 0x04, 0x1c
        cd_off, str_off = 0x5c, 0x34
        dex = b''
    else:
        return None, {'error': 'neither dex\\n nor stripped 038\\0 magic'}
    file_size, header_size, endian = struct.unpack('<III', raw[size_off:size_off + 12])
    checksum = struct.unpack('<I', raw[ck_off:ck_off + 4])[0]
    class_defs = struct.unpack('<I', raw[cd_off:cd_off + 4])[0]
    string_ids = struct.unpack('<I', raw[str_off:str_off + 4])[0]
    if endian != 0x12345678:
        return None, {'error': f'bad endian_tag 0x{endian:08x}'}
    if header_size != 0x70:
        return None, {'error': f'bad header_size 0x{header_size:x}'}
    if kind == 'stripped':
        if file_size > len(raw) + 4:
            return None, {'error': f'file_size {file_size} exceeds segment {len(raw) + 4}'}
        dex = b'dex\n' + raw[:file_size - 4]
    elif file_size != len(raw):
        return None, {'error': f'file_size {file_size} != actual {len(raw)}'}
    actual = zlib.adler32(dex[12:]) & 0xffffffff
    info: dict[str, Any] = {
        'kind': kind,
        'file_size': file_size,
        'header_size': header_size,
        'class_defs': class_defs,
        'string_ids': string_ids,
        'checksum': checksum,
        'adler32': actual,
        'len_ok': len(dex) == file_size,
        'adler_ok': actual == checksum,
        'sha256': hashlib.sha256(dex).hexdigest(),
        'markers': {name: (needle in dex) for name, needle in MARKERS.items()},
    }
    return dex, info


def main() -> None:
    outdir = sys.argv[1]
    os.makedirs(outdir, exist_ok=True)
    for seg in sys.argv[2:]:
        dex, info = rebuild(seg)
        if dex is None:
            print(f'{os.path.basename(seg):<26} SKIP {info["error"]}')
            continue
        if info['kind'] == 'stripped':
            name = f'seg-{os.path.basename(seg)[4:-4]}.dex'
            with open(os.path.join(outdir, name), 'wb') as fh:
                fh.write(dex)
        else:
            name = os.path.basename(seg)
        hits = ','.join(k for k, v in info['markers'].items() if v)
        verdict = 'match' if info['adler_ok'] else 'MISMATCH'
        print(f'{name:<26} size={info["file_size"]} class_defs={info["class_defs"]} '
              f'strings={info["string_ids"]} adler=0x{info["adler32"]:08x}/{verdict} '
              f'len_ok={info["len_ok"]} {hits}')


if __name__ == '__main__':
    main()
