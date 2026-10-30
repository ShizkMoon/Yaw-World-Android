#!/usr/bin/env python3
"""Linear-sweep AArch64 disassembler helper for the native-layer analysis.

Usage:
  armdis.py <elf> <vaddr> [--max N] [--resolve] [--stop-ret] [--follow-adrp]

Prints addr, raw bytes, mnemonic and operand string. With --resolve, ADRP/ADD
pairs and literal LDRs are annotated with the computed target address so that
.data / jump-table / bss references are visible in the listing.
"""
import sys
import struct
import argparse

from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM, CS_OP_IMM, CS_OP_REG, CS_OP_MEM
import capstone.arm64 as a64
ARM64_REG_PC = a64.ARM64_REG_PC if hasattr(a64,'ARM64_REG_PC') else 0


PT_LOAD = 1

def load_segments(path):
    img = open(path, "rb").read()
    phoff = struct.unpack_from("<Q", img, 0x20)[0]
    phentsize = struct.unpack_from("<H", img, 0x36)[0]
    phnum = struct.unpack_from("<H", img, 0x38)[0]
    segs = []
    for i in range(phnum):
        p_type, _flags, p_offset, p_vaddr, _paddr, p_filesz, p_memsz, _align = \
            struct.unpack_from("<IIQQQQQQ", img, phoff + i * phentsize)
        if p_type == PT_LOAD:
            segs.append((p_vaddr, p_offset, p_filesz))
    return img, segs

def vaddr_to_off(segs, vaddr):
    for va, off, size in segs:
        if va <= vaddr < va + size:
            return off + (vaddr - va)
    return None

def read_bytes(img, segs, vaddr, n):
    off = vaddr_to_off(segs, vaddr)
    if off is None:
        return b""
    return img[off:off + n]

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("elf")
    ap.add_argument("vaddr", type=lambda s: int(s, 0))
    ap.add_argument("--max", type=int, default=400)
    ap.add_argument("--stop-ret", action="store_true")
    ap.add_argument("--no-bytes", action="store_true")
    args = ap.parse_args()

    img, segs = load_segments(args.elf)
    code = read_bytes(img, segs, args.vaddr, args.max * 4)
    md = Cs(CS_ARCH_ARM64, CS_MODE_ARM)
    md.detail = True

    reg_vals = {}
    out = []
    for insn in md.disasm(code, args.vaddr):
        addr = insn.address
        mn = insn.mnemonic
        op = insn.op_str
        note = ""
        # resolve adrp / add pairs
        if mn == "adrp" and insn.operands:
            dst = insn.operands[0].reg
            imm = insn.operands[1].imm
            reg_vals[dst] = imm
        elif mn == "add" and insn.operands and insn.operands[1].type == CS_OP_REG \
                and insn.operands[1].reg in reg_vals and insn.operands[2].type == CS_OP_IMM:
            base = reg_vals[insn.operands[1].reg]
            tgt = base + insn.operands[2].imm
            reg_vals[insn.operands[0].reg] = tgt
            note = f"  ; -> {tgt:#x}"
            if vaddr_to_off(segs, tgt) is not None:
                data = read_bytes(img, segs, tgt, 24)
                printable = bytes(c if 32 <= c < 127 else 46 for c in data)
                note += f"  [{printable.decode('ascii')}]"
        elif mn == "ldr" and insn.op_str.startswith(("x","w")) and "[pc" in insn.op_str:
            mem = insn.operands[-1].mem
            tgt = addr + mem.disp
            note = f"  ; [lit] -> {tgt:#x}"
            data = read_bytes(img, segs, tgt, 8)
            if len(data) == 8:
                note += f" = {struct.unpack('<Q', data)[0]:#x}"
        elif "[x" in insn.op_str and insn.operands and insn.operands[-1].type == CS_OP_MEM:
            mem = insn.operands[-1].mem
            if mem.base in reg_vals:
                tgt = reg_vals[mem.base] + mem.disp
                note = f"  ; -> {tgt:#x}"
                data = read_bytes(img, segs, tgt, 16)
                if data:
                    note += "  [%s]" % " ".join("%02x" % b for b in data)
        raw = code[(addr - args.vaddr):(addr - args.vaddr) + 4].hex()
        prefix = "" if args.no_bytes else f"{raw}  "
        out.append(f"{addr:#08x}  {prefix}{mn:<8} {op}{note}")
        if args.stop_ret and mn in ("ret", "br", "b"):
            break
    sys.stdout.write("\n".join(out) + "\n")

if __name__ == "__main__":
    main()
