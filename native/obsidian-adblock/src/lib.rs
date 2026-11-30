use adblock::blocker::BlockerResult;
use adblock::cosmetic_filter_cache::UrlSpecificResources;
use adblock::lists::{FilterSet, ParseOptions};
use adblock::request::Request;
use adblock::Engine;
use jni::objects::{JClass, JObject, JObjectArray, JString};
use jni::sys::{jlong, jsize};
use jni::JNIEnv;
use std::collections::HashSet;
use std::fmt::Write as _;
use std::panic::{catch_unwind, AssertUnwindSafe};

mod surrogates;

/// Creates a compiled `Engine` from ABP/EasyList-formatted filter rules and registers
/// Obsidian's clean-room surrogate catalog via `Engine::use_resources`.
/// Returns `None` if `rules` is empty or whitespace-only.
fn create_engine_from_rules(rules: &str) -> Option<Engine> {
    if rules.trim().is_empty() {
        return None;
    }
    let mut filter_set = FilterSet::new(true);
    filter_set.add_filter_list(rules.to_owned(), ParseOptions::default());
    let mut engine = Engine::new_with_filter_set(filter_set);
    engine.use_resources(surrogates::surrogate_catalog());
    Some(engine)
}

/// Evaluates a single network request against an initialized `Engine`.
/// Returns `None` if URL parsing fails inside `adblock::request::Request::new`.
fn check_request_with_engine(
    engine: &Engine,
    url: &str,
    source_url: &str,
    request_type: &str,
    method: &str,
) -> Option<BlockerResult> {
    let normalized_type = if request_type.trim().is_empty() {
        "other"
    } else {
        request_type
    };
    let normalized_method = if method.trim().is_empty() {
        "GET"
    } else {
        method
    };
    let request = Request::new(url, source_url, normalized_type, normalized_method).ok()?;
    Some(engine.check_network_request(&request))
}

const MAX_COSMETIC_INPUT_ITEMS: usize = 16_384;

/// Retrieves URL-specific cosmetic filtering resources (`hide_selectors`, `exceptions`,
/// `generichide`) from the active `Engine` without exposing scriptlets or procedural actions.
fn cosmetic_resources_for_url(engine: &Engine, url: &str) -> UrlSpecificResources {
    engine.url_cosmetic_resources(url)
}

/// Evaluates generic `.class` and `#id` selectors observed in a document against the engine's
/// generic cosmetic rules, honoring any page-specific `exceptions`.
fn hidden_class_id_selectors_for_engine(
    engine: &Engine,
    classes: &[String],
    ids: &[String],
    exceptions: &HashSet<String>,
) -> Vec<String> {
    if classes.is_empty() && ids.is_empty() {
        return Vec::new();
    }
    engine.hidden_class_id_selectors(classes, ids, exceptions)
}

/// Serializes an unsorted collection of selector strings into a deterministic JSON array string.
fn encode_json_string_array<S: AsRef<str>, I: IntoIterator<Item = S>>(items: I) -> String {
    let mut values: Vec<String> = items.into_iter().map(|s| s.as_ref().to_owned()).collect();
    values.sort_unstable();
    values.dedup();

    let mut out = String::with_capacity(values.len().saturating_mul(24).saturating_add(2));
    out.push('[');
    for (idx, item) in values.iter().enumerate() {
        if idx > 0 {
            out.push(',');
        }
        out.push('"');
        for ch in item.chars() {
            match ch {
                '"' => out.push_str("\\\""),
                '\\' => out.push_str("\\\\"),
                '\u{08}' => out.push_str("\\b"),
                '\u{0C}' => out.push_str("\\f"),
                '\n' => out.push_str("\\n"),
                '\r' => out.push_str("\\r"),
                '\t' => out.push_str("\\t"),
                c if (c as u32) < 0x20 || c == '\u{2028}' || c == '\u{2029}' => {
                    let _ = write!(out, "\\u{:04x}", c as u32);
                }
                c => out.push(c),
            }
        }
        out.push('"');
    }
    out.push(']');
    out
}

/// Reads a `String[]` from JNI while eagerly deleting local references per element to prevent
/// Android ART local reference table overflows on large DOM class/id snapshots.
fn read_jstring_array<'local>(
    env: &mut JNIEnv<'local>,
    array: &JObjectArray<'local>,
    max_items: usize,
) -> Option<Vec<String>> {
    if array.is_null() {
        return Some(Vec::new());
    }
    let len = env.get_array_length(array).ok()?;
    if len <= 0 {
        return Some(Vec::new());
    }
    let count = (len as usize).min(max_items);
    let mut out = Vec::with_capacity(count);
    for idx in 0..count {
        let elem = env.get_object_array_element(array, idx as jsize).ok()?;
        if !elem.is_null() {
            let jstr = JString::from(elem);
            if let Ok(java_str) = env.get_string(&jstr) {
                let s = java_str.to_string_lossy();
                if !s.is_empty() {
                    out.push(s.into_owned());
                }
            }
            let _ = env.delete_local_ref(jstr);
        }
    }
    Some(out)
}

#[no_mangle]
pub extern "system" fn Java_com_example_engine_adblock_AdBlockBridge_nativeCreateEngine<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    rules: JString<'local>,
) -> jlong {
    let outcome = catch_unwind(AssertUnwindSafe(|| -> jlong {
        if rules.is_null() {
            return 0;
        }
        let Ok(rules_jstr) = env.get_string(&rules) else {
            return 0;
        };
        let rules_cow = rules_jstr.to_string_lossy();
        match create_engine_from_rules(rules_cow.as_ref()) {
            Some(engine) => Box::into_raw(Box::new(engine)) as jlong,
            None => 0,
        }
    }));
    outcome.unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_example_engine_adblock_AdBlockBridge_nativeCheckNetworkRequest<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    url: JString<'local>,
    source_url: JString<'local>,
    request_type: JString<'local>,
    method: JString<'local>,
) -> JObjectArray<'local> {
    let outcome = catch_unwind(AssertUnwindSafe(|| -> Option<JObjectArray<'local>> {
        if handle == 0 || url.is_null() {
            return None;
        }
        let engine: &Engine = unsafe { &*(handle as *const Engine) };

        let url_jstr = env.get_string(&url).ok()?;
        let source_cow = if source_url.is_null() {
            std::borrow::Cow::Borrowed("")
        } else {
            env.get_string(&source_url)
                .ok()?
                .to_string_lossy()
                .into_owned()
                .into()
        };
        let type_cow = if request_type.is_null() {
            std::borrow::Cow::Borrowed("other")
        } else {
            env.get_string(&request_type)
                .ok()?
                .to_string_lossy()
                .into_owned()
                .into()
        };
        let method_cow = if method.is_null() {
            std::borrow::Cow::Borrowed("GET")
        } else {
            env.get_string(&method)
                .ok()?
                .to_string_lossy()
                .into_owned()
                .into()
        };

        let result = check_request_with_engine(
            engine,
            url_jstr.to_string_lossy().as_ref(),
            source_cow.as_ref(),
            type_cow.as_ref(),
            method_cow.as_ref(),
        )?;

        let string_class = env.find_class("java/lang/String").ok()?;
        let array = env.new_object_array(6, string_class, JObject::null()).ok()?;

        let matched = result.should_block();
        let matched_str = env.new_string(if matched { "1" } else { "0" }).ok()?;
        let important_str = env
            .new_string(if result.important { "1" } else { "0" })
            .ok()?;
        env.set_object_array_element(&array, 0, matched_str).ok()?;
        env.set_object_array_element(&array, 1, important_str).ok()?;

        if let Some(ref filter) = result.filter {
            let text = filter
                .raw_line
                .clone()
                .unwrap_or_else(|| filter.to_string());
            let s = env.new_string(text).ok()?;
            env.set_object_array_element(&array, 2, s).ok()?;
        }
        if let Some(ref exception) = result.exception {
            let text = exception
                .raw_line
                .clone()
                .unwrap_or_else(|| exception.to_string());
            let s = env.new_string(text).ok()?;
            env.set_object_array_element(&array, 3, s).ok()?;
        }
        if let Some(ref redirect) = result.redirect {
            let s = env.new_string(redirect).ok()?;
            env.set_object_array_element(&array, 4, s).ok()?;
        }
        if let Some(ref rewritten) = result.rewritten_url {
            let s = env.new_string(rewritten).ok()?;
            env.set_object_array_element(&array, 5, s).ok()?;
        }

        Some(array)
    }));

    match outcome {
        Ok(Some(array)) => array,
        _ => JObjectArray::from(JObject::null()),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_engine_adblock_AdBlockBridge_nativeGetCosmeticResources<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    url: JString<'local>,
) -> JObjectArray<'local> {
    let outcome = catch_unwind(AssertUnwindSafe(|| -> Option<JObjectArray<'local>> {
        if handle == 0 || url.is_null() {
            return None;
        }
        let engine: &Engine = unsafe { &*(handle as *const Engine) };
        let url_jstr = env.get_string(&url).ok()?;
        let resources = cosmetic_resources_for_url(engine, url_jstr.to_string_lossy().as_ref());

        let string_class = env.find_class("java/lang/String").ok()?;
        let array = env.new_object_array(3, string_class, JObject::null()).ok()?;

        let generichide_str = env
            .new_string(if resources.generichide { "1" } else { "0" })
            .ok()?;
        let hide_json = env
            .new_string(encode_json_string_array(
                resources.hide_selectors.iter().map(String::as_str),
            ))
            .ok()?;
        let exceptions_json = env
            .new_string(encode_json_string_array(
                resources.exceptions.iter().map(String::as_str),
            ))
            .ok()?;

        env.set_object_array_element(&array, 0, generichide_str).ok()?;
        env.set_object_array_element(&array, 1, hide_json).ok()?;
        env.set_object_array_element(&array, 2, exceptions_json).ok()?;

        Some(array)
    }));

    match outcome {
        Ok(Some(array)) => array,
        _ => JObjectArray::from(JObject::null()),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_engine_adblock_AdBlockBridge_nativeGetHiddenClassIdSelectors<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    classes: JObjectArray<'local>,
    ids: JObjectArray<'local>,
    exceptions: JObjectArray<'local>,
) -> JString<'local> {
    let outcome = catch_unwind(AssertUnwindSafe(|| -> Option<JString<'local>> {
        if handle == 0 {
            return None;
        }
        let engine: &Engine = unsafe { &*(handle as *const Engine) };
        let class_vec = read_jstring_array(&mut env, &classes, MAX_COSMETIC_INPUT_ITEMS)?;
        let id_vec = read_jstring_array(&mut env, &ids, MAX_COSMETIC_INPUT_ITEMS)?;
        let exc_vec = read_jstring_array(&mut env, &exceptions, MAX_COSMETIC_INPUT_ITEMS)?;
        let exc_set: HashSet<String> = exc_vec.into_iter().collect();

        let selectors =
            hidden_class_id_selectors_for_engine(engine, &class_vec, &id_vec, &exc_set);
        let encoded = encode_json_string_array(selectors.iter().map(String::as_str));
        env.new_string(encoded).ok()
    }));

    match outcome {
        Ok(Some(jstr)) => jstr,
        _ => JString::from(JObject::null()),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_engine_adblock_AdBlockBridge_nativeDestroyEngine(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if handle != 0 {
            unsafe {
                drop(Box::from_raw(handle as *mut Engine));
            }
        }
    }));
}

#[cfg(test)]
mod tests {
    use super::*;

    const SAMPLE_RULES: &str = "\
! Minimal test fixture
||ads.example.com^
||tracker.example.net^$third-party
@@||allowed.ads.example.com^
||forced.tracker.example.com^$important
@@||forced.tracker.example.com^
";

    #[test]
    fn blocks_matching_network_filter() {
        let engine = create_engine_from_rules(SAMPLE_RULES).expect("engine should initialize");
        let res = check_request_with_engine(
            &engine,
            "https://ads.example.com/banner.js",
            "https://news.example.org/article",
            "script",
            "GET",
        )
        .expect("valid request");
        assert!(res.should_block());
        assert_eq!(
            res.filter.as_ref().and_then(|f| f.raw_line.as_deref()),
            Some("||ads.example.com^")
        );
        assert!(res.exception.is_none());
    }

    #[test]
    fn allows_matching_exception_rule() {
        let engine = create_engine_from_rules(SAMPLE_RULES).expect("engine should initialize");
        let res = check_request_with_engine(
            &engine,
            "https://allowed.ads.example.com/pixel.js",
            "https://news.example.org/article",
            "script",
            "GET",
        )
        .expect("valid request");
        assert!(!res.should_block());
        assert_eq!(
            res.exception.as_ref().and_then(|e| e.raw_line.as_deref()),
            Some("@@||allowed.ads.example.com^")
        );
    }

    #[test]
    fn important_overrides_exception_rule() {
        let engine = create_engine_from_rules(SAMPLE_RULES).expect("engine should initialize");
        let res = check_request_with_engine(
            &engine,
            "https://forced.tracker.example.com/collect",
            "https://news.example.org/article",
            "xhr",
            "POST",
        )
        .expect("valid request");
        assert!(res.should_block());
        assert!(res.important);
    }

    #[test]
    fn allows_unmatched_url() {
        let engine = create_engine_from_rules(SAMPLE_RULES).expect("engine should initialize");
        let res = check_request_with_engine(
            &engine,
            "https://upload.wikimedia.org/logo.png",
            "https://www.wikipedia.org/",
            "image",
            "GET",
        )
        .expect("valid request");
        assert!(!res.should_block());
        assert!(res.filter.is_none());
        assert!(res.exception.is_none());
    }

    #[test]
    fn handles_invalid_and_empty_inputs_safely() {
        assert!(create_engine_from_rules("").is_none());
        assert!(create_engine_from_rules("   \n\t  ").is_none());

        let malformed_engine =
            create_engine_from_rules("||bad.example^$unknownoption123\n! comment only")
                .expect("non-empty rules initialize safely");
        let invalid_url = check_request_with_engine(
            &malformed_engine,
            "not a valid url",
            "https://example.org",
            "other",
            "GET",
        );
        assert!(invalid_url.is_none());
    }

    #[test]
    fn supports_destruction_reinitialization_and_multiple_instances() {
        let engine_a = create_engine_from_rules("||alpha-ads.example^").expect("engine A");
        let engine_b = create_engine_from_rules("||beta-ads.example^").expect("engine B");

        let a_on_alpha = check_request_with_engine(
            &engine_a,
            "https://alpha-ads.example/ad.js",
            "https://site.example",
            "script",
            "GET",
        )
        .unwrap();
        let b_on_alpha = check_request_with_engine(
            &engine_b,
            "https://alpha-ads.example/ad.js",
            "https://site.example",
            "script",
            "GET",
        )
        .unwrap();
        let b_on_beta = check_request_with_engine(
            &engine_b,
            "https://beta-ads.example/ad.js",
            "https://site.example",
            "script",
            "GET",
        )
        .unwrap();

        assert!(a_on_alpha.should_block());
        assert!(!b_on_alpha.should_block());
        assert!(b_on_beta.should_block());

        drop(engine_a);
        drop(engine_b);

        let engine_c = create_engine_from_rules("||gamma-ads.example^").expect("engine C");
        let c_on_gamma = check_request_with_engine(
            &engine_c,
            "https://gamma-ads.example/ad.js",
            "https://site.example",
            "script",
            "GET",
        )
        .unwrap();
        assert!(c_on_gamma.should_block());
    }

    #[test]
    fn resolves_domain_specific_generic_and_exclusion_cosmetic_rules() {
        let rules = "\
! Cosmetic fixture
##.generic-ad-banner
###generic-ad-slot
##div[data-ad-slot=\"top\"]
example.com##.site-specific-ad
example.com###promo-box
example.com#@#.generic-ad-banner
example.com#@#div[data-ad-slot=\"top\"]
example.org,~sub.example.org##.parent-only-ad
@@||generichide.example.org^$generichide
generichide.example.org##.explicit-site-banner
";
        let engine = create_engine_from_rules(rules).expect("cosmetic engine");

        // 1. example.com receives domain rules + misc generic selectors EXCEPT its unhide rules,
        // and carries `.generic-ad-banner` in `exceptions`.
        let on_example_com = cosmetic_resources_for_url(&engine, "https://www.example.com/article");
        assert!(!on_example_com.generichide);
        assert!(on_example_com.hide_selectors.contains(".site-specific-ad"));
        assert!(on_example_com.hide_selectors.contains("#promo-box"));
        assert!(!on_example_com.hide_selectors.contains("div[data-ad-slot=\"top\"]"));
        assert!(on_example_com.exceptions.contains(".generic-ad-banner"));
        assert!(!on_example_com.hide_selectors.contains(".parent-only-ad"));

        let class_id_example_com = hidden_class_id_selectors_for_engine(
            &engine,
            &["generic-ad-banner".to_owned(), "clean-card".to_owned()],
            &["generic-ad-slot".to_owned(), "content".to_owned()],
            &on_example_com.exceptions,
        );
        assert!(!class_id_example_com.iter().any(|s| s == ".generic-ad-banner"));
        assert!(class_id_example_com.iter().any(|s| s == "#generic-ad-slot"));

        // 2. Domain exclusions: example.org matches .parent-only-ad, sub.example.org does not.
        let on_example_org = cosmetic_resources_for_url(&engine, "https://example.org/");
        assert!(on_example_org.hide_selectors.contains(".parent-only-ad"));
        let on_sub_example_org = cosmetic_resources_for_url(&engine, "https://sub.example.org/");
        assert!(!on_sub_example_org.hide_selectors.contains(".parent-only-ad"));

        // 3. $generichide disables misc generic rules while retaining explicit site rules.
        let on_generic_hide = cosmetic_resources_for_url(&engine, "https://generichide.example.org/post");
        assert!(on_generic_hide.generichide);
        assert!(on_generic_hide.hide_selectors.contains(".explicit-site-banner"));
        assert!(!on_generic_hide.hide_selectors.contains("div[data-ad-slot=\"top\"]"));

        // 4. Invalid URLs produce empty cosmetic resources cleanly.
        let invalid = cosmetic_resources_for_url(&engine, "not a url");
        assert!(invalid.hide_selectors.is_empty());
        assert!(invalid.exceptions.is_empty());
        assert!(!invalid.generichide);
    }

    #[test]
    fn json_string_array_encoder_escapes_control_chars_and_deduplicates() {
        let encoded = encode_json_string_array([
            ".ad-b",
            "div[title=\"x\\\"]",
            ".ad-a\nline",
            ".ad-b",
        ]);
        assert_eq!(
            encoded,
            "[\".ad-a\\nline\",\".ad-b\",\"div[title=\\\"x\\\\\\\"]\"]"
        );
    }

    #[test]
    fn redirect_blocks_request_and_returns_registered_surrogate_data_uri() {
        let rules = "||ads.example.com/ima.js^$script,redirect=noopjs";
        let engine = create_engine_from_rules(rules).expect("engine should initialize");

        let res = check_request_with_engine(
            &engine,
            "https://ads.example.com/ima.js",
            "https://publisher.example.org/watch",
            "script",
            "GET",
        )
        .expect("valid request");

        assert!(res.should_block());
        let data_uri = res.redirect.as_deref().expect("redirect data URI");
        let b64 = data_uri
            .strip_prefix("data:application/javascript;base64,")
            .expect("application/javascript data URI prefix");
        assert_eq!(b64, surrogates::NOOP_JS_BASE64);
        let decoded =
            surrogates::test_helpers::decode_standard_base64(b64).expect("valid base64 payload");
        assert_eq!(decoded, surrogates::NOOP_JS_RAW);
    }

    #[test]
    fn all_six_surrogates_resolve_through_engine_and_after_recompilation() {
        let initial_rules = "\
||ads.example.com/script.js^$script,redirect=noopjs
||ads.example.com/style.css^$stylesheet,redirect=noopcss
||ads.example.com/frame.html^$subdocument,redirect=noophtml
||ads.example.com/beacon.txt^$xmlhttprequest,redirect=nooptxt
||ads.example.com/pixel.gif^$image,redirect=1x1-transparent.gif
||ads.example.com/banner.png^$image,redirect=2x2-transparent.png
";
        let recompiled_rules = format!(
            "{initial_rules}||extra.ads.example.com/ima.js^$script,redirect=noopjs\n"
        );

        let verify_engine = |engine: &Engine| {
            let cases = [
                (
                    "https://ads.example.com/script.js",
                    "script",
                    "data:application/javascript;base64,",
                    surrogates::NOOP_JS_BASE64,
                ),
                (
                    "https://ads.example.com/style.css",
                    "stylesheet",
                    "data:text/css;base64,",
                    surrogates::NOOP_CSS_BASE64,
                ),
                (
                    "https://ads.example.com/frame.html",
                    "subdocument",
                    "data:text/html;base64,",
                    surrogates::NOOP_HTML_BASE64,
                ),
                (
                    "https://ads.example.com/beacon.txt",
                    "xmlhttprequest",
                    "data:text/plain;base64,",
                    surrogates::NOOP_TXT_BASE64,
                ),
                (
                    "https://ads.example.com/pixel.gif",
                    "image",
                    "data:image/gif;base64,",
                    surrogates::TRANSPARENT_GIF_BASE64,
                ),
                (
                    "https://ads.example.com/banner.png",
                    "image",
                    "data:image/png;base64,",
                    surrogates::TRANSPARENT_PNG_BASE64,
                ),
            ];

            for (url, req_type, expected_prefix, expected_b64) in cases {
                let res = check_request_with_engine(
                    engine,
                    url,
                    "https://news.example.org/article",
                    req_type,
                    "GET",
                )
                .expect("valid request");
                assert!(res.should_block(), "expected block for {url}");
                let redirect = res
                    .redirect
                    .as_deref()
                    .unwrap_or_else(|| panic!("expected redirect for {url}"));
                let b64 = redirect
                    .strip_prefix(expected_prefix)
                    .unwrap_or_else(|| panic!("unexpected prefix for {url}: {redirect}"));
                assert_eq!(b64, expected_b64, "base64 mismatch for {url}");
            }
        };

        let initial_engine = create_engine_from_rules(initial_rules).expect("initial engine");
        verify_engine(&initial_engine);
        drop(initial_engine);

        let recompiled_engine =
            create_engine_from_rules(&recompiled_rules).expect("recompiled engine");
        verify_engine(&recompiled_engine);
        let extra = check_request_with_engine(
            &recompiled_engine,
            "https://extra.ads.example.com/ima.js",
            "https://news.example.org/article",
            "script",
            "GET",
        )
        .expect("valid extra request");
        assert!(extra.should_block());
        assert!(extra
            .redirect
            .as_deref()
            .is_some_and(|r| r.starts_with("data:application/javascript;base64,")));
    }

    #[test]
    fn redirect_rule_alone_does_not_block_and_requires_explicit_should_block_check() {
        let rules = "||cdn.example.net/sdk.js^$script,redirect-rule=noopjs";
        let engine = create_engine_from_rules(rules).expect("engine should initialize");

        let res = check_request_with_engine(
            &engine,
            "https://cdn.example.net/sdk.js",
            "https://publisher.example.org/",
            "script",
            "GET",
        )
        .expect("valid request");

        // Upstream contract: `$redirect-rule` populates `redirect` without setting a blocking filter.
        assert!(!res.should_block());
        assert!(res.filter.is_none());
        assert!(res.exception.is_none());
        assert_eq!(
            res.redirect.as_deref(),
            Some(format!("data:application/javascript;base64,{}", surrogates::NOOP_JS_BASE64).as_str())
        );

        // When paired with a separate blocking rule, `should_block()` becomes true so a caller
        // gating on `should_block()` can safely apply `redirect`.
        let paired_rules = "\
||cdn.example.net/sdk.js^$script,redirect-rule=noopjs
||cdn.example.net/sdk.js^$script
";
        let paired_engine = create_engine_from_rules(paired_rules).expect("paired engine");
        let paired_res = check_request_with_engine(
            &paired_engine,
            "https://cdn.example.net/sdk.js",
            "https://publisher.example.org/",
            "script",
            "GET",
        )
        .expect("valid paired request");
        assert!(paired_res.should_block());
        assert!(paired_res.redirect.is_some());
    }

    #[test]
    fn redirect_exceptions_important_missing_resources_and_unmatched_behave_per_upstream() {
        let rules = "\
||ads.example.com/normal.js^$script,redirect=noopjs
@@||ads.example.com/normal.js^$script
||ads.example.com/exc-redirect.js^$script,redirect=noopjs
@@||ads.example.com/exc-redirect.js^$script,redirect=noopjs
||ads.example.com/important.js^$script,redirect=noopjs,important
@@||ads.example.com/important.js^$script
||ads.example.com/missing.js^$script,redirect=missing-surrogate
||ads.example.com/missing-rule.js^$script,redirect-rule=missing-surrogate
";
        let engine = create_engine_from_rules(rules).expect("engine should initialize");

        // 1. Normal `@@` blocking exception cancels blocking (`should_block() == false`).
        // Upstream `Redirects` list is evaluated independently of plain blocking exceptions,
        // so `redirect` remains populated while `exception` cancels blocking — callers MUST gate
        // replacement on `should_block()`.
        let normal_exc = check_request_with_engine(
            &engine,
            "https://ads.example.com/normal.js",
            "https://site.example.org/",
            "script",
            "GET",
        )
        .expect("valid request");
        assert!(!normal_exc.should_block());
        assert!(normal_exc.exception.is_some());
        assert!(normal_exc.redirect.is_some());

        // 2. Explicit redirect exception `@@...$redirect=...` cancels both blocking and redirect.
        let redirect_exc = check_request_with_engine(
            &engine,
            "https://ads.example.com/exc-redirect.js",
            "https://site.example.org/",
            "script",
            "GET",
        )
        .expect("valid request");
        assert!(!redirect_exc.should_block());
        assert!(redirect_exc.exception.is_some());
        assert!(redirect_exc.redirect.is_none());

        // 3. `$important` overrides normal blocking exceptions and retains redirect payload.
        let important_res = check_request_with_engine(
            &engine,
            "https://ads.example.com/important.js",
            "https://site.example.org/",
            "script",
            "GET",
        )
        .expect("valid request");
        assert!(important_res.should_block());
        assert!(important_res.important);
        assert!(important_res.exception.is_none());
        assert!(important_res
            .redirect
            .as_deref()
            .is_some_and(|r| r.starts_with("data:application/javascript;base64,")));

        // 4. Missing redirect resource: `$redirect=missing` still blocks (`redirect == None`),
        // `$redirect-rule=missing` neither blocks nor returns a redirect; neither panics.
        let missing_redirect = check_request_with_engine(
            &engine,
            "https://ads.example.com/missing.js",
            "https://site.example.org/",
            "script",
            "GET",
        )
        .expect("valid request");
        assert!(missing_redirect.should_block());
        assert!(missing_redirect.redirect.is_none());

        let missing_redirect_rule = check_request_with_engine(
            &engine,
            "https://ads.example.com/missing-rule.js",
            "https://site.example.org/",
            "script",
            "GET",
        )
        .expect("valid request");
        assert!(!missing_redirect_rule.should_block());
        assert!(missing_redirect_rule.redirect.is_none());

        // 5. Unmatched request returns no block, no exception, no redirect, and no rewritten URL.
        let unmatched = check_request_with_engine(
            &engine,
            "https://cdn.wikipedia.org/app.js",
            "https://www.wikipedia.org/",
            "script",
            "GET",
        )
        .expect("valid request");
        assert!(!unmatched.should_block());
        assert!(unmatched.filter.is_none());
        assert!(unmatched.exception.is_none());
        assert!(unmatched.redirect.is_none());
        assert!(unmatched.rewritten_url.is_none());
    }
}
