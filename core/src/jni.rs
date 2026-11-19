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

    /// The core hands the wrapper over as JSON text. Splice it in as an object
    /// so Kotlin reads `wrapper.keyDataOne` directly instead of a quoted string
    /// that needs a second parse; quote it only if it is not valid JSON.
    fn json_member(text: &str) -> String {
        match serde_json::from_str::<serde_json::Value>(text) {
            Ok(v) if v.is_object() => v.to_string(),
            _ => serde_json::to_string(text).unwrap_or_else(|_| "null".into()),
        }
    }

    /// Encrypt body -> {"wrapper":..,"envelope":..} JSON. The wrapper
    /// carries the keyData strings the server reuses to key its response, so
    /// the caller keeps it for the matching decryptEnvelopeWithKey call.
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
        let (_key, wrapper, env_obj) = crate::crypto::encrypt_envelope_debug(&body_str, &channel_str);
        let json = format!(
            "{{\"wrapper\":{},\"envelope\":{}}}",
            json_member(&wrapper),
            crate::envelope::to_json(&env_obj)
        );
        jstr(&mut env, &json)
    }

    /// Decrypt a {r,s,v} response with the request wrapper's keyData.
    /// `requestJson` is {"response":<rsv envelope>,"wrapper":<encrypt wrapper>}.
    /// Returns {"ok":..,"plaintext":..} or a structured failure.
    /// Java signature: String decryptEnvelopeWithKey(String requestJson)
    #[no_mangle]
    pub extern "C" fn Java_com_campusrun_client_data_api_NativeCore_decryptEnvelopeWithKey(
        mut env: JNIEnv,
        _class: JClass,
        request: JString,
    ) -> jstring {
        let input = input_str(&mut env, &request);
        let out = crate::ffi::decrypt_with_wrapper_json(&input);
        jstr(&mut env, &out)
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

    /// Generate a run track for a fence and its mandatory checkpoints.
    /// `inputJson` is {"distanceMeters":8000,"durationSeconds":3360,"startMillis":..,
    /// "checkpoints":[[lat,lng],..],"polygon":[[lat,lng],..],"pathWaypoints":[[lat,lng],..]},
    /// all GCJ-02. Returns {"samples":[{"lat","lng","alt","acc","speed","sats","type","t"}]},
    /// or {"error":..} when the plan cannot produce a track.
    /// Java signature: String genRunTrack(String inputJson)
    #[no_mangle]
    pub extern "C" fn Java_com_campusrun_client_data_api_NativeCore_genRunTrack(
        mut env: JNIEnv,
        _class: JClass,
        input: JString,
    ) -> jstring {
        let input_json = input_str(&mut env, &input);
        jstr(&mut env, &crate::track::generate_json(&input_json))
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