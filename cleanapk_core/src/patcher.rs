use crate::checksum::recalculate_checksums;
use crate::dex_parser::{read_u16_le, read_u32_le, DexHeader};

/// Configuration flags controlling which SDKs and packages are patched.
#[derive(Debug, Clone, Default)]
pub struct PatchConfig {
    pub block_admob: bool,
    pub block_unity_meta: bool,
    pub disable_firebase: bool,
    pub custom_prefixes: Vec<String>,
}

/// Summary returned after scanning and patching a single DEX buffer.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct PatchSummary {
    pub classes_scanned: u32,
    pub methods_patched: u32,
    pub methods_skipped: u32,
}

impl PatchSummary {
    pub fn to_json(&self) -> String {
        format!(
            r#"{{"classes_scanned":{},"methods_patched":{},"methods_skipped":{},"error":null}}"#,
            self.classes_scanned, self.methods_patched, self.methods_skipped
        )
    }
}

const TARGET_METHOD_NAMES: &[&str] = &[
    "loadAd",
    "loadAds",
    "load",
    "initialize",
    "init",
    "show",
    "showAd",
    "logEvent",
    "log",
    "recordException",
    "send",
    "track",
    "trackEvent",
    "fetch",
    "preload",
    "requestNewInterstitial",
    "setAnalyticsCollectionEnabled",
    "setCrashlyticsCollectionEnabled",
    "isLoaded",
    "isReady",
    "isInitialized",
    "isAdLoaded",
    "isAdInvalidated",
    "canShow",
];

fn normalize_descriptor_prefix(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    if trimmed.starts_with('L') {
        Some(trimmed.to_string())
    } else {
        Some(format!("L{}", trimmed.replace('.', "/")))
    }
}

fn is_target_class(descriptor: &str, config: &PatchConfig, custom_norm: &[String]) -> bool {
    if config.block_admob && descriptor.starts_with("Lcom/google/android/gms/ads/") {
        return true;
    }
    if config.block_unity_meta
        && (descriptor.starts_with("Lcom/unity3d/ads/")
            || descriptor.starts_with("Lcom/facebook/ads/"))
    {
        return true;
    }
    if config.disable_firebase
        && (descriptor.starts_with("Lcom/google/firebase/analytics/")
            || descriptor.starts_with("Lcom/google/firebase/crashlytics/"))
    {
        return true;
    }
    custom_norm
        .iter()
        .any(|prefix| descriptor.starts_with(prefix.as_str()))
}

fn is_target_method(method_name: &str, is_custom_match: bool) -> bool {
    if method_name == "<init>" || method_name == "<clinit>" {
        return false;
    }
    if is_custom_match {
        // For custom prefixes, patch target methods or general non-Object-override methods.
        return !matches!(method_name, "equals" | "hashCode" | "toString" | "clone" | "finalize");
    }
    TARGET_METHOD_NAMES.contains(&method_name)
}

/// Scans and patches a `.dex` buffer in place, updating SHA-1 and Adler-32 headers if modified.
pub fn patch_dex_in_place(dex: &mut [u8], config: &PatchConfig) -> Result<PatchSummary, String> {
    let header = DexHeader::parse(dex)?;
    let custom_norm: Vec<String> = config
        .custom_prefixes
        .iter()
        .filter_map(|p| normalize_descriptor_prefix(p))
        .collect();

    let mut summary = PatchSummary::default();

    for class_def_idx in 0..header.class_defs_size {
        let class_def = header.get_class_def(dex, class_def_idx)?;
        summary.classes_scanned += 1;

        if class_def.class_data_off == 0 {
            continue;
        }

        let class_desc = header.get_type_descriptor(dex, class_def.class_idx)?;
        if !is_target_class(class_desc, config, &custom_norm) {
            continue;
        }

        let is_custom_match = custom_norm
            .iter()
            .any(|prefix| class_desc.starts_with(prefix.as_str()));

        let methods = header.parse_class_methods(dex, class_def.class_data_off)?;
        for enc_method in methods {
            let method_id = header.get_method_id(dex, enc_method.method_idx)?;
            let method_name = header.get_string(dex, method_id.name_idx)?;

            if !is_target_method(method_name, is_custom_match) {
                continue;
            }

            if enc_method.code_off == 0 {
                summary.methods_skipped += 1;
                continue;
            }

            let ret_type_idx =
                header.get_proto_return_type_idx(dex, method_id.proto_idx as u32)?;
            let ret_desc = header.get_type_descriptor(dex, ret_type_idx)?;

            let code_off = enc_method.code_off as usize;
            let registers_size = read_u16_le(dex, code_off)?;
            let insns_size = read_u32_le(dex, code_off + 12)?;
            let insns_off = code_off
                .checked_add(16)
                .ok_or_else(|| "code_item insns offset overflow".to_string())?;
            let insns_byte_len = (insns_size as usize)
                .checked_mul(2)
                .ok_or_else(|| "insns_size byte length overflow".to_string())?;

            if insns_off
                .checked_add(insns_byte_len)
                .map_or(true, |end| end > header.file_size as usize)
            {
                summary.methods_skipped += 1;
                continue;
            }

            match ret_desc {
                "V" => {
                    if insns_size >= 1 {
                        // Dalvik return-void (0x0e00 in big-endian display, [0x0e, 0x00] LE).
                        dex[insns_off] = 0x0e;
                        dex[insns_off + 1] = 0x00;
                        summary.methods_patched += 1;
                    } else {
                        summary.methods_skipped += 1;
                    }
                }
                "Z" => {
                    if registers_size >= 1 && insns_size >= 2 {
                        // Dalvik const/4 v0, 0x0 (0x1200) + return v0 (0x0f00).
                        dex[insns_off] = 0x12;
                        dex[insns_off + 1] = 0x00;
                        dex[insns_off + 2] = 0x0f;
                        dex[insns_off + 3] = 0x00;
                        summary.methods_patched += 1;
                    } else {
                        summary.methods_skipped += 1;
                    }
                }
                _ => {
                    summary.methods_skipped += 1;
                }
            }
        }
    }

    if summary.methods_patched > 0 {
        recalculate_checksums(dex, header.file_size as usize)?;
    }

    Ok(summary)
}

#[cfg(test)]
mod tests {
    use super::*;
    use sha1::{Digest, Sha1};

    /// Helper to encode a `u32` as ULEB128.
    fn push_uleb128(out: &mut Vec<u8>, mut val: u32) {
        loop {
            let mut byte = (val & 0x7f) as u8;
            val >>= 7;
            if val != 0 {
                byte |= 0x80;
            }
            out.push(byte);
            if val == 0 {
                break;
            }
        }
    }

    /// Builds a minimal valid DEX binary buffer with:
    /// - Class 0: `Lcom/google/android/gms/ads/AdView;`
    ///   - `loadAd()V` (registers=1, insns_size=2) -> should be patched to `return-void`
    /// - Class 1: `Lcom/unity3d/ads/UnityAds;`
    ///   - `isLoaded()Z` (registers=1, insns_size=3) -> should be patched to `const/4 v0, 0; return v0`
    ///   - `isReady()Z` (registers=0, insns_size=1) -> insufficient bounds, should be skipped!
    fn build_test_dex() -> (Vec<u8>, usize, usize, usize) {
        // Strings:
        // 0: "Lcom/google/android/gms/ads/AdView;"
        // 1: "Lcom/unity3d/ads/UnityAds;"
        // 2: "V"
        // 3: "Z"
        // 4: "loadAd"
        // 5: "isLoaded"
        // 6: "isReady"
        let strings = [
            "Lcom/google/android/gms/ads/AdView;",
            "Lcom/unity3d/ads/UnityAds;",
            "V",
            "Z",
            "loadAd",
            "isLoaded",
            "isReady",
        ];

        // Types: 0->str0, 1->str1, 2->str2 (V), 3->str3 (Z)
        let types: [u32; 4] = [0, 1, 2, 3];

        // Protos:
        // 0: ()V -> shorty=2, return_type=2 (V), params=0
        // 1: ()Z -> shorty=3, return_type=3 (Z), params=0
        let protos: [(u32, u32, u32); 2] = [(2, 2, 0), (3, 3, 0)];

        // Methods:
        // 0: class=0 (AdView), proto=0 (V), name=4 ("loadAd")
        // 1: class=1 (UnityAds), proto=1 (Z), name=5 ("isLoaded")
        // 2: class=1 (UnityAds), proto=1 (Z), name=6 ("isReady")
        let methods: [(u16, u16, u32); 3] = [(0, 0, 4), (1, 1, 5), (1, 1, 6)];

        let mut buf = vec![0u8; 0x70];

        // Magic + endian
        buf[0x00..0x08].copy_from_slice(b"dex\n035\0");
        buf[0x24..0x28].copy_from_slice(&(0x70u32).to_le_bytes());
        buf[0x28..0x2C].copy_from_slice(&(0x1234_5678u32).to_le_bytes());

        // 1. string_ids table
        let string_ids_off = buf.len() as u32;
        buf.resize(buf.len() + strings.len() * 4, 0);

        // 2. type_ids table
        let type_ids_off = buf.len() as u32;
        for t in &types {
            buf.extend_from_slice(&t.to_le_bytes());
        }

        // 3. proto_ids table
        let proto_ids_off = buf.len() as u32;
        for (shorty, ret, params) in &protos {
            buf.extend_from_slice(&shorty.to_le_bytes());
            buf.extend_from_slice(&ret.to_le_bytes());
            buf.extend_from_slice(&params.to_le_bytes());
        }

        // 4. method_ids table
        let method_ids_off = buf.len() as u32;
        for (cls, proto, name) in &methods {
            buf.extend_from_slice(&cls.to_le_bytes());
            buf.extend_from_slice(&proto.to_le_bytes());
            buf.extend_from_slice(&name.to_le_bytes());
        }

        // 5. class_defs table (2 classes, 32 bytes each)
        let class_defs_off = buf.len() as u32;
        buf.resize(buf.len() + 2 * 32, 0);

        // 6. string_data_items
        for (i, s) in strings.iter().enumerate() {
            let off = buf.len() as u32;
            let idx_off = string_ids_off as usize + i * 4;
            buf[idx_off..idx_off + 4].copy_from_slice(&off.to_le_bytes());
            push_uleb128(&mut buf, s.len() as u32);
            buf.extend_from_slice(s.as_bytes());
            buf.push(0);
        }

        // Align to 4 bytes for code_items
        while buf.len() % 4 != 0 {
            buf.push(0);
        }

        // 7. code_items
        // code_item 0: loadAd()V (registers=1, insns_size=2)
        let code0_off = buf.len() as u32;
        buf.extend_from_slice(&1u16.to_le_bytes()); // registers_size
        buf.extend_from_slice(&1u16.to_le_bytes()); // ins_size
        buf.extend_from_slice(&0u16.to_le_bytes()); // outs_size
        buf.extend_from_slice(&0u16.to_le_bytes()); // tries_size
        buf.extend_from_slice(&0u32.to_le_bytes()); // debug_info_off
        buf.extend_from_slice(&2u32.to_le_bytes()); // insns_size
        let code0_insns_off = buf.len();
        buf.extend_from_slice(&[0x01, 0x02, 0x0e, 0x00]); // dummy + return-void

        // code_item 1: isLoaded()Z (registers=1, insns_size=3)
        let code1_off = buf.len() as u32;
        buf.extend_from_slice(&1u16.to_le_bytes()); // registers_size
        buf.extend_from_slice(&1u16.to_le_bytes()); // ins_size
        buf.extend_from_slice(&0u16.to_le_bytes()); // outs_size
        buf.extend_from_slice(&0u16.to_le_bytes()); // tries_size
        buf.extend_from_slice(&0u32.to_le_bytes()); // debug_info_off
        buf.extend_from_slice(&3u32.to_le_bytes()); // insns_size
        let code1_insns_off = buf.len();
        buf.extend_from_slice(&[0x12, 0x10, 0x0f, 0x00, 0x00, 0x00]); // const/4 v0, 1; return v0

        // code_item 2: isReady()Z (registers=0, insns_size=1) -> TOO SMALL, must skip!
        let code2_off = buf.len() as u32;
        buf.extend_from_slice(&0u16.to_le_bytes()); // registers_size = 0
        buf.extend_from_slice(&0u16.to_le_bytes()); // ins_size
        buf.extend_from_slice(&0u16.to_le_bytes()); // outs_size
        buf.extend_from_slice(&0u16.to_le_bytes()); // tries_size
        buf.extend_from_slice(&0u32.to_le_bytes()); // debug_info_off
        buf.extend_from_slice(&1u32.to_le_bytes()); // insns_size = 1
        let code2_insns_off = buf.len();
        buf.extend_from_slice(&[0xaa, 0xbb]);

        // 8. class_data_items
        // class 0 (AdView): 1 virtual method (method_idx=0, code0_off)
        let class_data0_off = buf.len() as u32;
        push_uleb128(&mut buf, 0); // static_fields
        push_uleb128(&mut buf, 0); // instance_fields
        push_uleb128(&mut buf, 0); // direct_methods
        push_uleb128(&mut buf, 1); // virtual_methods
        push_uleb128(&mut buf, 0); // method_idx_diff = 0
        push_uleb128(&mut buf, 1); // access_flags = PUBLIC
        push_uleb128(&mut buf, code0_off);

        // class 1 (UnityAds): 2 virtual methods (method_idx=1, code1_off; method_idx=2, code2_off)
        let class_data1_off = buf.len() as u32;
        push_uleb128(&mut buf, 0); // static_fields
        push_uleb128(&mut buf, 0); // instance_fields
        push_uleb128(&mut buf, 0); // direct_methods
        push_uleb128(&mut buf, 2); // virtual_methods
        push_uleb128(&mut buf, 1); // method_idx_diff = 1 -> idx 1
        push_uleb128(&mut buf, 1); // access_flags
        push_uleb128(&mut buf, code1_off);
        push_uleb128(&mut buf, 1); // method_idx_diff = 1 -> idx 2
        push_uleb128(&mut buf, 1); // access_flags
        push_uleb128(&mut buf, code2_off);

        // Populate class_defs
        let cd0 = class_defs_off as usize;
        buf[cd0..cd0 + 4].copy_from_slice(&0u32.to_le_bytes()); // class_idx = 0
        buf[cd0 + 24..cd0 + 28].copy_from_slice(&class_data0_off.to_le_bytes());

        let cd1 = cd0 + 32;
        buf[cd1..cd1 + 4].copy_from_slice(&1u32.to_le_bytes()); // class_idx = 1
        buf[cd1 + 24..cd1 + 28].copy_from_slice(&class_data1_off.to_le_bytes());

        // Populate header sizes & offsets
        let file_size = buf.len() as u32;
        buf[0x20..0x24].copy_from_slice(&file_size.to_le_bytes());
        buf[0x38..0x3C].copy_from_slice(&(strings.len() as u32).to_le_bytes());
        buf[0x3C..0x40].copy_from_slice(&string_ids_off.to_le_bytes());
        buf[0x40..0x44].copy_from_slice(&(types.len() as u32).to_le_bytes());
        buf[0x44..0x48].copy_from_slice(&type_ids_off.to_le_bytes());
        buf[0x48..0x4C].copy_from_slice(&(protos.len() as u32).to_le_bytes());
        buf[0x4C..0x50].copy_from_slice(&proto_ids_off.to_le_bytes());
        buf[0x58..0x5C].copy_from_slice(&(methods.len() as u32).to_le_bytes());
        buf[0x5C..0x60].copy_from_slice(&method_ids_off.to_le_bytes());
        buf[0x60..0x64].copy_from_slice(&2u32.to_le_bytes());
        buf[0x64..0x68].copy_from_slice(&class_defs_off.to_le_bytes());

        recalculate_checksums(&mut buf, file_size as usize).unwrap();
        (buf, code0_insns_off, code1_insns_off, code2_insns_off)
    }

    #[test]
    fn test_patch_opcodes_bounds_and_checksums() {
        let (mut dex, code0_off, code1_off, code2_off) = build_test_dex();
        let config = PatchConfig {
            block_admob: true,
            block_unity_meta: true,
            disable_firebase: false,
            custom_prefixes: vec![],
        };

        let summary = patch_dex_in_place(&mut dex, &config).expect("patch should succeed");
        assert_eq!(summary.classes_scanned, 2);
        assert_eq!(summary.methods_patched, 2);
        assert_eq!(summary.methods_skipped, 1);

        // Verify void method patched to return-void (0x0e, 0x00)
        assert_eq!(&dex[code0_off..code0_off + 2], &[0x0e, 0x00]);

        // Verify boolean method patched to const/4 v0, 0x0 (0x12, 0x00) + return v0 (0x0f, 0x00)
        assert_eq!(&dex[code1_off..code1_off + 4], &[0x12, 0x00, 0x0f, 0x00]);

        // Verify out-of-bounds boolean method was NOT modified
        assert_eq!(&dex[code2_off..code2_off + 2], &[0xaa, 0xbb]);

        // Verify SHA-1 and Adler-32 header fields were updated accurately
        let mut hasher = Sha1::new();
        hasher.update(&dex[0x20..]);
        let expected_sha1 = hasher.finalize();
        assert_eq!(&dex[0x0C..0x20], expected_sha1.as_slice());

        let expected_adler = adler::adler32_slice(&dex[0x0C..]);
        let actual_adler = u32::from_le_bytes(dex[0x08..0x0C].try_into().unwrap());
        assert_eq!(actual_adler, expected_adler);
    }

    #[test]
    fn test_disabled_flags_do_not_patch() {
        let (mut dex, code0_off, code1_off, _) = build_test_dex();
        let orig_sha1 = dex[0x0C..0x20].to_vec();

        let config = PatchConfig::default();
        let summary = patch_dex_in_place(&mut dex, &config).expect("scan should succeed");
        assert_eq!(summary.classes_scanned, 2);
        assert_eq!(summary.methods_patched, 0);
        assert_eq!(summary.methods_skipped, 0);
        assert_eq!(&dex[code0_off..code0_off + 2], &[0x01, 0x02]);
        assert_eq!(&dex[code1_off..code1_off + 2], &[0x12, 0x10]);
        assert_eq!(&dex[0x0C..0x20], orig_sha1.as_slice());
    }

    #[test]
    fn test_custom_prefix_filter() {
        let (mut dex, code0_off, _, _) = build_test_dex();
        let config = PatchConfig {
            block_admob: false,
            block_unity_meta: false,
            disable_firebase: false,
            custom_prefixes: vec!["com.google.android.gms.ads.".to_string()],
        };
        let summary = patch_dex_in_place(&mut dex, &config).expect("patch should succeed");
        assert_eq!(summary.methods_patched, 1);
        assert_eq!(&dex[code0_off..code0_off + 2], &[0x0e, 0x00]);
    }
}
