//! The logged-in identity and the device profile that the gateway's header block carries.
//!
//! Field set follows `runner/src/runner/session/Session.java` (uid, token, unid, account,
//! device) plus the two fields the official client needs and the runner never added:
//!
//! - `sid`: the semester id. `api/v41/running/getPersonalSemesterInfo` and
//!   `api/v70230/runnings/records` are useless without it; the runner sends `sid: 0` and
//!   gets the all-semester view. It arrives as `semesterInfoModel.sid` of `api/v77/home/page`
//!   (the `HOME_PAGE` row; `campus_home_sid` in `ffi.rs`).
//! - `server`: the per-account gateway host when login answers one. `None` means the default
//!   [`DEFAULT_BASE_URL`].
//!
//! The device block is kept with the session because the server binds a token to the identity
//! that asked for it: a changed `deviceName`/`DeviceId` mid-session shows up as
//! `error 10121 此账号已在其他设备登录`. Field names and the reference values are
//! `runner/src/runner/device/DeviceProfile.java:58-70`.

use serde::{Deserialize, Serialize};
use std::fs;
use std::io;
use std::path::Path;

/// Gateway the app talks to (`runner/src/runner/api/Endpoints.java:11`).
pub const DEFAULT_BASE_URL: &str = "https://run.gxapp.iydsj.com/";

/// The nine device fields the header block sends, in `NativeNetworkCommonHeaders.build()` order.
///
/// `deviceId` is the one field that must not change between calls: the business dex generates
/// it once (`CacheDataUtils.OooO0o0()`) and reuses it, and the server treats a new value as a
/// new device.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceProfile {
    pub device_name: String,
    pub os_version: String,
    pub app_version: String,
    pub device_id: String,
    pub cpu_model: String,
    pub logic_pixel: String,
    pub physic_pixel: String,
    pub app_install_time: String,
    pub app_update_time: String,
}

impl DeviceProfile {
    /// The reference device of `DeviceProfile.java:64-73`: `M2012K11AC` on Android 14, app
    /// 7.3.93, installed 30 days ago and updated 3 days ago. `deviceId` is the caller's, because
    /// it has to survive across runs.
    pub fn reference(device_id: &str, now_ms: i64) -> Self {
        const DAY_MS: i64 = 86_400_000;
        Self {
            device_name: "Xiaomi M2012K11AC".to_string(),
            os_version: "14".to_string(),
            app_version: "7.3.93".to_string(),
            device_id: device_id.to_string(),
            cpu_model: "arm64-v8a".to_string(),
            logic_pixel: "393x873".to_string(),
            physic_pixel: "1080x2400".to_string(),
            app_install_time: (now_ms - DAY_MS * 30).to_string(),
            app_update_time: (now_ms - DAY_MS * 3).to_string(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Session {
    /// `uid` of the login answer. The official "not logged in" value is `-1`, which the header
    /// block sends verbatim and which empties `tokenSign`.
    pub uid: i32,
    pub token: String,
    /// School id, the `unid` query parameter of `api/v61101/campus/zonelist`.
    pub unid: i32,
    /// Semester id of the current term; `0` means "all semesters" to the records endpoint.
    ///
    /// `runner/state/session.json` carries no `sid` (the runner passes its own on the command
    /// line and sends `0` by default), so a missing member reads as `0` rather than making the
    /// whole document unreadable.
    #[serde(default)]
    pub sid: i32,
    #[serde(default)]
    pub account: String,
    /// Gateway host override, when login answers one.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub server: Option<String>,
    pub device: DeviceProfile,
}

impl Session {
    /// A logged-out session: uid `-1`, empty token, the reference device.
    ///
    /// `NativeNetworkCommonHeaders.build()` branches on exactly this state (`token.length() <= 0
    /// || uid < 0`) and sends `token: ""`, `uid: "-1"`, `tokenSign: ""`.
    pub fn anonymous(device: DeviceProfile) -> Self {
        Self {
            uid: -1,
            token: String::new(),
            unid: 0,
            sid: 0,
            account: String::new(),
            server: None,
            device,
        }
    }

    /// `token` is present and the uid is not the logged-out sentinel.
    pub fn is_logged_in(&self) -> bool {
        !self.token.is_empty() && self.uid >= 0
    }

    /// Gateway base URL with a guaranteed trailing slash.
    pub fn base_url(&self) -> String {
        let raw = self.server.as_deref().unwrap_or(DEFAULT_BASE_URL);
        if raw.ends_with('/') {
            raw.to_string()
        } else {
            format!("{raw}/")
        }
    }

    pub fn to_json(&self) -> Result<String, SessionError> {
        serde_json::to_string(self).map_err(SessionError::Json)
    }

    pub fn from_json(text: &str) -> Result<Self, SessionError> {
        serde_json::from_str(text).map_err(SessionError::Json)
    }

    pub fn save(&self, path: &Path) -> Result<(), SessionError> {
        let text = self.to_json()?;
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent).map_err(SessionError::Io)?;
            }
        }
        fs::write(path, text).map_err(SessionError::Io)
    }

    pub fn load(path: &Path) -> Result<Self, SessionError> {
        let text = fs::read_to_string(path).map_err(SessionError::Io)?;
        Self::from_json(&text)
    }

    /// The session a `error == 10000` login answer describes.
    ///
    /// `data_json` is the answer's `data` member. The server has sent the token as `token`,
    /// `accessToken` and `access_token` at different times, and the uid as `uid`, `userId` and
    /// `id`; the fallbacks are the runner's, which is the oracle this has to agree with
    /// (`runner/src/runner/cmd/LoginCommand.java:184-203`). `sid` stays 0: the semester id is
    /// not in the login answer, it is `semesterInfoModel.sid` of `api/v77/home/page`.
    pub fn from_login_data(
        data_json: &str,
        account: &str,
        device: DeviceProfile,
    ) -> Result<Self, SessionError> {
        let data: serde_json::Value =
            serde_json::from_str(data_json).map_err(SessionError::Json)?;
        let token = ["token", "accessToken", "access_token"]
            .iter()
            .filter_map(|key| data.get(*key).and_then(serde_json::Value::as_str))
            .find(|text| !text.is_empty())
            .ok_or(SessionError::Missing("token"))?;
        let uid = ["uid", "userId", "id"]
            .iter()
            .filter_map(|key| data.get(*key).and_then(serde_json::Value::as_i64))
            .find(|uid| *uid != 0)
            .ok_or(SessionError::Missing("uid"))?;
        // A missing `unid` is not a failure: the runner treats 0 as "no campus" too.
        let unid = ["unid", "schoolId"]
            .iter()
            .filter_map(|key| data.get(*key).and_then(serde_json::Value::as_i64))
            .find(|unid| *unid != 0)
            .unwrap_or(0);
        Ok(Self {
            uid: uid as i32,
            token: token.to_string(),
            unid: unid as i32,
            sid: 0,
            account: account.to_string(),
            server: None,
            device,
        })
    }
}

#[derive(Debug)]
pub enum SessionError {
    Io(io::Error),
    Json(serde_json::Error),
    /// The login answer carried no usable member under the given name (`"token"`, `"uid"`).
    Missing(&'static str),
}

impl std::fmt::Display for SessionError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            SessionError::Io(error) => write!(f, "session io: {error}"),
            SessionError::Json(error) => write!(f, "session json: {error}"),
            SessionError::Missing(field) => {
                write!(f, "login answer carries no {field}")
            }
        }
    }
}

impl std::error::Error for SessionError {}

#[cfg(test)]
mod tests {
    use super::*;

    fn device() -> DeviceProfile {
        DeviceProfile::reference("0123456789abcdef0123456789abcdef", 1_793_000_000_000)
    }

    #[test]
    fn reference_device_matches_the_runner_profile() {
        let d = DeviceProfile::reference("abc", 1_790_000_000_000);
        assert_eq!(d.device_name, "Xiaomi M2012K11AC");
        assert_eq!(d.os_version, "14");
        assert_eq!(d.app_version, "7.3.93");
        assert_eq!(d.cpu_model, "arm64-v8a");
        assert_eq!(d.logic_pixel, "393x873");
        assert_eq!(d.physic_pixel, "1080x2400");
        assert_eq!(d.device_id, "abc");
        // 30 days and 3 days before the supplied clock.
        assert_eq!(
            d.app_install_time,
            (1_790_000_000_000i64 - 86_400_000 * 30).to_string()
        );
        assert_eq!(
            d.app_update_time,
            (1_790_000_000_000i64 - 86_400_000 * 3).to_string()
        );
    }

    #[test]
    fn anonymous_session_is_the_logged_out_state() {
        let session = Session::anonymous(device());
        assert_eq!(session.uid, -1);
        assert!(session.token.is_empty());
        assert!(!session.is_logged_in());
    }

    #[test]
    fn json_round_trip_keeps_every_field() {
        let session = Session {
            uid: 12345,
            token: "t0ken".to_string(),
            unid: 9617,
            sid: 9617,
            account: "13800000000".to_string(),
            server: Some("https://run.example.test".to_string()),
            device: device(),
        };
        let text = session.to_json().expect("serialises");
        assert!(text.contains("\"deviceName\":\"Xiaomi M2012K11AC\""));
        assert!(text.contains("\"sid\":9617"));
        assert_eq!(Session::from_json(&text).expect("parses"), session);
    }

    #[test]
    fn server_is_omitted_when_absent_and_accepted_when_present() {
        let mut session = Session::anonymous(device());
        session.account = String::new();
        assert!(!session.to_json().unwrap().contains("server"));
        session.server = Some("https://run.example.test".to_string());
        assert!(session
            .to_json()
            .unwrap()
            .contains("\"server\":\"https://run.example.test\""));
    }

    #[test]
    fn base_url_always_ends_in_a_slash() {
        let mut session = Session::anonymous(device());
        assert_eq!(session.base_url(), DEFAULT_BASE_URL);
        session.server = Some("https://run.example.test".to_string());
        assert_eq!(session.base_url(), "https://run.example.test/");
    }

    #[test]
    fn a_runner_session_without_sid_reads_as_all_semesters() {
        // The runner's own session file has uid / token / unid / account / device and no sid.
        let text = concat!(
            r#"{"uid":14689001,"token":"t0ken","unid":18402,"account":"13900000000","#,
            r#""device":{"deviceName":"Xiaomi M2012K11AC","osVersion":"14","#,
            r#""appVersion":"7.3.93","deviceId":"5f7061ef","cpuModel":"arm64-v8a","#,
            r#""logicPixel":"393x873","physicPixel":"1080x2400","#,
            r#""appInstallTime":"1792737588888","appUpdateTime":"1795070388888"}}"#
        );
        let session = Session::from_json(text).expect("parses without sid");
        assert_eq!(session.sid, 0);
        assert_eq!(session.uid, 14689001);
        assert_eq!(session.device.physic_pixel, "1080x2400");
    }

    #[test]
    fn missing_device_is_an_error_not_a_default() {
        // A session with no device block would send empty headers; refuse it instead.
        let text = r#"{"uid":1,"token":"t","unid":0,"sid":0}"#;
        assert!(matches!(
            Session::from_json(text),
            Err(SessionError::Json(_))
        ));
    }

    #[test]
    fn save_and_load_round_trip_on_disk() {
        let dir = std::env::temp_dir().join("campusrun-session-test");
        let path = dir.join("session.json");
        let session = Session {
            uid: 7,
            token: "abc".to_string(),
            unid: 1,
            sid: 2,
            account: "a".to_string(),
            server: None,
            device: device(),
        };
        session.save(&path).expect("saves");
        assert_eq!(Session::load(&path).expect("loads"), session);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn login_data_is_read_with_the_runners_fallbacks() {
        let data = r#"{"token":"6a1c","uid":14689001,"unid":18402}"#;
        let session = Session::from_login_data(data, "13900000000", device()).expect("parses");
        assert_eq!(session.uid, 14689001);
        assert_eq!(session.token, "6a1c");
        assert_eq!(session.unid, 18402);
        assert_eq!(session.account, "13900000000");
        assert_eq!(session.sid, 0);

        // The camelCase and snake_case spellings the server has used.
        let alt = r#"{"accessToken":"t","userId":7}"#;
        let session = Session::from_login_data(alt, "a", device()).expect("parses");
        assert_eq!((session.uid, session.token.as_str()), (7, "t"));
        let snake = r#"{"access_token":"t","id":8,"schoolId":9}"#;
        let session = Session::from_login_data(snake, "a", device()).expect("parses");
        assert_eq!((session.uid, session.unid), (8, 9));
    }

    #[test]
    fn login_data_without_a_token_or_uid_is_an_error() {
        assert!(matches!(
            Session::from_login_data(r#"{"uid":1}"#, "a", device()),
            Err(SessionError::Missing("token"))
        ));
        assert!(matches!(
            Session::from_login_data(r#"{"token":"t","uid":0}"#, "a", device()),
            Err(SessionError::Missing("uid"))
        ));
        // An unid is optional: 0 means "no campus" on the runner side too.
        let no_unid = Session::from_login_data(r#"{"token":"t","uid":3}"#, "a", device());
        assert_eq!(no_unid.expect("parses").unid, 0);
    }
}
