#!/usr/bin/env python3
"""Emulate libswsport.so init_array so that the obfuscated .data block is decoded.

Independent re-implementation of the recipe in docs/15 §2.2, extended to
  * dump every printable run in .data with its vaddr, and
  * call Java_com_zjwh_sw_sport_SportJniUtils_getSecretKey(0..8) with a stubbed
    JNIEnv whose NewStringUTF (table slot 0x538) records its argument.

Usage: emu_swsport.py <libswsport.so>
"""
import struct
import sys

from unicorn import Uc, UC_ARCH_ARM64, UC_MODE_ARM, UC_PROT_READ, UC_PROT_WRITE, UC_PROT_EXEC, UC_HOOK_CODE
from unicorn.arm64_const import (
    UC_ARM64_REG_SP, UC_ARM64_REG_LR, UC_ARM64_REG_X0, UC_ARM64_REG_X1,
    UC_ARM64_REG_X2, UC_ARM64_REG_TPIDR_EL0, UC_ARM64_REG_PC,
)

PT_LOAD = 1
SHT_RELA = 4
R_AARCH64_RELATIVE = 1027

def main(path):
    img = open(path, "rb").read()
    phoff = struct.unpack_from("<Q", img, 0x20)[0]
    phes = struct.unpack_from("<H", img, 0x36)[0]
    phn = struct.unpack_from("<H", img, 0x38)[0]
    shoff = struct.unpack_from("<Q", img, 0x28)[0]
    shes = struct.unpack_from("<H", img, 0x3a)[0]
    shn = struct.unpack_from("<H", img, 0x3c)[0]

    segs, relas = [], []
    for i in range(phn):
        t, fl, off, va, _pa, fs, ms, _al = struct.unpack_from("<IIQQQQQQ", img, phoff + i * phes)
        if t == PT_LOAD:
            segs.append((va, off, fs, ms, fl))
    for i in range(shn):
        _nm, typ, _fl, _va, off, size, _lk, _inf, _al, _es = struct.unpack_from("<IIQQQQIIQQ", img, shoff + i * shes)
        if typ == SHT_RELA:
            for j in range(size // 24):
                r_off, r_info, r_add = struct.unpack_from("<QQq", img, off + j * 24)
                if (r_info & 0xffffffff) == R_AARCH64_RELATIVE:
                    relas.append((r_off, r_add))

    mu = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
    for va, off, fs, ms, fl in segs:
        base = va & ~0xfff
        size = ((va + ms) - base + 0xfff) & ~0xfff
        prot = UC_PROT_READ | (UC_PROT_WRITE if fl & 2 else 0) | (UC_PROT_EXEC if fl & 4 else 0)
        mu.mem_map(base, size, prot)
        mu.mem_write(va, img[off:off + fs])
    for r_off, r_add in relas:
        mu.mem_write(r_off, struct.pack("<Q", r_add & 0xffffffffffffffff))

    STACK = 0x7fff00000000
    mu.mem_map(STACK, 0x200000)
    mu.reg_write(UC_ARM64_REG_SP, STACK + 0x100000)
    TLS = 0x7ffe00000000                       # stands in for tpidr_el0 (stack canary lives at +0x28)
    mu.mem_map(TLS, 0x10000)
    mu.mem_write(TLS + 0x28, struct.pack("<Q", 0xdeadbeefcafe1234))
    mu.reg_write(UC_ARM64_REG_TPIDR_EL0, TLS)

    for fn in (0x126dc, 0x13114):            # init_array[0], init_array[1]
        mu.reg_write(UC_ARM64_REG_LR, 0x1111000000000000)
        mu.emu_start(fn, 0x1111000000000000)

    # ---- dump printable runs in .data ----
    data_vaddr = 0xab000                      # .data section vaddr (readelf -SW)
    for va, off, fs, ms, fl in segs:
        if va <= data_vaddr < va + ms:
            data_size = ms
            break
    else:
        raise SystemExit("0xab000 not inside any PT_LOAD")
    blob = bytes(mu.mem_read(data_vaddr, 0x400))
    print("=== decoded .data +0x0 .. +0x400 (offset, len, repr) ===")
    i = 0
    while i < len(blob):
        if 32 <= blob[i] < 127:
            j = i
            while j < len(blob) and 32 <= blob[j] < 127:
                j += 1
            if j - i >= 3:
                print(f"+0x{i:03x}  len={j-i:3d}  {blob[i:j]!r}")
            i = j
        else:
            i += 1

    # ---- call getSecretKey with a stubbed JNIEnv ----
    env = 0x20000000
    fn_table = 0x20001000
    mu.mem_map(env, 0x2000)
    mu.mem_write(env, struct.pack("<Q", fn_table))
    captured = []
    def hook(mu_, address, size, _ud):
        if address in (0x11bac, 0x11a3c):     # NewStringUTF call sites (x1 = jstring source)
            pass
    # simplest: execute until 0x538 slot is called by patching it to a sentinel
    SENT = 0x3333000000000000
    mu.mem_map(SENT & ~0xfff, 0x1000, UC_PROT_READ | UC_PROT_EXEC)
    for slot in range(0, 0x800, 8):
        mu.mem_write(fn_table + slot, struct.pack("<Q", SENT))
    mu.mem_write(fn_table + 0x538, struct.pack("<Q", SENT))

    def sentinel_hook(mu_, address, size, _ud):
        if address == SENT:
            x1 = mu_.reg_read(UC_ARM64_REG_X1) & 0xffffffffffff
            buf = bytes(mu_.mem_read(x1, 400)) if x1 > 0x10000 else b""
            s = buf.split(b"\0")[0]
            captured.append(s)
            mu_.emu_stop()
    mu.hook_add(UC_HOOK_CODE, sentinel_hook)

    # ---- libc PLT stubs: emulate in Python instead of resolving through PLT0 ----
    # .plt = 0x10020, 0xb00 bytes, 16 B/entry; .got slot 0xaa4f8 + 8k <-> plt 0x10040 + 16k
    import subprocess
    _got2name = {}
    _ro = subprocess.run(["readelf", "-rW", path], capture_output=True, text=True).stdout
    for _ln in _ro.splitlines():
        _p = _ln.split()
        if len(_p) >= 5 and _p[2] == "R_AARCH64_JUMP_SLOT":
            _got2name[int(_p[0], 16)] = _p[4].split("@")[0]
    PLT2NAME = {}
    for _k in range(174):
        _g = 0xaa4f8 + 8 * _k
        if _g in _got2name:
            PLT2NAME[0x10040 + 16 * _k] = _got2name[_g]
    print(f"[plt] {len(PLT2NAME)} stubs mapped")

    HEAP = [0x500000000000]                 # bump allocator for malloc/_Znwm

    def libc_hook(mu_, address, size, _ud):
        name = PLT2NAME.get(address)
        if name is None:
            return
        x0 = mu_.reg_read(UC_ARM64_REG_X0)
        x1 = mu_.reg_read(UC_ARM64_REG_X1)
        x2 = mu_.reg_read(UC_ARM64_REG_X2)
        ret = 0
        if name == "strlen":
            chunk = bytes(mu_.mem_read(x0, 512))
            nul = chunk.find(b"\0")
            ret = nul if nul >= 0 else 512
        elif name in ("malloc", "_Znwm"):
            p = HEAP[0]
            HEAP[0] += (x0 + 0xfff) & ~0xfff
            mu_.mem_map(p, (x0 + 0xfff) & ~0xfff)
            ret = p
        elif name == "memset":
            mu_.mem_write(x0, b"\0" * x2)
        elif name == "memcpy":
            mu_.mem_write(x0, bytes(mu_.mem_read(x1, x2)))
        elif name in ("free", "EVP_CIPHER_CTX_cleanup"):
            ret = 0
        elif name == "EVP_aes_128_cbc":
            ret = 0xdead0001
        elif name == "EVP_CIPHER_CTX_init":
            ret = 0
        elif name == "EVP_EncryptInit_ex":
            key_p, iv_p = mu_.reg_read(UC_ARM64_REG_X3), mu_.reg_read(UC_ARM64_REG_X4)
            try:
                key = bytes(mu_.mem_read(key_p, 16))
                iv = bytes(mu_.mem_read(iv_p, 16))
                print(f"  [EVP_EncryptInit_ex] key={key.hex()} iv={iv!r}")
            except Exception:
                pass
            ret = 1
        elif name == "EVP_EncryptUpdate":
            ret = 1
        elif name == "EVP_EncryptFinal_ex":
            ret = 1
        else:
            ret = 0
        mu_.reg_write(UC_ARM64_REG_X0, ret)
        mu_.reg_write(UC_ARM64_REG_PC, mu_.reg_read(UC_ARM64_REG_LR))
    mu.hook_add(UC_HOOK_CODE, libc_hook)

    trace = []
    def trace_hook(mu_, address, size, _ud):
        trace.append(address)
    mu.hook_add(UC_HOOK_CODE, trace_hook)

    for idx in range(0, 9):
        captured.clear()
        mu.reg_write(UC_ARM64_REG_SP, STACK + 0x100000)
        mu.reg_write(UC_ARM64_REG_X0, env)          # JNIEnv*
        mu.reg_write(UC_ARM64_REG_X2, idx)          # jint index
        mu.reg_write(UC_ARM64_REG_LR, 0x1111000000000001)
        try:
            mu.emu_start(0x1198c, 0x1111000000000001)
        except Exception as exc:                    # noqa: BLE001
            print(f"index {idx}: emu error {exc} at pc={mu.reg_read(UC_ARM64_REG_PC):#x}")
            print("   last pcs:", " ".join(hex(a) for a in trace[-220:]))
        trace.clear()
        print(f"getSecretKey({idx}) = {captured[0]!r}" if captured else f"getSecretKey({idx}) = <no capture>")

if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "../lib/arm64-v8a/libswsport.so")
