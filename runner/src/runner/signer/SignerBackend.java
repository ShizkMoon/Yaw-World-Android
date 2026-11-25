package runner.signer;

/**
 * Everything the runner needs from the whitebox layer.
 *
 * Two implementations are possible in this repo and only one is wired: [UnidbgSigner] runs the
 * official arm64 libraries under unidbg in this process. An Android build would supply a
 * `NativeSigner` over the same three methods (early Phase D design note, removed).
 */
public interface SignerBackend {
    /** `encryptStringToServer(plain, 0)`: the header envelope, and the encrypted request body. */
    String encrypt(String plain);

    /** `decryptStringFromServer(cipher, 0)`, or null when the channel cannot open the payload. */
    String decrypt(String cipherText);

    /** `SportJniUtils.getSecretKey(5)`, the salt the REST path signs with. */
    String salt();
}
