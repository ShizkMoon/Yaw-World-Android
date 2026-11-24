//! OSM Overpass: the campus basemap query, three mirrors, one 90-second budget each.
//!
//! The query text itself is built in `data::` — no, it is not; it is still in Kotlin
//! (`CampusBasemapBuilder.overpassQuery`), and this module takes it as an argument. Moving the query
//! builder would mean moving the filter rules with it (`CampusBasemapBuilder` decides what is worth
//! drawing and applies the datum transform), and those are shared with the Python generator
//! (`tools/osm/campus-roads.py`) — a bigger move than this batch. What is here is the transport:
//! the form-encoded POST, the mirror order, and the "a reply with no roads is not an answer" rule.
//!
//! ## Why POST and not GET
//!
//! The campus query is a few kilobytes of Overpass QL. A GET would put it in the URL, where the
//! mirror's access log keeps it and some proxies truncate it. Overpass reads `data=` from a form
//! body, which is what the Kotlin client sends and what [`overpass_request`] builds.
//!
//! ## Why three mirrors
//!
//! `overpass-api.de` is the canonical instance but its TLS handshake fails from mainland networks
//! and it rate-limits hard. `overpass.openstreetmap.fr` and `overpass.kumi.systems` keep the same
//! query working. **Order matters more than canonicality**: a failed first endpoint costs a 90 s
//! call timeout before the next is tried, and the runner once saw a blank map with 「timeout」 in
//! the sheet because of it. The reachable mirror is first.

use std::time::Duration;

use crate::http::{HttpClient, HttpRequest};
use crate::source::{fetch_text, SourceError, OSM_USER_AGENT};

/// Mirrors, in the order they are tried. The first one answers from mainland networks; see the
/// module docs for why that beats putting the canonical instance first.
pub const ENDPOINTS: [&str; 3] = [
    "https://overpass.openstreetmap.fr/api/interpreter",
    "https://overpass-api.de/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
];

/// The form content type. Overpass reads `data=<query>`; anything else is a 400.
const FORM_CONTENT_TYPE: &str = "application/x-www-form-urlencoded; charset=utf-8";

/// The Overpass POST for one query.
pub fn overpass_request(endpoint: &str, query: &str, budget: Duration) -> HttpRequest {
    let body = format!("data={}", crate::source::geocode::percent_encode(query));
    HttpRequest::post(endpoint, body.into_bytes())
        .timeout(budget)
        .header("User-Agent", OSM_USER_AGENT)
        .header("Content-Type", FORM_CONTENT_TYPE)
}

/// What one mirror said.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OverpassReply {
    /// A body arrived. Whether it is a *usable* basemap is the caller's decision — this layer does
    /// not know what "no roads" means.
    Body(String),
    /// This mirror did not answer. The caller tries the next one.
    Failed(SourceError),
}

/// Try each mirror in order until one answers, and return the first body plus the endpoint that
/// produced it.
///
/// Stops at the first body: a mirror that answered with a partial reply is still an answer, and
/// asking the next one costs another 90 s. The caller decides whether the body is drawable and, if
/// it is not, calls again with the remaining mirrors — which is why this returns the endpoint too.
pub fn first_answering(
    client: &dyn HttpClient,
    endpoints: &[&str],
    query: &str,
    budget: Duration,
) -> Result<(String, String), SourceError> {
    let mut last: Option<SourceError> = None;
    for endpoint in endpoints {
        let request = overpass_request(endpoint, query, budget);
        match fetch_text(client, &request) {
            Ok(body) => return Ok((body, (*endpoint).to_owned())),
            Err(error) => last = Some(error),
        }
    }
    Err(last.unwrap_or(SourceError::Empty))
}

/// Whether a coordinate box is inside the range the datum transform covers.
///
/// `CampusBasemapBuilder` applies a GCJ-02 shift, which is only defined over China. A frame outside
/// this box has no transform, so the caller reports a sentence instead of drawing a campus in the
/// wrong place. The numbers are the usual China bounding box, padded to include Hainan and the
/// western edge.
pub fn is_in_china(south: f64, west: f64, north: f64, east: f64) -> bool {
    let lat = (south + north) / 2.0;
    let lon = (west + east) / 2.0;
    (0.8..=53.6).contains(&lat) && (73.5..=135.1).contains(&lon)
}

#[cfg(test)]
mod tests {
    use super::{first_answering, is_in_china, overpass_request, OverpassReply, ENDPOINTS};
    use crate::http::{HttpClient, HttpError, HttpRequest, HttpResponse};
    use crate::source::SourceError;
    use std::time::Duration;

    /// Answers by URL, with a per-URL outcome.
    struct MockClient {
        answers: Vec<(&'static str, Result<(u16, &'static str), &'static str>)>,
        seen: std::cell::RefCell<Vec<HttpRequest>>,
    }

    impl MockClient {
        fn new(answers: Vec<(&'static str, Result<(u16, &'static str), &'static str>)>) -> Self {
            Self {
                answers,
                seen: std::cell::RefCell::new(Vec::new()),
            }
        }

        fn requests(&self) -> Vec<HttpRequest> {
            self.seen.borrow().clone()
        }
    }

    impl HttpClient for MockClient {
        fn execute(&self, request: &HttpRequest) -> Result<HttpResponse, HttpError> {
            self.seen.borrow_mut().push(request.clone());
            for (url, outcome) in &self.answers {
                if request.url == *url {
                    return match outcome {
                        Ok((status, body)) => Ok(HttpResponse {
                            status: *status,
                            headers: Vec::new(),
                            body: body.as_bytes().to_vec(),
                        }),
                        Err(message) => Err(HttpError::Transport((*message).into())),
                    };
                }
            }
            Err(HttpError::Transport("no mock answer".into()))
        }
    }

    #[test]
    fn the_query_goes_in_a_form_body_not_the_url() {
        let request = overpass_request(ENDPOINTS[0], "[out:json];node(1);out;", Duration::from_secs(90));
        assert_eq!(request.method, crate::http::HttpMethod::Post);
        assert_eq!(request.url, ENDPOINTS[0], "the URL carries no query");
        assert!(request
            .headers
            .iter()
            .any(|(name, value)| name == "Content-Type" && value.starts_with("application/x-www-form-urlencoded")));
        assert!(request
            .headers
            .iter()
            .any(|(name, value)| name == "User-Agent" && value.contains("campus-run-client")));
        let body = String::from_utf8(request.body.unwrap()).unwrap();
        assert!(body.starts_with("data="));
        // Brackets and semicolons are percent-encoded; a raw `;` would split the body.
        assert!(!body.contains(';'), "{body}");
        assert!(body.contains("%5B"), "the `[out:json]` bracket is encoded: {body}");
    }

    #[test]
    fn the_first_answering_mirror_wins_and_the_order_is_the_reachable_one_first() {
        // `overpass-api.de` (index 1) would fail; the first mirror answers, so it is never asked.
        let client = MockClient::new(vec![
            (ENDPOINTS[0], Ok((200, r#"{"elements":[]}"#))),
            (ENDPOINTS[1], Err("tls handshake failed")),
        ]);
        let (body, endpoint) =
            first_answering(&client, &ENDPOINTS, "q", Duration::from_secs(90)).unwrap();
        assert!(body.contains("elements"));
        assert_eq!(endpoint, ENDPOINTS[0]);
        assert_eq!(client.requests().len(), 1, "stopped at the first answer");
    }

    #[test]
    fn a_failing_first_mirror_falls_through_to_the_next() {
        let client = MockClient::new(vec![
            (ENDPOINTS[0], Err("connection reset")),
            (ENDPOINTS[1], Ok((200, r#"{"elements":[]}"#))),
        ]);
        let (_, endpoint) =
            first_answering(&client, &ENDPOINTS, "q", Duration::from_secs(90)).unwrap();
        assert_eq!(endpoint, ENDPOINTS[1]);
        assert_eq!(client.requests().len(), 2);
    }

    #[test]
    fn every_mirror_failing_reports_the_last_error() {
        let client = MockClient::new(vec![
            (ENDPOINTS[0], Err("a")),
            (ENDPOINTS[1], Err("b")),
            (ENDPOINTS[2], Err("c")),
        ]);
        let error = first_answering(&client, &ENDPOINTS, "q", Duration::from_secs(90)).unwrap_err();
        // `SourceError::Transport` carries `HttpError`'s own Display, which prefixes the kind.
        assert!(
            matches!(&error, SourceError::Transport(message) if message.ends_with("c")),
            "{error:?}"
        );
        assert_eq!(client.requests().len(), 3);
    }

    #[test]
    fn a_non_two_hundred_mirror_is_tried_past_like_a_failure() {
        // A 429 from one mirror is that mirror's problem; the next one may answer.
        let client = MockClient::new(vec![
            (ENDPOINTS[0], Ok((429, "slow down"))),
            (ENDPOINTS[1], Ok((200, r#"{"elements":[]}"#))),
        ]);
        let (_, endpoint) =
            first_answering(&client, &ENDPOINTS, "q", Duration::from_secs(90)).unwrap();
        assert_eq!(endpoint, ENDPOINTS[1]);
    }

    #[test]
    fn the_china_box_decides_whether_a_datum_transform_exists() {
        // A real campus inside the box.
        assert!(is_in_china(30.24, 120.10, 30.27, 120.14));
        // The same shape moved to Europe: no GCJ-02 transform, so the caller must refuse.
        assert!(!is_in_china(48.85, 2.29, 48.86, 2.30));
        // The edges themselves are inside (inclusive ranges).
        assert!(is_in_china(0.8, 73.5, 0.8, 73.5));
        assert!(is_in_china(53.6, 135.1, 53.6, 135.1));
        assert!(!is_in_china(53.7, 135.1, 53.7, 135.1));
    }

    #[test]
    fn an_empty_endpoint_list_is_an_error_not_a_panic() {
        let client = MockClient::new(vec![]);
        let error = first_answering(&client, &[], "q", Duration::from_secs(90)).unwrap_err();
        assert_eq!(error, SourceError::Empty);
        assert!(client.requests().is_empty());
    }
}
