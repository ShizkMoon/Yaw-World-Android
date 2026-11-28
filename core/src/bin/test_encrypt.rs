use std::io::Read;

fn main() {
    // Read body from stdin or use a default test body
    let mut body = String::new();
    if std::env::args().len() > 1 {
        body = std::env::args().nth(1).unwrap();
    } else {
        std::io::stdin().read_to_string(&mut body).unwrap();
        body = body.trim().to_string();
    }
    if body.is_empty() {
        body = r#"{"rrid":1368305053}"#.to_string();
    }
    let env = campusrun_core::api::crypto::encrypt_envelope(&body, "0");
    println!("{}", campusrun_core::api::envelope::to_json(&env));
}
