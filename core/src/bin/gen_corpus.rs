//! Regenerates `core/fixtures/run_report_corpus.json`, the three-way parity fixture.
//!
//! ```text
//! cargo run --manifest-path core/Cargo.toml --bin gen_corpus
//! ```
//!
//! The corpus only changes when the packet format legitimately changes. When it does, all three
//! implementations have to be updated together: the Rust test `report::corpus::tests` fails first,
//! then the Kotlin `RunReportCorpusParityTest` (JVM against the core DLL) and the runner's
//! `RunnerSelfTest` (JNA against the same DLL) fail until they match the new file.

use std::path::PathBuf;

fn main() {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("fixtures")
        .join("run_report_corpus.json");
    let text = campusrun_core::corpus::corpus_json();
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent).expect("create the fixtures directory");
    }
    std::fs::write(&path, &text).expect("write the corpus");
    println!(
        "wrote {} ({} bytes, {} cases)",
        path.display(),
        text.len(),
        campusrun_core::corpus::cases().len()
    );
}
