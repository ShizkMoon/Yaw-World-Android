package runner.signer;

/**
 * Hybrid signer: Rust core for encrypt, unidbg for decrypt.
 * The Rust core's encrypt_envelope produces identical {d,h,k,p,t} envelopes
 * to the official libnetseckit-4.2.4.so (verified: 10/10 accepted by server).
 * The {r,s,v} response decrypt still requires the .so — Rust decrypt is
 * not yet implemented (response decrypt needs the engine init path that
 * we haven't fully reverse-engineered).
 */
public final class HybridSigner implements SignerBackend {

    private final RustSigner rust = new RustSigner();
    private final UnidbgSigner unidbg = new UnidbgSigner();

    public HybridSigner() {
        // The netseckit decrypt engine initializes lazily on the first encrypt
        // call (the AES key slot at x29+0x2248 is only written then). A VM that
        // only ever calls decrypt returns null for every response, so warm the
        // channel once here — the ciphertext is discarded.
        unidbg.encrypt("hybrid-decrypt-warmup");
    }

    @Override
    public String encrypt(String plain) {
        return rust.encrypt(plain);
    }

    @Override
    public String decrypt(String cipherText) {
        return unidbg.decrypt(cipherText);
    }

    @Override
    public String salt() {
        return rust.salt();
    }
}
