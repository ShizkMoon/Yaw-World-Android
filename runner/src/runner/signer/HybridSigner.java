package runner.signer;

import java.util.ArrayList;
import java.util.List;

/**
 * Hybrid signer: Rust core for both directions, the official library only for the
 * response key derivation.
 *
 * Requests go out as Rust-built {d,h,k,p,t} envelopes. Responses are {r,s,v} and carry
 * no key material: the server derives an AES-128 key (all-zero CBC IV) from the four
 * keyData strings of the request wrapper it received, and libnetseckit recomputes the
 * same key with routine 0x3b4b8. That routine is a table-driven transform over the four
 * strings, so it is called through the emulator instead of being reimplemented; the AES
 * decrypt itself runs in the Rust core (campus_decrypt_with_key).
 *
 * Two envelopes leave per request (headerSign and body), each with its own keyData, and
 * the server keys the response off the headerSign one. The wrappers of the current
 * request are queued on encrypt and tried on decrypt, headerSign first.
 *
 * Which wrapper field maps onto which derivation argument is not documented, so the
 * first response of a process tries the 24 orderings and keeps the one that opens the
 * payload. Fallback: the full official decrypt path.
 */
public final class HybridSigner implements SignerBackend {

    private final RustSigner rust = new RustSigner();
    private final UnidbgSigner unidbg = new UnidbgSigner();

    /** Wrappers encrypted since the last decrypt, oldest first (headerSign, then body). */
    private final List<String> pendingWrappers = new ArrayList<>();

    /** Argument order that produced a readable plaintext; null until the first hit. */
    private volatile int[] keyOrder;

    @Override
    public String encrypt(String plain) {
        String envelope = rust.encrypt(plain);
        String wrapper = rust.lastWrapper();
        if (wrapper != null) {
            synchronized (pendingWrappers) {
                pendingWrappers.add(wrapper);
                while (pendingWrappers.size() > 4) {
                    pendingWrappers.remove(0);
                }
            }
        }
        return envelope;
    }

    @Override
    public String decrypt(String cipherText) {
        List<String> candidates;
        synchronized (pendingWrappers) {
            candidates = new ArrayList<>(pendingWrappers);
            pendingWrappers.clear();
        }
        for (String wrapper : candidates) {
            String plain = openWithDerivedKey(cipherText, wrapper);
            if (plain != null) {
                return plain;
            }
        }
        return unidbg.decrypt(cipherText);
    }

    @Override
    public String salt() {
        return rust.salt();
    }

    /**
     * Opens the envelope with the key derived from one request wrapper. Null when the
     * wrapper carries no keyData, the derivation fails, or every field ordering misses.
     */
    private String openWithDerivedKey(String cipherText, String wrapper) {
        String[] keyData = {
                RustSigner.stringMember(wrapper, "keyDataOne"),
                RustSigner.stringMember(wrapper, "keyDataTwo"),
                RustSigner.stringMember(wrapper, "keyDataThree"),
                RustSigner.stringMember(wrapper, "keyDataFour"),
        };
        for (String value : keyData) {
            if (value == null || value.isEmpty()) {
                return null;
            }
        }

        int[] known = keyOrder;
        if (known != null) {
            String plain = tryOrder(cipherText, keyData, known);
            if (plain != null) {
                return plain;
            }
            keyOrder = null;
        }
        for (int[] order : permutations()) {
            String plain = tryOrder(cipherText, keyData, order);
            if (plain != null) {
                keyOrder = order;
                System.err.println("[hybrid] response key from keyData order "
                        + orderLabel(keyData, order));
                return plain;
            }
        }
        return null;
    }

    private String tryOrder(String cipherText, String[] keyData, int[] order) {
        String key = unidbg.responseKey(keyData[order[0]], keyData[order[1]],
                keyData[order[2]], keyData[order[3]]);
        return key == null ? null : rust.decryptWithKey(cipherText, key);
    }

    private static String orderLabel(String[] keyData, int[] order) {
        return "[" + keyData[order[0]] + "," + keyData[order[1]] + ","
                + keyData[order[2]] + "," + keyData[order[3]] + "]";
    }

    /** The 24 orderings of four indices, in lexicographic order. */
    private static List<int[]> permutations() {
        List<int[]> out = new ArrayList<>(24);
        int[] current = new int[4];
        boolean[] used = new boolean[4];
        build(0, current, used, out);
        return out;
    }

    private static void build(int depth, int[] current, boolean[] used, List<int[]> out) {
        if (depth == 4) {
            out.add(current.clone());
            return;
        }
        for (int i = 0; i < 4; i++) {
            if (used[i]) {
                continue;
            }
            used[i] = true;
            current[depth] = i;
            build(depth + 1, current, used, out);
            used[i] = false;
        }
    }
}
