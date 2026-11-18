import capstone.Capstone;
import capstone.api.Instruction;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Minimal AArch64 disassembler for ranges of a shared object, used to inspect
 * libnetseckit-4.2.4.so. Args: <so> <startHex> <endHex>. Prints
 * "addr: hexbytes  mnemonic operands" per instruction.
 */
public final class Dis {
    public static void main(String[] args) throws Exception {
        byte[] elf = Files.readAllBytes(Paths.get(args[0]));
        long start = Long.parseLong(args[1].replace("0x", ""), 16);
        long end = Long.parseLong(args[2].replace("0x", ""), 16);
        ByteBuffer bb = ByteBuffer.wrap(elf).order(ByteOrder.LITTLE_ENDIAN);
        long phoff = bb.getLong(0x20);
        int phentsize = bb.getShort(0x36) & 0xffff;
        int phnum = bb.getShort(0x38) & 0xffff;
        byte[] code = new byte[(int) (end - start)];
        int filled = 0;
        for (int i = 0; i < phnum; i++) {
            int base = (int) (phoff + (long) i * phentsize);
            int type = bb.getInt(base);
            if (type != 1) {
                continue;
            }
            long off = bb.getLong(base + 0x08);
            long vaddr = bb.getLong(base + 0x10);
            long filesz = bb.getLong(base + 0x20);
            long lo = Math.max(start, vaddr);
            long hi = Math.min(end, vaddr + filesz);
            if (lo >= hi) {
                continue;
            }
            int n = (int) (hi - lo);
            System.arraycopy(elf, (int) (off + (lo - vaddr)), code, (int) (lo - start), n);
            filled += n;
        }
        Capstone cs = new Capstone(Capstone.CS_ARCH_ARM64, Capstone.CS_MODE_ARM);
        for (Instruction insn : cs.disasm(code, start, code.length / 4)) {
            StringBuilder hex = new StringBuilder();
            for (byte b : insn.getBytes()) {
                hex.append(String.format("%02x", b));
            }
            System.out.printf("%x: %-10s %-8s %s%n", insn.getAddress(), hex,
                    insn.getMnemonic(), insn.getOpStr());
        }
        System.out.println("// bytes covered: " + filled + " of " + code.length);
    }
}
