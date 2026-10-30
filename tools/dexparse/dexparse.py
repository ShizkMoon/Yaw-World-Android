#!/usr/bin/env python3
"""Minimal DEX header/class_def reader (independent of any SDK).

Used to answer: which class_defs does a .dex actually contain, and how many
methods/fields does a given class declare. Handles both standard 'dex\\n' and
the shell's shifted '038\\0' variant (4-byte magic stripped).
"""
import struct, sys, json

def load(path):
    b = open(path, 'rb').read()
    if b[:4] != b'dex\n' and b[:4].isdigit():
        b = b'dex\n' + b          # shell strips magic; re-add
    return b

class Dex:
    def __init__(self, path):
        self.f = load(path)
        f = self.f
        self.version = f[4:7].decode()
        self.file_size = struct.unpack('<I', f[0x20:0x24])[0]
        self.string_ids_size = struct.unpack('<I', f[0x38:0x3c])[0]
        self.string_ids_off = struct.unpack('<I', f[0x3c:0x40])[0]
        self.type_ids_size = struct.unpack('<I', f[0x40:0x44])[0]
        self.type_ids_off = struct.unpack('<I', f[0x44:0x48])[0]
        self.proto_ids_size = struct.unpack('<I', f[0x48:0x4c])[0]
        self.proto_ids_off = struct.unpack('<I', f[0x4c:0x50])[0]
        self.field_ids_size = struct.unpack('<I', f[0x50:0x54])[0]
        self.field_ids_off = struct.unpack('<I', f[0x54:0x58])[0]
        self.method_ids_size = struct.unpack('<I', f[0x58:0x5c])[0]
        self.method_ids_off = struct.unpack('<I', f[0x5c:0x60])[0]
        self.class_defs_size = struct.unpack('<I', f[0x60:0x64])[0]
        self.class_defs_off = struct.unpack('<I', f[0x64:0x68])[0]
        self._strings = None

    def u32(self, o): return struct.unpack('<I', self.f[o:o+4])[0]

    def uleb(self, o):
        v = 0; sh = 0
        while True:
            b = self.f[o]; o += 1
            v |= (b & 0x7f) << sh
            if not b & 0x80: return v, o
            sh += 7

    @property
    def strings(self):
        if self._strings is None:
            out = []
            for i in range(self.string_ids_size):
                o = self.u32(self.string_ids_off + 4 * i)
                l, p = self.uleb(o)
                out.append(self.f[p:p + l].decode('utf-8', 'replace'))
            self._strings = out
        return self._strings

    def type_name(self, idx):
        return self.strings[self.u32(self.type_ids_off + 4 * idx)]

    def class_names(self):
        return [self.type_name(self.u32(self.class_defs_off + 32 * i))
                for i in range(self.class_defs_size)]

    def class_def(self, idx):
        o = self.class_defs_off + 32 * idx
        return dict(class_idx=self.u32(o), access=self.u32(o+4), super_idx=self.u32(o+8),
                    interfaces_off=self.u32(o+12), source_idx=self.u32(o+16),
                    annotations_off=self.u32(o+20), class_data_off=self.u32(o+24),
                    static_values_off=self.u32(o+28))

    def methods_of(self, idx):
        """Return list of (name, proto_desc, access) declared by this class_def."""
        cd = self.class_def(idx)['class_data_off']
        if cd == 0: return []
        o = cd
        sf, o = self.uleb(o); inf, o = self.uleb(o)
        dm, o = self.uleb(o); vm, o = self.uleb(o)
        for _ in range(sf + inf):          # skip fields: idx diff, access
            _, o = self.uleb(o); _, o = self.uleb(o)
        out = []
        for count, kind in ((dm, 'direct'), (vm, 'virtual')):
            mi = 0
            for _ in range(count):
                diff, o = self.uleb(o); acc, o = self.uleb(o); code, o = self.uleb(o)
                mi += diff
                m = self.method_ids_off + 8 * mi
                pidx = self.u32(m + 2) & 0xffff if False else struct.unpack('<H', self.f[m+2:m+4])[0]
                name = self.strings[self.u32(m + 4)]
                try:
                    desc = self.proto_desc(pidx)
                except Exception:
                    desc = '(?)'
                out.append((name, desc, acc, kind))
        return out

    def fields_of(self, idx):
        """Return list of (name, type_desc, access, kind) declared by this class_def."""
        cd = self.class_def(idx)['class_data_off']
        if cd == 0: return []
        o = cd
        sf, o = self.uleb(o); inf, o = self.uleb(o)
        out = []
        for count, kind in ((sf, 'static'), (inf, 'instance')):
            fi = 0
            for _ in range(count):
                diff, o = self.uleb(o); acc, o = self.uleb(o)
                fi += diff
                f = self.field_ids_off + 8 * fi
                tidx = struct.unpack('<H', self.f[f+2:f+4])[0]
                name = self.strings[self.u32(f + 4)]
                try:
                    desc = self.type_name(tidx)
                except Exception:
                    desc = '?'
                out.append((name, desc, acc, kind))
        # class_data orders fields before methods; skip methods part entirely
        return out

    def proto_desc(self, pidx):
        o = self.proto_ids_off + 12 * pidx
        ret = self.type_name(self.u32(o + 4))
        params_off = self.u32(o + 8)
        ps = []
        if params_off:
            n = self.u32(params_off)
            for i in range(n):
                ps.append(self.type_name(self.u32(params_off + 4 + 4 * i)))
        return '(' + ''.join(ps) + ')' + ret

if __name__ == '__main__':
    d = Dex(sys.argv[1])
    mode = sys.argv[2] if len(sys.argv) > 2 else 'summary'
    if mode == 'summary':
        print(json.dumps(dict(version=d.version, file_size=d.file_size,
              class_defs=d.class_defs_size, strings=d.string_ids_size,
              methods=d.method_ids_size, fields=d.field_ids_size), indent=1))
    elif mode == 'classes':
        pref = sys.argv[3] if len(sys.argv) > 3 else ''
        for n in d.class_names():
            if n.startswith(pref): print(n)
    elif mode == 'methods':
        pat = sys.argv[3]
        names = d.class_names()
        for i, n in enumerate(names):
            if n == pat:
                for m in d.methods_of(i): print(f'{m[0]}{m[1]}  acc=0x{m[2]:x} {m[3]}')
