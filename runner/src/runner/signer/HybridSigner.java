package runner.signer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Hybrid signer: Rust core for both directions, the official library only as a fallback.
 *
 * Requests go out as Rust-built {d,h,k,p,t} envelopes. Responses are {r,s,v} and carry
 * no key material: the server derives an AES-128 key (all-zero CBC IV) from the four
 * keyData strings of the request wrapper it received, and libnetseckit recomputes the
 * same key with routine 0x3b4b8. That routine is ported to Rust
 * (crypto::derive_response_key, vectors in tools/kdf-vectors.txt), so the response path
 * no longer needs the emulator: the key comes from the core and the AES decrypt runs in
 * the core as well (campus_decrypt_with_key).
 *
 * Two envelopes leave per request (headerSign and body), each with its own keyData, and
 * the server keys the response off the headerSign one. The wrappers of the current
 * request are queued on encrypt and tried on decrypt, headerSign first.
 *
 * Which wrapper field maps onto which derivation argument is not documented, so a
 * response tries the declared order first and then the other 23; the one that opens the
 * payload is remembered. libnetseckit under unidbg stays as the last resort, and every
 * hit is logged with the derivation source so a run shows which one answered.
 */
public final class HybridSigner implements SignerBackend {

    private final RustSigner rust = new RustSigner();
    private final UnidbgSigner unidbg = new UnidbgSigner();

    /** Wrappers encrypted since the last decrypt, oldest first (headerSign, then body). */
    private final List<String> pendingWrappers = new ArrayList<>();

    /** Argument order that produced a readable plaintext; null until the first hit. */
    private volatile int[] keyOrder;

    /** keyDataOne..Four in the order the wrapper names them. */
    private static final int[] DECLARED_ORDER = {0, 1, 2, 3};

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
     * wrapper carries no keyData or no derivation and field ordering opens the payload.
     */
    private String openWithDerivedKey(String cipherText, String wrapper) {
        // Declared field order first, through the core's own derivation: that is the
        // order the server keys its response off, so the common case is one derivation
        // and one decrypt.
        String plain = rust.decryptWithDerivedKey(cipherText, wrapper);
        if (plain != null) {
            keyOrder = DECLARED_ORDER;
            System.err.println("[hybrid] response key from keyData declared order (rust kdf)");
            return plain;
        }

        String[] keyData = RustSigner.keyDataOf(wrapper);
        if (keyData == null) {
            return null;
        }

        int[] known = keyOrder;
        if (known != null && !Arrays.equals(known, DECLARED_ORDER)) {
            plain = tryOrder(cipherText, keyData, known);
            if (plain != null) {
                return plain;
            }
            keyOrder = null;
        }
        for (int[] order : permutations()) {
            if (Arrays.equals(order, DECLARED_ORDER)) {
                continue;  // tried above, through the core's own derivation
            }
            plain = tryOrder(cipherText, keyData, order);
            if (plain != null) {
                keyOrder = order;
                return plain;
            }
        }
        return null;
    }

    /**
     * Derives the response key for one field ordering and tries to open the envelope
     * with it. The core's derivation answers first; libnetseckit under unidbg only runs
     * when that key does not open the payload.
     */
    private String tryOrder(String cipherText, String[] keyData, int[] order) {
        String one = keyData[order[0]];
        String two = keyData[order[1]];
        String three = keyData[order[2]];
        String four = keyData[order[3]];
        String label = orderLabel(keyData, order);

        String key = rust.responseKey(one, two, three, four);
        String plain = key == null ? null : rust.decryptWithKey(cipherText, key);
        if (plain != null) {
            System.err.println("[hybrid] response key from keyData order " + label + " (rust kdf)");
            return plain;
        }

        key = unidbg.responseKey(one, two, three, four);
        plain = key == null ? null : rust.decryptWithKey(cipherText, key);
        if (plain != null) {
            System.err.println("[hybrid] response key from keyData order " + label
                    + " (unidbg kdf fallback)");
            return plain;
        }
        return null;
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
