"""Verify the Rust envelope encrypt output is well-formed."""
import base64
import json
import sys


def main() -> None:
    if len(sys.argv) < 2:
        print("usage: verify-rust-envelope.py <envelope-json>")
        return
    try:
        env = json.loads(sys.argv[1])
        print(f"d_len={len(env['d'])} h={env['h']} k_len={len(env['k'])}")
        print(f"d is valid b64: {len(base64.b64decode(env['d']))} bytes")
        print(f"k is valid b64: {len(base64.b64decode(env['k']))} bytes")
    except (json.JSONDecodeError, KeyError, ValueError) as e:
        print(f"error: {e}")


if __name__ == "__main__":
    main()
