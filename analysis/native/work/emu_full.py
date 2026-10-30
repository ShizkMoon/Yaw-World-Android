#!/usr/bin/env python3
"""Re-implementation of docs/15 §2.2 with a small libc shim so that the JNI entry
points can actually run to completion.

Outputs
  * the decoded `.data` image with per-offset printable runs,
  * `getSecretKey(0..8)`,
  * `getBluetoothInfo(...)` for a sample argument set,
  * the AES-CBC IV actually passed to `EVP_EncryptInit_ex`.

Usage: emu_full.py <libswsport.so>
"""
import struct
import sys

from unicorn import (Uc, UC_ARCH_ARM64, UC_MODE_ARM, UC_PROT_READ, UC_PROT_WRITE,
                     UC_PROT_EXEC, UC_HOOK_CODE, UcError)
from unicorn.arm64_const import (
    UC_ARM64_REG_SP, UC_ARM64_REG_LR, UC_ARM64_REG_X0, UC_ARM64_REG_X1,
    UC_ARM64_REG_X2, UC_ARM64_REG_X3, UC_ARM64_REG_X4, UC_ARM64_REG_X5,
    UC_ARM64_REG_X6, UC_ARM64_REG_X7, UC_ARM64_REG_PC, UC_ARM64_REG_TPIDR_EL0,
)

PT_LOAD, SHT_RELA = 1, 4
R_AARCH64_RELATIVE, R_AARCH64_JUMP_SLOT = 1027, 1026

STUB_BASE = 0x444400000000
RET = 0x1111000000000000

# libc functions we must shim to let strlen/append paths complete
LIBC_NAMES = {"strlen", "memcpy", "memmove", "memset", "malloc", "calloc", "realloc",
              "free", "strerror", "__stack_chk_fail", "abort"}


def main(path):
    img = open(path, "rb").read()
    phoff = struct.unpack_from("<Q", img, 0x20)[0]
    phes = struct.unpack_from("<H", img, 0x36)[0]
    phn = struct.unpack_from("<H", img, 0x38)[0]
    shoff = struct.unpack_from("<Q", img, 0x28)[0]
    shes = struct.unpack_from("<H", img, 0x3a)[0]
    shn = struct.unpack_from("<H", img, 0x3c)[0]

    segs, relas, jmps = [], [], []
    for i in range(phn):
        t, fl, off, va, _pa, fs, ms, _al = struct.unpack_from("<IIQQQQQQ", img, phoff + i * phes)
        if t == PT_LOAD:
            segs.append((va, off, fs, ms, fl))
    dynsym_off = dynstr_off = None
    for i in range(shn):
        _nm, typ, _fl, _va, off, size, _lk, _inf, _al, _es = struct.unpack_from("<IIQQQQIIQQ", img, shoff + i * shes)
        if typ == SHT_RELA:
            for j in range(size // 24):
                r_off, r_info, r_add = struct.unpack_from("<QQq", img, off + j * 24)
                typ = r_info & 0xffffffff
                sym = r_info >> 32
                if typ == R_AARCH64_RELATIVE:
                    relas.append((r_off, r_add))
                elif typ == R_AARCH64_JUMP_SLOT:
                    jmps.append((r_off, sym))
        if typ == 11:                      # SHT_DYNSYM
            dynsym_off, _ = off, size
        if typ == 3:                       # SHT_STRTAB (first one == .dynstr in practice)
            if dynstr_off is None:
                dynstr_off = off

    def symname(idx):
        off = dynsym_off + idx * 24
        st_name = struct.unpack_from("<I", img, off)[0]
        end = img.find(b"\0", dynstr_off + st_name)
        return img[dynstr_off + st_name:end].decode("latin1")

    def symval(idx):
        return struct.unpack_from("<Q", img, dynsym_off + idx * 24 + 8)[0]

    mu = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
    for va, off, fs, ms, fl in segs:
        base = va & ~0xfff
        size = ((va + ms) - base + 0xfff) & ~0xfff
        prot = UC_PROT_READ | (UC_PROT_WRITE if fl & 2 else 0) | (UC_PROT_EXEC if fl & 4 else 0)
        mu.mem_map(base, size, prot)
        mu.mem_write(va, img[off:off + fs])
    for r_off, r_add in relas:
        mu.mem_write(r_off, struct.pack("<Q", r_add & 0xffffffffffffffff))

    # ---- shim table for unresolved libc imports ----
    stubs = {}
    stub_by_name = {}
    for r_off, sym in jmps:
        name = symname(sym).split("@")[0]
        val = symval(sym)
        if val:
            mu.mem_write(r_off, struct.pack("<Q", val))
            continue
        addr = STUB_BASE + len(stubs) * 0x1000
        if addr not in stubs.values():
            mu.mem_map(addr, 0x1000, UC_PROT_READ | UC_PROT_EXEC)
        stubs[addr] = name
        stub_by_name[name] = addr
        mu.mem_write(r_off, struct.pack("<Q", addr))

    HEAP = 0x5000000000
    mu.mem_map(HEAP, 0x400000)
    heap_ptr = [HEAP + 0x1000]

    def on_stub(mu_, address, size, _ud):
        name = stubs[address]
        if name == "strlen":
            p = mu_.reg_read(UC_ARM64_REG_X0)
            n = 0
            while mu_.mem_read(p + n, 1) != b"\0":
                n += 1
            mu_.reg_write(UC_ARM64_REG_X0, n)
        elif name in ("memcpy", "memmove"):
            d, s, n = (mu_.reg_read(r) for r in (UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2))
            mu_.mem_write(d, bytes(mu_.mem_read(s, n)))
        elif name == "memset":
            d, v, n = (mu_.reg_read(r) for r in (UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2))
            mu_.mem_write(d, bytes([v & 0xff]) * n)
        elif name in ("malloc", "calloc", "realloc"):
            n = mu_.reg_read(UC_ARM64_REG_X0) or 1
            p = heap_ptr[0]
            heap_ptr[0] = (p + n + 0x1f) & ~0xf
            mu_.reg_write(UC_ARM64_REG_X0, p)
        elif name in ("free",):
            mu_.reg_write(UC_ARM64_REG_X0, 0)
        elif name in ("_Znwm", "_Znam"):
            n = mu_.reg_read(UC_ARM64_REG_X0) or 1
            p = heap_ptr[0]
            heap_ptr[0] = (p + n + 0x1f) & ~0xf
            mu_.reg_write(UC_ARM64_REG_X0, p)
        elif name.startswith("EVP_") or name.startswith("OPENSSL_") \
                or name.startswith("CRYPTO_") or name.startswith("SHA") \
                or name.startswith("MD5_"):
            # libcrypto: returns a non-NULL handle for the cipher/getter entry
            # points so that the surrounding code keeps its pointer, everything
            # else is a no-op.  We only need the arguments, not the ciphertext.
            mu_.reg_write(UC_ARM64_REG_X0, 0x1111000000001000
                          if name in ("EVP_aes_128_cbc", "EVP_aes_256_cbc",
                                      "EVP_CIPHER_CTX_new") else 0)
        elif name == "strerror":
            mu_.reg_write(UC_ARM64_REG_X0, 0)
        else:
            raise SystemExit(f"called unimplemented stub {name}")
        mu_.reg_write(UC_ARM64_REG_PC, mu_.reg_read(UC_ARM64_REG_LR))

    mu.hook_add(UC_HOOK_CODE, on_stub, begin=STUB_BASE, end=STUB_BASE + 0x100000)

    STACK = 0x7fff00000000
    mu.mem_map(STACK, 0x400000)
    TLS = 0x7ffe00000000
    mu.mem_map(TLS, 0x10000)
    mu.mem_write(TLS + 0x28, struct.pack("<Q", 0xdeadbeefcafe1234))
    mu.reg_write(UC_ARM64_REG_TPIDR_EL0, TLS)

    def reset_sp():
        mu.reg_write(UC_ARM64_REG_SP, STACK + 0x200000)

    reset_sp()
    for fn in (0x126dc, 0x13114):
        mu.reg_write(UC_ARM64_REG_LR, RET)
        mu.emu_start(fn, RET)

    data_vaddr = 0xab000
    blob = bytes(mu.mem_read(data_vaddr, 0x400))
    print("=== decoded .data, printable runs >= 3 chars ===")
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
    print("=== raw .data +0x1c0 .. +0x210 (bluetooth separators) ===")
    print(" ".join(f"{b:02x}" for b in blob[0x1c0:0x210]))

    # ---- JNIEnv stub: slot 0x538 = NewStringUTF ----
    env, ftab = 0x20000000, 0x20001000
    mu.mem_map(0x20000000, 0x4000)
    mu.mem_write(env, struct.pack("<Q", ftab))
    SENT = 0x333300000000
    mu.mem_map(SENT & ~0xfff, 0x1000, UC_PROT_READ | UC_PROT_EXEC)
    for slot in range(0, 0x800, 8):
        mu.mem_write(ftab + slot, struct.pack("<Q", SENT + slot))
    captured = []
    jni_buf = [heap_ptr[0]]
    heap_ptr[0] += 0x1000

    def on_sentinel(mu_, address, size, _ud):
        slot = address - SENT
        lr = mu_.reg_read(UC_ARM64_REG_LR)
        if slot == 0x538:                        # NewStringUTF(env, const char*)
            p = mu_.reg_read(UC_ARM64_REG_X1)
            if p:
                n = 0
                while mu_.mem_read(p + n, 1) != b"\0":
                    n += 1
                captured.append(bytes(mu_.mem_read(p, n)))
            mu_.reg_write(UC_ARM64_REG_X0, 1)
        elif slot == 0x548:                      # GetStringUTFChars -> char*
            mu_.reg_write(UC_ARM64_REG_X0, mu_.reg_read(UC_ARM64_REG_X1))
        elif slot == 0x558:                      # GetArrayLength -> jsize
            mu_.reg_write(UC_ARM64_REG_X0, 16)
        elif slot == 0x5c0:                      # GetByteArrayElements -> jbyte*
            mu_.reg_write(UC_ARM64_REG_X0, mu_.reg_read(UC_ARM64_REG_X1) + 16)
        elif slot == 0x580:                      # NewByteArray(length) -> jbyteArray
            mu_.reg_write(UC_ARM64_REG_X0, jni_buf[0])
        elif slot == 0x680:                      # SetByteArrayRegion(arr,0,len,buf)
            arr = mu_.reg_read(UC_ARM64_REG_X1)
            n = mu_.reg_read(UC_ARM64_REG_X3)
            buf = mu_.reg_read(UC_ARM64_REG_X4)
            mu_.mem_write(jni_buf[0] + 16, bytes(mu_.mem_read(buf, n)))
            mu_.reg_write(UC_ARM64_REG_X0, 0)
        else:                                    # Release* etc: no-op, return 0
            mu_.reg_write(UC_ARM64_REG_X0, 0)
        mu_.reg_write(UC_ARM64_REG_PC, lr)

    mu.hook_add(UC_HOOK_CODE, on_sentinel, begin=SENT, end=SENT + 0x800)

    print("=== getSecretKey(0..8) ===")
    for idx in range(9):
        captured.clear()
        reset_sp()
        mu.reg_write(UC_ARM64_REG_X0, env)
        mu.reg_write(UC_ARM64_REG_X2, idx)
        mu.reg_write(UC_ARM64_REG_LR, RET + 1)
        tr = []
        h = mu.hook_add(UC_HOOK_CODE, lambda m, a, z, u: tr.append(a))
        try:
            mu.emu_start(0x1198c, RET + 1)
            print(f"  {idx}: {captured[0]!r}")
        except UcError as exc:
            from unicorn.arm64_const import UC_ARM64_REG_PC as _PC
            print(f"  {idx}: emulation failed ({exc}) pc={mu.reg_read(_PC):#x}")
            print("    tail:", " ".join(hex(a) for a in tr[-24:]))
        mu.hook_del(h)

    print("=== getBluetoothInfo(env, cls, s1..s6) ===")
    args = [b"AA:BB:CC:DD:EE:FF", b"sig1", b"n1", b"sig2", b"n2", b"sig3"]
    ptrs = []
    for a in args:
        p = heap_ptr[0]
        mu.mem_write(p, a + b"\0")
        heap_ptr[0] += 0x40
        ptrs.append(p)
    captured.clear()
    reset_sp()
    mu.reg_write(UC_ARM64_REG_X0, env)
    mu.reg_write(UC_ARM64_REG_X1, 0)
    for i, reg in enumerate((UC_ARM64_REG_X2, UC_ARM64_REG_X3,
                             UC_ARM64_REG_X4, UC_ARM64_REG_X5,
                             UC_ARM64_REG_X6, UC_ARM64_REG_X7)):
        mu.reg_write(reg, ptrs[i])
    mu.reg_write(UC_ARM64_REG_LR, RET + 2)
    try:
        mu.emu_start(0x11de8, RET + 2)
        print(f"  result: {captured[0]!r}" if captured else "  result: <none>")
    except UcError as exc:
        print(f"  emulation failed ({exc})")

    # ---- AES IV capture: hook the PLT entry for EVP_EncryptInit_ex ----
    evp_addr = stub_by_name.get("EVP_EncryptInit_ex")
    print("=== encodeByAES key/IV capture ===")
    if evp_addr is None:
        print("  EVP_EncryptInit_ex not imported; cannot capture IV statically")
    else:
        got = []
        def on_evp(mu_, address, size, _ud):
            if address != evp_addr:
                return
            _ctx, _cipher, _eng = (mu_.reg_read(r) for r in
                                   (UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2))
            key = mu_.reg_read(UC_ARM64_REG_X3)
            iv = mu_.reg_read(UC_ARM64_REG_X4)
            print(f"  [EVP_EncryptInit_ex] ctx={_ctx:#x} cipher={_cipher:#x} "
                  f"engine={_eng:#x} key={key:#x} iv={iv:#x}")
            got.append((bytes(mu_.mem_read(key, 16)), bytes(mu_.mem_read(iv, 16)) if iv else None))
        h = mu.hook_add(UC_HOOK_CODE, on_evp, begin=evp_addr, end=evp_addr + 4)
        # build a byte[] jbyteArray stub: Java byte[] layout -> 16-byte header + data
        ka, ia = heap_ptr[0], heap_ptr[0] + 0x100
        heap_ptr[0] += 0x200
        mu.mem_write(ka, struct.pack("<IIQ", 1, 16, 16) + b"0123456789abcdef")
        mu.mem_write(ia, struct.pack("<IIQ", 1, 16, 16) + b"hello world 1234")
        # GetByteArrayElements (0x5c0) must return the data pointer; stub via env slot
        reset_sp()
        mu.reg_write(UC_ARM64_REG_X0, env)
        mu.reg_write(UC_ARM64_REG_X1, 0)
        mu.reg_write(UC_ARM64_REG_X2, ka)
        mu.reg_write(UC_ARM64_REG_X3, ia)
        mu.reg_write(UC_ARM64_REG_LR, RET + 3)
        try:
            mu.emu_start(0x11008, RET + 3)
        except UcError as exc:
            print(f"  encodeByAES emulation stopped: {exc}")
        mu.hook_del(h)
        for k, iv in got:
            print(f"  key={k.hex()} iv={iv}"
                  if iv else f"  key={k.hex()} iv=None")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "../lib/arm64-v8a/libswsport.so")
