#!/usr/bin/env python3
"""Emulate libnetseckit JNI_OnLoad so that the RegisterNatives table can be read.

The table lives at .data+0x181120 and is all-zero on disk; the builder at 0x227ac
fills it at runtime. We run:

    JNI_OnLoad(vm, reserved)   0x5a29c   -> GetEnv(vm,&env,0x10004) -> helper(env)
      helper(env)              0x227ac   -> (*env)[0x6b8](env, cls, methods, n)

and capture (class, methods pointer, count) at the RegisterNatives sentinel, then
dump the method array as (name, signature, fnPtr) using the real page contents.

Usage: emu_netsec.py <libnetseckit-4.2.4.so>
"""
import struct
import sys

from unicorn import (Uc, UC_ARCH_ARM64, UC_MODE_ARM, UC_PROT_READ, UC_PROT_WRITE,
                     UC_PROT_EXEC, UC_HOOK_CODE, UC_HOOK_MEM_WRITE, UcError)
from unicorn.arm64_const import (
    UC_ARM64_REG_SP, UC_ARM64_REG_LR, UC_ARM64_REG_X0, UC_ARM64_REG_X1,
    UC_ARM64_REG_X2, UC_ARM64_REG_X3, UC_ARM64_REG_X4, UC_ARM64_REG_X5,
    UC_ARM64_REG_X6, UC_ARM64_REG_X7, UC_ARM64_REG_X8, UC_ARM64_REG_PC,
    UC_ARM64_REG_TPIDR_EL0,
)

PT_LOAD, SHT_RELA, SHT_DYNSYM, SHT_STRTAB = 1, 4, 11, 3
R_AARCH64_RELATIVE, R_AARCH64_JUMP_SLOT, R_AARCH64_GLOB_DAT = 1027, 1026, 1025

STUB_BASE = 0x444400000000
RET = 0x1111000000000000
SENT = 0x333300000000
ENV, FTAB = 0x20000000, 0x20001000
TLS, STACK = 0x7ffe00000000, 0x7fff00000000
HEAP = 0x5000000000

# JNIEnv function indexes (AArch64, 8-byte pointers)
JNI_GETENV = 0x30
JNI_REGNAT = 0x6b8


def cstr(mu, p, limit=512):
    out = bytearray()
    for i in range(limit):
        b = mu.mem_read(p + i, 1)[0]
        if b == 0:
            break
        out.append(b)
    return bytes(out)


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
                rtyp, sym = r_info & 0xffffffff, r_info >> 32
                if rtyp == R_AARCH64_RELATIVE:
                    relas.append((r_off, r_add))
                elif rtyp in (R_AARCH64_JUMP_SLOT, R_AARCH64_GLOB_DAT):
                    jmps.append((r_off, sym))
        elif typ == SHT_DYNSYM:
            dynsym_off = off
        elif typ == SHT_STRTAB and dynstr_off is None:
            dynstr_off = off

    def symname(idx):
        st_name = struct.unpack_from("<I", img, dynsym_off + idx * 24)[0]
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

    stubs, stub_by_name = {}, {}
    for r_off, sym in jmps:
        name = symname(sym).split("@")[0]
        val = symval(sym)
        if val:
            mu.mem_write(r_off, struct.pack("<Q", val))
            continue
        addr = STUB_BASE + len(stubs) * 0x1000
        mu.mem_map(addr, 0x1000, UC_PROT_READ | UC_PROT_EXEC)
        stubs[addr] = name
        stub_by_name.setdefault(name, addr)
        mu.mem_write(r_off, struct.pack("<Q", addr))

    mu.mem_map(HEAP, 0x800000)
    heap_ptr = [HEAP + 0x1000]

    calls = []

    def on_stub(mu_, address, size, _ud):
        name = stubs[address]
        calls.append(name)
        if name == "strlen":
            mu_.reg_write(UC_ARM64_REG_X0, len(cstr(mu_, mu_.reg_read(UC_ARM64_REG_X0), 4096)))
        elif name in ("memcpy", "memmove", "strncpy", "strcpy"):
            d, s, n = (mu_.reg_read(r) for r in (UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2))
            if name in ("strcpy", "strncpy"):
                src = cstr(mu_, s)
                n = len(src) + (1 if name == "strcpy" else 0)
                mu_.mem_write(d, src[:n].ljust(n, b"\0"))
            else:
                mu_.mem_write(d, bytes(mu_.mem_read(s, n)))
        elif name == "memset":
            d, v, n = (mu_.reg_read(r) for r in (UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2))
            mu_.mem_write(d, bytes([v & 0xff]) * n)
        elif name in ("malloc", "calloc", "realloc", "_Znwm", "_Znam"):
            n = mu_.reg_read(UC_ARM64_REG_X0) or 1
            if name == "calloc":
                n = n * (mu_.reg_read(UC_ARM64_REG_X1) or 1)
            p = heap_ptr[0]
            heap_ptr[0] = (p + n + 0x1f) & ~0xf
            mu_.mem_write(p, b"\0" * min(n, 0x1000))
            mu_.reg_write(UC_ARM64_REG_X0, p)
        elif name in ("free", "_ZdlPv", "_ZdaPv"):
            mu_.reg_write(UC_ARM64_REG_X0, 0)
        elif name in ("gettimeofday", "time", "getpid", "rand", "srand", "pthread_once",
                      "pthread_mutex_lock", "pthread_mutex_unlock", "pthread_key_create",
                      "pthread_setspecific", "pthread_getspecific", "atexit",
                      "__cxa_atexit", "setlocale", "__ctype_get_mb_cur_max",
                      "__google_potentially_blocking_region_begin",
                      "__google_potentially_blocking_region_end",
                      "dl_iterate_phdr", "signal", "raise", "abort"):
            mu_.reg_write(UC_ARM64_REG_X0, 0 if name != "rand" else 0)
        elif name in ("memcmp", "strcmp", "strncmp", "strcasecmp", "strncasecmp"):
            a, b = mu_.reg_read(UC_ARM64_REG_X0), mu_.reg_read(UC_ARM64_REG_X1)
            n = mu_.reg_read(UC_ARM64_REG_X2) if name in ("memcmp", "strncmp", "strncasecmp") else 64
            sa, sb = cstr(mu_, a), cstr(mu_, b)
            if name in ("memcmp",):
                sa, sb = bytes(mu_.mem_read(a, n)), bytes(mu_.mem_read(b, n))
            else:
                sa, sb = sa[:n], sb[:n]
            r = 0 if sa == sb else (1 if sa > sb else -1)
            mu_.reg_write(UC_ARM64_REG_X0, r)
        elif name == "memchr":
            p, c, n = (mu_.reg_read(r) for r in (UC_ARM64_REG_X0, UC_ARM64_REG_X1, UC_ARM64_REG_X2))
            buf = bytes(mu_.mem_read(p, n))
            i = buf.find(bytes([c & 0xff]))
            mu_.reg_write(UC_ARM64_REG_X0, 0 if i < 0 else p + i)
        else:
            raise SystemExit(f"called unimplemented stub {name}")
        mu_.reg_write(UC_ARM64_REG_PC, mu_.reg_read(UC_ARM64_REG_LR))

    mu.hook_add(UC_HOOK_CODE, on_stub, begin=STUB_BASE, end=STUB_BASE + 0x200000)

    mu.mem_map(STACK, 0x400000)
    mu.mem_map(TLS, 0x10000)
    mu.mem_write(TLS + 0x28, struct.pack("<Q", 0xdeadbeefcafe1234))
    mu.reg_write(UC_ARM64_REG_TPIDR_EL0, TLS)

    mu.mem_map(ENV, 0x4000)
    mu.mem_write(ENV, struct.pack("<Q", FTAB))
    mu.mem_map(SENT & ~0xfff, 0x1000, UC_PROT_READ | UC_PROT_EXEC)
    for slot in range(0, 0x800, 8):
        mu.mem_write(FTAB + slot, struct.pack("<Q", SENT + slot))

    env_out = TLS + 0x1000
    tables = []
    seen = set()
    seq = []
    probe = []
    def on_trace(mu_, address, size, _ud):
        seen.add(address)
        if 0x227ac <= address < 0x2b000:
            seq.append(address)
        if address == 0x26668:
            w26 = mu_.reg_read(UC_ARM64_REG_X26) & 0xffffffff
            tbl = bytes(mu_.mem_read(0x181120, 24))
            nz = sum(1 for b in bytes(mu_.mem_read(0x181120, 0x100)) if b)
            probe.append((len(seq), w26, tbl.hex(), nz))

    def on_sentinel(mu_, address, size, _ud):
        slot = address - SENT
        lr = mu_.reg_read(UC_ARM64_REG_LR)
        if slot == JNI_GETENV:
            # GetEnv(vm, JNIEnv** out, jint version) -> write our env stub out
            out_p = mu_.reg_read(UC_ARM64_REG_X1)
            try:
                mu_.mem_write(out_p, struct.pack("<Q", ENV))
            except Exception:
                print(f"[GetEnv] out param 0x{out_p:x} not writable")
            mu_.reg_write(UC_ARM64_REG_X0, 0)          # JNI_OK
        elif slot == JNI_REGNAT:
            cls = mu_.reg_read(UC_ARM64_REG_X1)
            mptr = mu_.reg_read(UC_ARM64_REG_X2)
            cnt = mu_.reg_read(UC_ARM64_REG_X3) & 0xffffffff
            print(f"[RegisterNatives] env=0x{mu_.reg_read(UC_ARM64_REG_X0):x} "
                  f"cls=0x{cls:x} methods=0x{mptr:x} n={cnt}")
            tables.append((cls, mptr, cnt))
            mu_.reg_write(UC_ARM64_REG_X0, 0)
        else:
            a1 = mu_.reg_read(UC_ARM64_REG_X1)
            try:
                txt = cstr(mu_, a1, 96)
            except Exception:
                txt = b""
            print(f"[jni slot 0x{slot:x}] x1=0x{a1:x} {txt[:64]!r} lr=0x{lr:x}")
            mu_.reg_write(UC_ARM64_REG_X0, 0)
        mu_.reg_write(UC_ARM64_REG_PC, lr)

    mu.hook_add(UC_HOOK_CODE, on_sentinel, begin=SENT, end=SENT + 0x800)
    mu.hook_add(UC_HOOK_CODE, on_trace, begin=0x0, end=0x190000)
    writes = []
    def on_write(mu_, access, address, size, value, _ud):
        if 0x181120 <= address < 0x181200:
            writes.append((address, size, value))
    mu.hook_add(UC_HOOK_MEM_WRITE, on_write)

    # JNI_OnLoad(vm, reserved)
    mu.reg_write(UC_ARM64_REG_SP, STACK + 0x200000)
    mu.reg_write(UC_ARM64_REG_X0, ENV)          # JavaVM*
    mu.reg_write(UC_ARM64_REG_X1, 0)
    mu.reg_write(UC_ARM64_REG_LR, RET)
    try:
        mu.emu_start(0x5a29c, RET)
        print("[JNI_OnLoad] returned normally")
    except UcError as exc:
        print(f"[JNI_OnLoad] stopped: {exc} pc=0x{mu.reg_read(UC_ARM64_REG_PC):x}")

    print(f"[mem-write 0x181120..0x181200] writes={len(writes)}")
    for a, sz, v in writes:
        print(f"   +0x{a-0x181120:02x} sz={sz} val=0x{v:x}")
    print("=== JNINativeMethod array @0x181120 (runtime-filled) ===")
    for i in range(14):
        rec = bytes(mu.mem_read(0x181120 + i * 24, 24))
        n_p, s_p, f_p = struct.unpack("<QQQ", rec)
        try:
            nm = cstr(mu, n_p).decode("latin1")
            sg = cstr(mu, s_p).decode("latin1")
        except Exception:
            nm, sg = f"<bad 0x{n_p:x}>", f"<bad 0x{s_p:x}>"
        print(f"  [{i}] fn=0x{f_p:06x}  {nm!r}  {sg!r}")
    print(f"[probe 0x26668] hits={len(probe)}")
    for row in probe[:8]:
        print(f"   seq={row[0]} w26=0x{row[1]:x} tbl[0:24]={row[2]} nonzero_bytes_in_table={row[3]}")
    print(f"[trace] executed={len(seen)} insns; in 0x227ac..0x2b000: {len(seq)} insns")
    print("[trace] tail of builder:", " ".join(hex(a) for a in seq[-40:]))
    for t in (0x5a29c, 0x227ac, 0x2862c, 0x28644):
        print(f"[trace] 0x{t:x} executed: {t in seen}")
    print("libc/libdl calls during run:", {
        n: calls.count(n) for n in sorted(set(calls))
    })

    for cls, mptr, cnt in tables:
        print(f"\n=== native method table @ 0x{mptr:x} ({cnt} entries) class=0x{cls:x} ===")
        for i in range(cnt):
            name_p, sig_p, fn = struct.unpack_from("<QQQ", bytes(mu.mem_read(mptr + i * 24, 24)), 0)
            print(f"  [{i}] 0x{fn:06x}  {cstr(mu, name_p).decode('latin1')}"
                  f"  {cstr(mu, sig_p).decode('latin1')}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "../lib/arm64-v8a/libnetseckit-4.2.4.so")
