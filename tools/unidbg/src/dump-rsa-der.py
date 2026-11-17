"""Dump the RSA public key DER from libnetseckit and format for Rust."""


def main() -> None:
    try:
        with open("analysis/libs/lib/arm64-v8a/libnetseckit-4.2.4.so", "rb") as f:
            f.seek(0x171990)
            data = f.read(162)
    except FileNotFoundError:
        print("so not found")
        return

    # DER: 30 81 9f = SEQUENCE len 159
    # Total DER = 3 + 159 = 162 bytes
    print(f"DER length: {len(data)}")
    # Format as Rust byte array
    items = ", ".join(f"0x{b:02x}" for b in data)
    print(f"pub const RSA_PUBKEY_DER: &[u8] = &[{items}];")
    print(f"// {len(data)} bytes DER-encoded SubjectPublicKeyInfo")


if __name__ == "__main__":
    main()
