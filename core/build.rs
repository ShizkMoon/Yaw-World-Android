//! Stamps `CORE_VERSION` = `<package version>+<12 hex of the core source hash>`.
//!
//! Why the source hash: the three `libcampusrun_core.so` files are checked into
//! `client/app/src/main/jniLibs/` and no Gradle task ever compiles them, so the crate version
//! alone cannot tell an APK built today from one built five source edits ago. `jniLibs/SHA256SUMS`
//! pins the bytes; this string pins the source those bytes came from, and `NativeCore` reads both
//! back at runtime (`expectedCoreVersion` / `assertCoreVersion`).

use sha2::{Digest, Sha256};
use std::fmt::Write as _;
use std::path::{Path, PathBuf};

fn main() {
    let root = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").expect("CARGO_MANIFEST_DIR"));
    let src = root.join("src");

    let mut files = Vec::new();
    collect_rust_sources(&src, &src, &mut files);
    files.sort();

    let mut hasher = Sha256::new();
    for rel in &files {
        let bytes = std::fs::read(src.join(rel))
            .unwrap_or_else(|e| panic!("build.rs: cannot read {}: {e}", rel));
        // Path, separator, length, bytes: a rename or a byte swap changes the digest, so two
        // different trees cannot hash to the same value by reordering files.
        hasher.update(rel.as_bytes());
        hasher.update([0u8]);
        hasher.update((bytes.len() as u64).to_le_bytes());
        hasher.update(&bytes);
    }

    let mut hex = String::with_capacity(64);
    for byte in hasher.finalize() {
        write!(hex, "{byte:02x}").expect("write to String");
    }

    let version = std::env::var("CARGO_PKG_VERSION").expect("CARGO_PKG_VERSION");
    println!("cargo:rustc-env=CORE_VERSION={version}+{}", &hex[..12]);

    // A directory path here means "watch this whole subtree", which is what keeps the version
    // string from silently describing the previous source set after an edit under src/.
    println!("cargo:rerun-if-changed=src");
    println!("cargo:rerun-if-changed=build.rs");
    println!("cargo:rerun-if-env-changed=CARGO_PKG_VERSION");
}

/// Push every `*.rs` under `dir` as a `/`-separated path relative to `root`, sorted by the caller.
fn collect_rust_sources(root: &Path, dir: &Path, out: &mut Vec<String>) {
    let entries = std::fs::read_dir(dir)
        .unwrap_or_else(|e| panic!("build.rs: cannot read_dir {}: {e}", dir.display()));
    for entry in entries {
        let entry = entry.expect("build.rs: unreadable dir entry");
        let path = entry.path();
        if entry
            .file_type()
            .expect("build.rs: unreadable file type")
            .is_dir()
        {
            collect_rust_sources(root, &path, out);
        } else if path.extension().is_some_and(|ext| ext == "rs") {
            let rel = path
                .strip_prefix(root)
                .expect("build.rs: source outside src/")
                .to_string_lossy()
                .replace('\\', "/");
            out.push(rel);
        }
    }
}
