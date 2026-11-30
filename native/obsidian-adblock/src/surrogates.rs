use adblock::resources::{MimeType, PermissionMask, Resource, ResourceType};

pub(crate) const NOOP_JS_NAME: &str = "noopjs";
pub(crate) const NOOP_CSS_NAME: &str = "noopcss";
pub(crate) const NOOP_HTML_NAME: &str = "noophtml";
pub(crate) const NOOP_TXT_NAME: &str = "nooptxt";
pub(crate) const TRANSPARENT_GIF_NAME: &str = "1x1-transparent.gif";
pub(crate) const TRANSPARENT_PNG_NAME: &str = "2x2-transparent.png";

// Clean-room surrogate payloads encoded using standard Base64 (RFC 4648).
#[cfg(test)]
pub(crate) const NOOP_JS_RAW: &[u8] = b"(function(){})();";
#[cfg(test)]
pub(crate) const NOOP_CSS_RAW: &[u8] = b"/* noop */\n";
#[cfg(test)]
pub(crate) const NOOP_HTML_RAW: &[u8] =
    b"<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body></body></html>";
#[cfg(test)]
pub(crate) const NOOP_TXT_RAW: &[u8] = b"\n";

pub(crate) const NOOP_JS_BASE64: &str = "KGZ1bmN0aW9uKCl7fSkoKTs=";
pub(crate) const NOOP_CSS_BASE64: &str = "Lyogbm9vcCAqLwo=";
pub(crate) const NOOP_HTML_BASE64: &str =
    "PCFET0NUWVBFIGh0bWw+PGh0bWw+PGhlYWQ+PG1ldGEgY2hhcnNldD0idXRmLTgiPjwvaGVhZD48Ym9keT48L2JvZHk+PC9odG1sPg==";
pub(crate) const NOOP_TXT_BASE64: &str = "Cg==";
pub(crate) const TRANSPARENT_GIF_BASE64: &str =
    "R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAICRAEAOw==";
pub(crate) const TRANSPARENT_PNG_BASE64: &str =
    "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAC0lEQVR42mNgQAcAABIAAeRVjecAAAAASUVORK5CYII=";

/// Returns Obsidian's clean-room static surrogate resource catalog for `Engine::use_resources`.
pub(crate) fn surrogate_catalog() -> Vec<Resource> {
    vec![
        Resource {
            name: NOOP_JS_NAME.to_owned(),
            aliases: Vec::new(),
            kind: ResourceType::Mime(MimeType::ApplicationJavascript),
            content: NOOP_JS_BASE64.to_owned(),
            dependencies: Vec::new(),
            permission: PermissionMask::default(),
        },
        Resource {
            name: NOOP_CSS_NAME.to_owned(),
            aliases: Vec::new(),
            kind: ResourceType::Mime(MimeType::TextCss),
            content: NOOP_CSS_BASE64.to_owned(),
            dependencies: Vec::new(),
            permission: PermissionMask::default(),
        },
        Resource {
            name: NOOP_HTML_NAME.to_owned(),
            aliases: Vec::new(),
            kind: ResourceType::Mime(MimeType::TextHtml),
            content: NOOP_HTML_BASE64.to_owned(),
            dependencies: Vec::new(),
            permission: PermissionMask::default(),
        },
        Resource {
            name: NOOP_TXT_NAME.to_owned(),
            aliases: Vec::new(),
            kind: ResourceType::Mime(MimeType::TextPlain),
            content: NOOP_TXT_BASE64.to_owned(),
            dependencies: Vec::new(),
            permission: PermissionMask::default(),
        },
        Resource {
            name: TRANSPARENT_GIF_NAME.to_owned(),
            aliases: Vec::new(),
            kind: ResourceType::Mime(MimeType::ImageGif),
            content: TRANSPARENT_GIF_BASE64.to_owned(),
            dependencies: Vec::new(),
            permission: PermissionMask::default(),
        },
        Resource {
            name: TRANSPARENT_PNG_NAME.to_owned(),
            aliases: Vec::new(),
            kind: ResourceType::Mime(MimeType::ImagePng),
            content: TRANSPARENT_PNG_BASE64.to_owned(),
            dependencies: Vec::new(),
            permission: PermissionMask::default(),
        },
    ]
}

#[cfg(test)]
pub(crate) mod test_helpers {
    pub(crate) fn decode_standard_base64(input: &str) -> Result<Vec<u8>, String> {
        let bytes = input.as_bytes();
        if bytes.len() % 4 != 0 {
            return Err(format!("invalid base64 length: {}", bytes.len()));
        }
        let mut out = Vec::with_capacity((bytes.len() / 4) * 3);
        let val = |b: u8| -> Result<Option<u8>, String> {
            match b {
                b'A'..=b'Z' => Ok(Some(b - b'A')),
                b'a'..=b'z' => Ok(Some(b - b'a' + 26)),
                b'0'..=b'9' => Ok(Some(b - b'0' + 52)),
                b'+' => Ok(Some(62)),
                b'/' => Ok(Some(63)),
                b'=' => Ok(None),
                other => Err(format!("unexpected base64 byte: {other:#x}")),
            }
        };
        for chunk in bytes.chunks_exact(4) {
            let a = val(chunk[0])?.ok_or_else(|| "unexpected padding in byte 0".to_owned())?;
            let b = val(chunk[1])?.ok_or_else(|| "unexpected padding in byte 1".to_owned())?;
            let c = val(chunk[2])?;
            let d = val(chunk[3])?;
            out.push((a << 2) | (b >> 4));
            match (c, d) {
                (Some(c_val), Some(d_val)) => {
                    out.push((b << 4) | (c_val >> 2));
                    out.push((c_val << 6) | d_val);
                }
                (Some(c_val), None) => {
                    out.push((b << 4) | (c_val >> 2));
                }
                (None, None) => {}
                (None, Some(_)) => return Err("malformed base64 padding".to_owned()),
            }
        }
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::test_helpers::decode_standard_base64;
    use super::*;
    use adblock::resources::{InMemoryResourceStorage, ResourceStorage, ResourceStorageBackend};
    use std::collections::HashSet;

    #[test]
    fn catalog_contains_six_unique_valid_resources_with_default_permissions() {
        let catalog = surrogate_catalog();
        assert_eq!(catalog.len(), 6);

        let mut seen_identifiers = HashSet::new();
        let mut storage = InMemoryResourceStorage::default();
        for resource in &catalog {
            assert!(resource.kind.supports_redirect());
            assert!(resource.dependencies.is_empty());
            assert!(resource.aliases.is_empty());
            assert_eq!(resource.permission.to_bits(), 0);

            assert!(
                seen_identifiers.insert(resource.name.clone()),
                "duplicate canonical resource name: {}",
                resource.name
            );
            for alias in &resource.aliases {
                assert!(
                    seen_identifiers.insert(alias.clone()),
                    "duplicate alias collision: {alias}"
                );
            }

            storage
                .add_resource(resource.clone())
                .unwrap_or_else(|err| panic!("failed to add {}: {err:?}", resource.name));
        }

        // Direct storage lookup & missing resource handling
        for name in [
            NOOP_JS_NAME,
            NOOP_CSS_NAME,
            NOOP_HTML_NAME,
            NOOP_TXT_NAME,
            TRANSPARENT_GIF_NAME,
            TRANSPARENT_PNG_NAME,
        ] {
            assert!(storage.get_resource(name).is_some(), "missing {name}");
        }
        assert!(storage.get_resource("nonexistent-surrogate").is_none());

        let wrapper = ResourceStorage::from_backend(storage);
        assert!(wrapper.get_redirect_resource("nonexistent-surrogate").is_none());
    }

    #[test]
    fn textual_and_binary_payloads_decode_with_expected_content_and_signatures() {
        let storage = ResourceStorage::from_backend(InMemoryResourceStorage::from_resources(
            surrogate_catalog(),
        ));

        let expected_texts = [
            (NOOP_JS_NAME, "application/javascript", NOOP_JS_RAW),
            (NOOP_CSS_NAME, "text/css", NOOP_CSS_RAW),
            (NOOP_HTML_NAME, "text/html", NOOP_HTML_RAW),
            (NOOP_TXT_NAME, "text/plain", NOOP_TXT_RAW),
        ];
        for (name, mime, raw_bytes) in expected_texts {
            let data_uri = storage
                .get_redirect_resource(name)
                .unwrap_or_else(|| panic!("missing redirect URI for {name}"));
            let prefix = format!("data:{mime};base64,");
            let b64 = data_uri
                .strip_prefix(&prefix)
                .unwrap_or_else(|| panic!("unexpected URI prefix for {name}: {data_uri}"));
            let decoded = decode_standard_base64(b64).expect("valid base64");
            assert_eq!(decoded, raw_bytes);
            assert!(std::str::from_utf8(&decoded).is_ok(), "{name} must be UTF-8");
        }

        // Verify GIF89a 1x1 signature and trailer
        let gif_uri = storage
            .get_redirect_resource(TRANSPARENT_GIF_NAME)
            .expect("gif redirect URI");
        let gif_b64 = gif_uri
            .strip_prefix("data:image/gif;base64,")
            .expect("image/gif prefix");
        let gif_bytes = decode_standard_base64(gif_b64).expect("valid gif base64");
        assert!(gif_bytes.starts_with(b"GIF89a"));
        assert_eq!(u16::from_le_bytes([gif_bytes[6], gif_bytes[7]]), 1);
        assert_eq!(u16::from_le_bytes([gif_bytes[8], gif_bytes[9]]), 1);
        assert_eq!(gif_bytes.last(), Some(&0x3B));

        // Verify PNG 2x2 signature, IHDR dimensions (2x2 RGBA), and IEND chunk
        let png_uri = storage
            .get_redirect_resource(TRANSPARENT_PNG_NAME)
            .expect("png redirect URI");
        let png_b64 = png_uri
            .strip_prefix("data:image/png;base64,")
            .expect("image/png prefix");
        let png_bytes = decode_standard_base64(png_b64).expect("valid png base64");
        assert!(png_bytes.starts_with(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]));
        assert_eq!(&png_bytes[12..16], b"IHDR");
        assert_eq!(
            u32::from_be_bytes([png_bytes[16], png_bytes[17], png_bytes[18], png_bytes[19]]),
            2
        );
        assert_eq!(
            u32::from_be_bytes([png_bytes[20], png_bytes[21], png_bytes[22], png_bytes[23]]),
            2
        );
        assert_eq!(png_bytes[24], 8); // bit depth
        assert_eq!(png_bytes[25], 6); // RGBA
        assert!(png_bytes.ends_with(&[0x00, 0x00, 0x00, 0x00, b'I', b'E', b'N', b'D', 0xAE, 0x42, 0x60, 0x82]));
    }
}
