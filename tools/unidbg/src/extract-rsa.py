"""Extract the RSA public key embedded in libnetseckit at offset 0x171990."""


def main() -> None:
    try:
        with open("analysis/libs/lib/arm64-v8a/libnetseckit-4.2.4.so", "rb") as f:
            f.seek(0x171990)
            data = f.read(256)
    except FileNotFoundError:
        print("libnetseckit-4.2.4.so not found")
        return

    print("hex:", data[:64].hex())
    if data[0] == 0x30:
        print("DER SEQUENCE detected, len byte=", hex(data[1]))
        print("Full DER (first 160):", data[:160].hex())
    else:
        print("raw modulus?")
        print("128 bytes:", data[:128].hex())
        be_int = int.from_bytes(data[:128], "big")
        le_int = int.from_bytes(data[:128], "little")
        print(f"BE int bits: {be_int.bit_length()}")
        print(f"LE int bits: {le_int.bit_length()}")


if __name__ == "__main__":
    main()
