import java.math.BigInteger;
import java.util.Base64;

public class RsaBlock {
    public static void main(String[] a) {
        String s = a[0];
        String modHex = a[1];
        byte[] sb = Base64.getDecoder().decode(s);
        BigInteger n = new BigInteger(modHex, 16);
        BigInteger e = BigInteger.valueOf(65537);
        BigInteger m = new BigInteger(1, sb).modPow(e, n);
        byte[] block = m.toByteArray();
        int off = block.length > 128 ? 1 : 0;
        int len = block.length - off;
        byte[] bl = new byte[len];
        System.arraycopy(block, off, bl, 0, len);
        System.out.println("block len=" + len + " type=0x" + String.format("%02x", bl[1]));
        StringBuilder hex = new StringBuilder();
        for (byte b : bl) hex.append(String.format("%02x", b & 0xff));
        System.out.println("hex: " + hex);
        for (int i = 2; i < bl.length; i++) {
            if (bl[i] == 0) {
                byte[] data = new byte[bl.length - i - 1];
                System.arraycopy(bl, i + 1, data, 0, data.length);
                StringBuilder printable = new StringBuilder();
                for (byte b : data) printable.append(b >= 32 && b < 127 ? (char) b : '.');
                System.out.println("sep at " + i + ", data(" + data.length + ") ascii=[" + printable + "]");
                break;
            }
        }
    }
}
