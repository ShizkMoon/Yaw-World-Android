#!/usr/bin/env python3
"""Find ADRP-based references to target vaddrs inside an ELF (arm64).

Usage: xrefs.py <elf> <t1>[,<t2>...]
"""
import sys, struct
from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM

PT_LOAD = 1
def load(path):
    img = open(path,'rb').read()
    phoff = struct.unpack_from("<Q", img, 0x20)[0]
    phes = struct.unpack_from("<H", img, 0x36)[0]
    phn = struct.unpack_from("<H", img, 0x38)[0]
    segs=[]
    for i in range(phn):
        t,_fl,off,va,_pa,fs,ms,_al = struct.unpack_from("<IIQQQQQQ", img, phoff+i*phes)
        if t==PT_LOAD: segs.append((va,off,fs,ms,_fl))
    return img,segs

def v2o(segs,v):
    for va,off,fs,ms,fl in segs:
        if va <= v < va+fs: return off+(v-va)
    return None

def main():
    img,segs = load(sys.argv[1])
    targets = {int(x,0) for x in sys.argv[2].split(",")}
    ex = [s for s in segs if s[4] & 1][0]
    code = img[ex[1]:ex[1]+ex[2]]
    md = Cs(CS_ARCH_ARM64, CS_MODE_ARM)
    reg = {}
    for insn in md.disasm(code, ex[0]):
        mn, op = insn.mnemonic, insn.op_str
        if mn == "adrp":
            a, b = op.split(", ")
            reg[a] = int(b, 0)
        elif mn in ("add","ldr") and op.startswith("x"):
            parts = [p.strip() for p in op.split(",")]
            base = parts[1].strip("[]").split(",")[0]
            if base in reg:
                off = parts[2].strip("]") if mn=="add" else parts[2].split("]")[0]
                try: t = reg[base] + int(off,0)
                except ValueError: continue
                if t in targets:
                    print(f"{insn.address:#x}  {mn} {op}   -> {t:#x}")

main()
