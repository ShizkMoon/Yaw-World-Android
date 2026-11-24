//! The `data` member of an answered gateway call, read as a *shape* rather than as a model.
//!
//! `core/src/api/call.rs` already decides whether an answer is a success, a refusal or a transport
//! failure, and hands the `data` member back as compact JSON text ([`crate::api::ApiResult`]). What
//! it does not do is say what that member *is*: a record list, one record, a page object whose rows
//! live under `list` or `records`, a bare integer, a string. Every caller then re-derived that for
//! itself, and the re-derivations disagreed — the runner's `ListRecordsCommand` accepted
//! `data.list` and `data.records`, the Kotlin `RemoteRunRepository` accepted only a bare array, and
//! `ApiEnvelopes` re-derived the whole success/refusal split a second time with a *different* set of
//! success codes (`{0, 10000}` against core's `10000`).
//!
//! This module is that one answer, in one place:
//!
//! - [`Container`] names what a `data` member is, and [`Container::rows`] is the only code that
//!   knows a page object keeps its rows under `list` or `records`.
//! - [`decode`] applies the shape an endpoint's contract says it has ([`Shape`]) and reports a
//!   mismatch as an error that names the endpoint and the shape actually found, never as an empty
//!   list. An empty answer and an unreadable answer are different facts and must not collapse.
//!
//! **What is deliberately not here: the entity fields.** `UserInfo` has 57 of them, `RunHistoryDetailBean`
//! 71, and the client reads six of those per entity to fill a screen. A Rust struct mirroring all of
//! them would be the same maintenance problem this module exists to remove — two field lists that
//! must be edited together, with a compiler that cannot see the other side. The field set stays in
//! the Kotlin entity classes, which are the view models the screens already use; what moves here is
//! the part that has an answer independent of the fields: is this member an object or an array, and
//! where are the rows.
//!
//! The one field-level read that *does* belong here is [`session_of_login`], because it is a
//! contract the server has renamed under us (`token`/`accessToken`/`access_token`,
//! `uid`/`userId`/`id`) and it already exists twice, in `core/src/session.rs` and in the runner's
//! `Session.fromLoginData`.

use serde_json::Value;

/// What a `data` member is, as far as a caller can act on it.
#[derive(Debug, Clone, PartialEq)]
pub enum Container {
    /// `data` was absent or `null`: the endpoint answered, and said nothing with it. Distinct from
    /// an empty array, which is an answer ("there are no rows").
    Absent,
    /// A JSON object. `rows` is the array under `list` or `records` when there is one, which is how
    /// both paged endpoints (`records`, `zonelist`) carry their rows.
    Object {
        rows: Option<Vec<Value>>,
    },
    /// A JSON array: the rows themselves.
    Array(Vec<Value>),
    /// A scalar — `gmttime` answers a number, `geevalidate` an empty string.
    Scalar(Value),
}

impl Container {
    /// Name the shape the way an error message should say it.
    pub fn kind(&self) -> &'static str {
        match self {
            Container::Absent => "absent",
            Container::Object { .. } => "object",
            Container::Array(_) => "array",
            Container::Scalar(_) => "scalar",
        }
    }

    /// The rows this member carries, wherever they live. `None` when it carries no row list at
    /// all — an object with neither `list` nor `records`, or a scalar. An empty vector is a real
    /// answer and is not the same as `None`.
    pub fn rows(&self) -> Option<&[Value]> {
        match self {
            Container::Array(rows) => Some(rows),
            Container::Object { rows } => rows.as_deref(),
            Container::Absent | Container::Scalar(_) => None,
        }
    }

    /// The rows, taking "the member is absent" as "no rows" — the reading a *list* endpoint wants,
    /// where an absent `data` and an empty `data` are both "nothing to show".
    pub fn rows_or_empty(&self) -> &[Value] {
        self.rows().unwrap_or(&[])
    }
}

/// Read a `data` member (the compact JSON text [`crate::api::ApiResult::data_json`] holds) as a
/// [`Container`].
///
/// A text that is not JSON is `None`: `ApiResult` only ever stores text it parsed, so a failure
/// here means the caller built the text itself, and inventing a shape for it would hide that.
pub fn container_of(data_json: Option<&str>) -> Option<Container> {
    let text = data_json?;
    let value: Value = serde_json::from_str(text).ok()?;
    Some(container_of_value(&value))
}

/// [`container_of`] on an already-parsed value.
pub fn container_of_value(value: &Value) -> Container {
    match value {
        Value::Null => Container::Absent,
        Value::Array(rows) => Container::Array(rows.clone()),
        Value::Object(map) => {
            // `list` before `records`: the runner tries them in this order
            // (`runner/src/runner/cmd/ListRecordsCommand.java:59-68`), and a document carrying both
            // is answered the same way by both.
            let rows = ["list", "records"]
                .iter()
                .find_map(|key| map.get(*key).and_then(Value::as_array))
                .cloned();
            Container::Object { rows }
        }
        scalar => Container::Scalar(scalar.clone()),
    }
}

/// The shape an endpoint's `data` member is contracted to have.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Shape {
    /// One object (`user/info`, `recordDetail`, `student/get/class`, `homePage`).
    Object,
    /// A list of objects, either bare or under `list`/`records` (`records`, `zonelist`).
    Rows,
    /// Any shape: the caller reads the member itself (`gmttime`'s number, `geevalidate`'s string,
    /// `save/record`'s `{rrid}`, `obsTicket`'s ticket object).
    Any,
}

/// A `data` member that does not have the shape its endpoint contracts for.
#[derive(Debug, Clone, PartialEq)]
pub struct ShapeError {
    pub endpoint: String,
    pub expected: Shape,
    /// [`Container::kind`] of what was actually there.
    pub actual: &'static str,
}

impl std::fmt::Display for ShapeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let expected = match self.expected {
            Shape::Object => "an object",
            Shape::Rows => "an array of rows",
            Shape::Any => "anything",
        };
        write!(
            f,
            "{} answered `data` as {}, the contract says {}",
            self.endpoint, self.actual, expected
        )
    }
}

impl std::error::Error for ShapeError {}

/// Apply an endpoint's contracted [`Shape`] to its `data` member.
///
/// `Ok` hands back the [`Container`] unchanged, so a caller that needs the member itself (not just
/// its rows) still has it. `Err` is a contract mismatch, reported with both sides named: an empty
/// answer is `Ok(Container::Array(vec![]))` and a wrong-shaped one is `Err`, which is the
/// distinction `EntityCodec` in the client exists to preserve.
pub fn decode(endpoint: &str, shape: Shape, data_json: Option<&str>) -> Result<Container, ShapeError> {
    let container = container_of(data_json).unwrap_or(Container::Absent);
    let matches = match shape {
        Shape::Any => true,
        Shape::Object => matches!(container, Container::Object { .. }),
        // A list endpoint accepts a bare array and a page object with rows; an object without a
        // row list is a mismatch, because "the page object lost its `list` key" is a contract
        // change, not an empty page.
        Shape::Rows => container.rows().is_some(),
    };
    if matches {
        Ok(container)
    } else {
        Err(ShapeError {
            endpoint: endpoint.to_string(),
            expected: shape,
            actual: container.kind(),
        })
    }
}

/// The session a successful login answer describes, as the five fields the header block signs with.
///
/// This is `Session::from_login_data` (`core/src/session.rs`) restated over a parsed `data` member,
/// for callers that already hold one. The fallback names are the server's own renames, not a guess:
/// `token` / `accessToken` / `access_token` and `uid` / `userId` / `id`
/// (`runner/src/runner/cmd/LoginCommand.java:184-203`). A missing `unid` is not a failure — 0 means
/// "no campus" to the runner too.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LoginFields {
    pub uid: i32,
    pub token: String,
    pub unid: i32,
}

/// [`LoginFields`] out of a login answer's `data` member, or why it is not there.
pub fn session_of_login(data_json: Option<&str>) -> Result<LoginFields, String> {
    let text = data_json.ok_or_else(|| "login answer carries no data".to_string())?;
    let data: Value = serde_json::from_str(text).map_err(|error| format!("login data: {error}"))?;
    let token = ["token", "accessToken", "access_token"]
        .iter()
        .filter_map(|key| data.get(*key).and_then(Value::as_str))
        .find(|text| !text.is_empty())
        .ok_or_else(|| "login answer carries no token".to_string())?;
    let uid = ["uid", "userId", "id"]
        .iter()
        .filter_map(|key| data.get(*key).and_then(Value::as_i64))
        .find(|uid| *uid != 0)
        .ok_or_else(|| "login answer carries no uid".to_string())?;
    let unid = ["unid", "schoolId"]
        .iter()
        .filter_map(|key| data.get(*key).and_then(Value::as_i64))
        .find(|unid| *unid != 0)
        .unwrap_or(0);
    Ok(LoginFields {
        uid: uid as i32,
        token: token.to_string(),
        unid: unid as i32,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn a_bare_array_is_rows() {
        let container = container_of(Some(r#"[{"rrid":1},{"rrid":2}]"#)).expect("parses");
        assert_eq!(container.kind(), "array");
        assert_eq!(container.rows().map(<[Value]>::len), Some(2));
    }

    #[test]
    fn a_page_object_keeps_its_rows_under_list_or_records() {
        let list = container_of(Some(r#"{"list":[{"a":1}],"total":1}"#)).expect("parses");
        assert_eq!(list.rows().map(<[Value]>::len), Some(1));
        let records = container_of(Some(r#"{"records":[{"a":1},{"a":2}]}"#)).expect("parses");
        assert_eq!(records.rows().map(<[Value]>::len), Some(2));
        // `list` wins when both are present, matching the runner's own order.
        let both = container_of(Some(r#"{"list":[1],"records":[1,2,3]}"#)).expect("parses");
        assert_eq!(both.rows().map(<[Value]>::len), Some(1));
    }

    #[test]
    fn an_object_without_a_row_list_carries_no_rows() {
        let container = container_of(Some(r#"{"rrid":1368712352}"#)).expect("parses");
        assert_eq!(container.kind(), "object");
        assert!(container.rows().is_none());
        assert!(container.rows_or_empty().is_empty());
    }

    #[test]
    fn absent_and_empty_are_different_facts() {
        assert_eq!(container_of(Some("null")), Some(Container::Absent));
        assert_eq!(container_of(None), None);
        let empty = container_of(Some("[]")).expect("parses");
        assert_eq!(empty.kind(), "array");
        assert_eq!(empty.rows().map(<[Value]>::len), Some(0));
        // Both read as "no rows" for a list endpoint, which is why `rows_or_empty` exists.
        assert!(Container::Absent.rows_or_empty().is_empty());
        assert!(empty.rows_or_empty().is_empty());
    }

    #[test]
    fn a_scalar_is_neither_object_nor_rows() {
        let number = container_of(Some("1793310952348")).expect("parses");
        assert_eq!(number.kind(), "scalar");
        assert!(number.rows().is_none());
        let text = container_of(Some(r#""""#)).expect("parses");
        assert_eq!(text, Container::Scalar(json!("")));
    }

    #[test]
    fn text_that_is_not_json_has_no_shape_at_all() {
        // `ApiResult` only stores text it parsed; a caller that built its own bad text gets `None`
        // rather than an invented shape.
        assert_eq!(container_of(Some("not json")), None);
        assert_eq!(container_of(Some("{")), None);
    }

    #[test]
    fn a_list_endpoint_accepts_both_container_shapes() {
        let bare = decode("records", Shape::Rows, Some(r#"[{"rrid":1}]"#)).expect("rows");
        assert_eq!(bare.rows().map(<[Value]>::len), Some(1));
        let paged = decode("records", Shape::Rows, Some(r#"{"list":[{"rrid":1}]}"#)).expect("rows");
        assert_eq!(paged.rows().map(<[Value]>::len), Some(1));
        // An empty array is a real answer, not a mismatch.
        let empty = decode("records", Shape::Rows, Some("[]")).expect("rows");
        assert!(empty.rows_or_empty().is_empty());
    }

    #[test]
    fn a_list_endpoint_rejects_an_object_without_rows() {
        let error = decode("records", Shape::Rows, Some(r#"{"rrid":1}"#)).unwrap_err();
        assert_eq!(error.endpoint, "records");
        assert_eq!(error.actual, "object");
        assert!(error.to_string().contains("an array of rows"));
    }

    #[test]
    fn a_list_endpoint_rejects_a_scalar_and_a_missing_member() {
        let scalar = decode("records", Shape::Rows, Some("7")).unwrap_err();
        assert_eq!(scalar.actual, "scalar");
        let missing = decode("records", Shape::Rows, None).unwrap_err();
        assert_eq!(missing.actual, "absent");
    }

    #[test]
    fn an_object_endpoint_rejects_an_array() {
        let error = decode("userInfo", Shape::Object, Some("[]")).unwrap_err();
        assert_eq!(error.actual, "array");
        let ok = decode("userInfo", Shape::Object, Some(r#"{"uid":"7"}"#)).expect("object");
        assert_eq!(ok.kind(), "object");
    }

    #[test]
    fn any_accepts_every_shape() {
        for data in [None, Some("null"), Some("[]"), Some("{}"), Some("1793310952348")] {
            assert!(decode("gmttime", Shape::Any, data).is_ok(), "{data:?}");
        }
    }

    #[test]
    fn login_fields_read_the_servers_renames() {
        let fields = session_of_login(Some(r#"{"token":"6a1c","uid":14689001,"unid":18402}"#))
            .expect("parses");
        assert_eq!(
            fields,
            LoginFields {
                uid: 14689001,
                token: "6a1c".to_string(),
                unid: 18402,
            }
        );
        let camel = session_of_login(Some(r#"{"accessToken":"t","userId":7}"#)).expect("parses");
        assert_eq!((camel.uid, camel.token.as_str(), camel.unid), (7, "t", 0));
        let snake =
            session_of_login(Some(r#"{"access_token":"t","id":8,"schoolId":9}"#)).expect("parses");
        assert_eq!((snake.uid, snake.unid), (8, 9));
    }

    #[test]
    fn login_fields_without_a_token_or_uid_are_an_error() {
        assert!(session_of_login(Some(r#"{"uid":1}"#))
            .unwrap_err()
            .contains("token"));
        assert!(session_of_login(Some(r#"{"token":"t","uid":0}"#))
            .unwrap_err()
            .contains("uid"));
        assert!(session_of_login(None).unwrap_err().contains("no data"));
        // An unid is optional: 0 means "no campus" on the runner side too.
        let no_unid = session_of_login(Some(r#"{"token":"t","uid":3}"#)).expect("parses");
        assert_eq!(no_unid.unid, 0);
    }
}
