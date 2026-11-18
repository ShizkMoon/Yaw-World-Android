// Quick test of encrypt_envelope output format
fn main() {
    let result = campusrun_core::crypto::encrypt_envelope("{"test":1}", "0");
    println!("{}", serde_json::to_string_pretty(&result).unwrap());
}
