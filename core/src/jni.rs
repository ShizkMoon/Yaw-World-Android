//! JNI bridge for Android — exposes the core functions as JNI natives.
//!
//! Kotlin side calls `NativeCore.encryptEnvelope(body, channel)` etc.

#[cfg(feature = "jni-bridge")]
mod bridge {
    use jni::objects::{JClass, JString};
    use jni::sys::jstring;
    use jni::JNIEnv;
    #[allow(dead_code)]
    use std::ffi::CString as _CString;

    fn jstr(env: &mut JNIEnv, s: &str) -> jstring {
        env.new_string(s).unwrap().into_raw()
    }

    fn input_str(env: &mut JNIEnv, s: &JString) -> String {
        env.get_string(s).unwrap().into()
    }

    /// Encrypt body -> {d,h,k,p,t} envelope JSON.
    /// Java signature: String encryptEnvelope(String body, String channel)
    #[no_mangle]
    pub extern "C" fn Java_com_campusrun_client_data_api_NativeCore_encryptEnvelope(
        mut env: JNIEnv,
        _class: JClass,
        body: JString,
        channel: JString,
    ) -> jstring {
        let body_str = input_str(&mut env, &body);
        let channel_str = input_str(&mut env, &channel);
        let env_obj = crate::crypto::encrypt_envelope(&body_str, &channel_str);
        let json = crate::envelope::to_json(&env_obj);
        jstr(&mut env, &json)
    }

    /// MD5 hex digest.
    /// Java signature: String md5Hex(String input)
    #[no_mangle]
    pub extern "C" fn Java_com_campusrun_client_data_api_NativeCore_md5Hex(
        mut env: JNIEnv,
        _class: JClass,
        input: JString,
    ) -> jstring {
        let s = input_str(&mut env, &input);
        jstr(&mut env, &crate::crypto::md5_hex(s.as_bytes()))
    }

    /// SHA-256 hex digest.
    /// Java signature: String sha256Hex(String input)
    #[no_mangle]
    pub extern "C" fn Java_com_campusrun_client_data_api_NativeCore_sha256Hex(
        mut env: JNIEnv,
        _class: JClass,
        input: JString,
    ) -> jstring {
        let s = input_str(&mut env, &input);
        jstr(&mut env, &crate::crypto::sha256_hex(s.as_bytes()))
    }

    /// Decrypt a {r,s,v} response envelope.
    /// Takes the envelope JSON the server sent and returns the campus_decrypt
    /// result object: {"ok":..,"plaintext":..,"config":..,"trace":..}.
    /// Kotlin signature: String decryptEnvelope(String envelopeJson)
    #[no_mangle]
    pub extern "C" fn Java_com_campusrun_client_data_api_NativeCore_decryptEnvelope(
        mut env: JNIEnv,
        _class: JClass,
        envelope: JString,
    ) -> jstring {
        let input = input_str(&mut env, &envelope);
        let out = crate::ffi::decrypt_json(&input);
        jstr(&mut env, &out)
    }

    /// Version string.
    /// Java signature: String version()
    #[no_mangle]
    pub extern "C" fn Java_com_campusrun_client_data_api_NativeCore_version(
        mut env: JNIEnv,
        _class: JClass,
    ) -> jstring {
        jstr(&mut env, "0.1.0")
    }
}