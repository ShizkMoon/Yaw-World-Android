//! The gateway call layer: the endpoint table from `CommonServer.java`, and the request
//! pipeline that turns one row plus a session into a signed, optionally encrypted request.
//!
//! Two modules, one seam each:
//!
//! - [`endpoints`] is data: paths, methods, and the four `@ApiCrypto` policy flags.
//! - [`call`] is the pipeline: 23 common headers, `tokenSign`, `headerSign`, body envelope,
//!   the response branches (`{r,s,v}`, Base64 of JSON, plain JSON), and the login body builders.

pub mod call;
pub mod endpoints;

pub use call::{
    api_call, api_call_prepared, check_gee_use_body, fetch_home_sid, gee_validate_body,
    get_user_info, interpret, list_records, login, login_body, login_outcome, ordered_object,
    prepare, prepare_login, record_detail, ApiResult, CallRequest, GeeResult, HomeSidError,
    LoginOutcome, PreparedCall,
};
pub use endpoints::{by_name, is_normal_url, Endpoint, Method, ALL, NORMAL_URL};
