//! jsDelivr: the `campus-nav` manifest and one school's GeoJSON.
//!
//! Two GETs with no parameters worth computing — the manifest URL is a constant and the GeoJSON URL
//! arrives inside the manifest. What this module adds over [`crate::source::fetch_text`] is the
//! budget (45 s), the two headers the CDN callers sent, and the mirror-free policy: a manifest that
//! does not parse into at least one school is **not** adopted, because "the publish is broken" must
//! not read as "every school was removed".
//!
//! ## Why a broken manifest is not an empty manifest
//!
//! `SchoolRoadsCatalog` is the only index of which schools have a published network. An empty
//! manifest and an unreachable one look the same to a caller that only asks "is this school in the
//! list", and they mean opposite things: the first would hide every school until someone
//! republished, the second is one bad launch. So [`CatalogFetch`] keeps them apart, and the caller
//! retries on the second and reports "not published" on the first.

use std::time::Duration;

use crate::data::school_roads::Catalog;
use crate::http::{HttpClient, HttpRequest};
use crate::source::{fetch_text, SourceError, CDN_USER_AGENT};

/// The published manifest. There is exactly one copy and it lives in `campus-nav`; the app fetches
/// it rather than bundling it, so adding a school is one line in that repository and no rebuild.
pub const MANIFEST_URL: &str =
    "https://cdn.jsdelivr.net/gh/demoliisher/campus-nav@main/assets/school-roads.json";

/// What a manifest fetch produced.
#[derive(Debug, Clone)]
pub enum CatalogFetch {
    /// At least one school. The caller may adopt this and stop retrying.
    Published(Catalog),
    /// The document arrived but listed no schools. Treated as a broken publish: not adopted, and
    /// the next lookup tries again — the same handling as an unreachable manifest, because the
    /// alternative ("every school was removed") would hide the whole feature on one bad commit.
    EmptyPublish,
    /// The fetch itself failed. Distinct from [`CatalogFetch::EmptyPublish`] only in the sentence
    /// a screen shows; both leave the caller retrying.
    Unreachable(SourceError),
}

/// Fetch and parse the manifest.
///
/// `budget` is the CDN budget (45 s by default); it is a parameter so a caller with its own budget
/// can say so without a second copy of this function.
pub fn fetch_catalog(
    client: &dyn HttpClient,
    url: &str,
    budget: Duration,
) -> CatalogFetch {
    let request = HttpRequest::get(url)
        .timeout(budget)
        .header("Accept", "application/geo+json, application/json")
        .header("User-Agent", CDN_USER_AGENT);
    let text = match fetch_text(client, &request) {
        Ok(text) => text,
        Err(error) => return CatalogFetch::Unreachable(error),
    };
    let catalog = Catalog::parse(Some(&text));
    if catalog.entries.is_empty() {
        CatalogFetch::EmptyPublish
    } else {
        CatalogFetch::Published(catalog)
    }
}

/// Fetch one school's GeoJSON document.
///
/// The URL comes from the manifest entry and is absolute and complete — an entry may live in this
/// project's repository or in anyone else's, which is why there is no shared base or ref. This
/// function does not append anything to it.
pub fn fetch_geojson(
    client: &dyn HttpClient,
    url: &str,
    budget: Duration,
) -> Result<String, SourceError> {
    let request = HttpRequest::get(url)
        .timeout(budget)
        .header("Accept", "application/geo+json, application/json")
        .header("User-Agent", CDN_USER_AGENT);
    fetch_text(client, &request)
}

#[cfg(test)]
mod tests {
    use super::{fetch_catalog, fetch_geojson, CatalogFetch, MANIFEST_URL};
    use crate::http::{HttpClient, HttpError, HttpRequest, HttpResponse};
    use std::time::Duration;

    struct MockClient {
        status: u16,
        body: String,
        failure: Option<&'static str>,
        seen: std::cell::RefCell<Vec<HttpRequest>>,
    }

    impl MockClient {
        fn answering(status: u16, body: &str) -> Self {
            Self {
                status,
                body: body.to_owned(),
                failure: None,
                seen: std::cell::RefCell::new(Vec::new()),
            }
        }

        fn failing(message: &'static str) -> Self {
            Self {
                status: 0,
                body: String::new(),
                failure: Some(message),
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
            if let Some(message) = self.failure {
                return Err(HttpError::Transport(message.into()));
            }
            Ok(HttpResponse {
                status: self.status,
                headers: Vec::new(),
                body: self.body.as_bytes().to_vec(),
            })
        }
    }

    const ONE_SCHOOL: &str = r#"{"schema":1,"schools":[{"digest":"c827ef10144505b65540b30b0c8a5a0a4b1c1b3d5e6f708192a3b4c5d6e7f809","label":"demo","url":"https://example.test/a.geojson"}]}"#;

    #[test]
    fn a_manifest_with_a_school_is_adopted() {
        let client = MockClient::answering(200, ONE_SCHOOL);
        match fetch_catalog(&client, MANIFEST_URL, Duration::from_secs(45)) {
            CatalogFetch::Published(catalog) => assert_eq!(catalog.entries.len(), 1),
            other => panic!("expected Published, got {other:?}"),
        }
    }

    #[test]
    fn a_manifest_with_no_schools_is_a_broken_publish_not_an_empty_catalog() {
        // This is the distinction the whole module exists for: adopting an empty catalog would hide
        // every school until someone republished, and the caller could not tell that from "this
        // school is not published".
        let client = MockClient::answering(200, r#"{"schema":1,"schools":[]}"#);
        assert!(matches!(
            fetch_catalog(&client, MANIFEST_URL, Duration::from_secs(45)),
            CatalogFetch::EmptyPublish
        ));
        // A document that is not even the right shape is the same case.
        let client = MockClient::answering(200, "<html>not json</html>");
        assert!(matches!(
            fetch_catalog(&client, MANIFEST_URL, Duration::from_secs(45)),
            CatalogFetch::EmptyPublish
        ));
    }

    #[test]
    fn an_unreachable_manifest_is_its_own_case() {
        let client = MockClient::failing("connection reset");
        assert!(matches!(
            fetch_catalog(&client, MANIFEST_URL, Duration::from_secs(45)),
            CatalogFetch::Unreachable(_)
        ));
        // A non-2xx is unreachable too: the body of a 404 is not a manifest.
        let client = MockClient::answering(404, ONE_SCHOOL);
        assert!(matches!(
            fetch_catalog(&client, MANIFEST_URL, Duration::from_secs(45)),
            CatalogFetch::Unreachable(_)
        ));
    }

    #[test]
    fn the_manifest_request_carries_the_cdn_headers_and_budget() {
        let client = MockClient::answering(200, ONE_SCHOOL);
        let budget = Duration::from_secs(45);
        let _ = fetch_catalog(&client, MANIFEST_URL, budget);
        let requests = client.requests();
        assert_eq!(requests.len(), 1);
        let request = &requests[0];
        assert_eq!(request.url, MANIFEST_URL);
        assert_eq!(request.timeout, budget);
        assert!(request
            .headers
            .iter()
            .any(|(name, value)| name == "User-Agent" && value.contains("school-roads")));
        assert!(request
            .headers
            .iter()
            .any(|(name, value)| name == "Accept" && value.contains("geo+json")));
    }

    #[test]
    fn a_geojson_fetch_uses_the_url_exactly_as_the_manifest_gave_it() {
        let client = MockClient::answering(200, r#"{"type":"FeatureCollection","features":[]}"#);
        let url = "https://cdn.jsdelivr.net/gh/demoliisher/campus-nav@abc123/assets/gdpu-zs.geojson";
        let text = fetch_geojson(&client, url, Duration::from_secs(45)).unwrap();
        assert!(text.contains("FeatureCollection"));
        // Absolute and complete: nothing appended, no shared base, no ref.
        assert_eq!(client.requests()[0].url, url);
    }

    #[test]
    fn a_failed_geojson_fetch_is_an_error_not_an_empty_document() {
        let client = MockClient::answering(500, "");
        let error = fetch_geojson(&client, "https://example.test/a.geojson", Duration::from_secs(45))
            .unwrap_err();
        assert!(matches!(error, crate::source::SourceError::Status(500)));
    }
}
