use std::collections::HashSet;

use crate::checksum::recalculate_checksums;
use crate::dex_parser::{read_u16_le, read_u32_le, DexHeader};

/// Configuration flags controlling which SDKs, manifest/bytecode features are patched.
#[derive(Debug, Clone, Default)]
pub struct PatchConfig {
    pub block_admob: bool,
    pub block_unity_meta: bool,
    pub block_other_ads: bool,
    pub block_attribution: bool,
    pub disable_firebase: bool,
    pub bypass_flag_secure: bool,
    pub custom_prefixes: Vec<String>,
}

/// Summary returned after scanning and patching a single DEX buffer.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PatchSummary {
    pub classes_scanned: u32,
    pub methods_patched: u32,
    pub methods_skipped: u32,
    pub patched_methods: Vec<String>,
}

fn escape_json(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c => out.push(c),
        }
    }
    out
}

impl PatchSummary {
    pub fn to_json(&self) -> String {
        let methods_json: Vec<String> = self
            .patched_methods
            .iter()
            .map(|m| format!("\"{}\"", escape_json(m)))
            .collect();
        format!(
            r#"{{"classes_scanned":{},"methods_patched":{},"methods_skipped":{},"patched_methods":[{}],"error":null}}"#,
            self.classes_scanned,
            self.methods_patched,
            self.methods_skipped,
            methods_json.join(",")
        )
    }
}

const ACC_STATIC: u32 = 0x0008;
const FLAG_SECURE_CONST: u16 = 0x2000;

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
    "start",
    "setEnabled",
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

fn format_readable_method(class_desc: &str, method_name: &str) -> String {
    let readable_class = class_desc
        .strip_prefix('L')
        .unwrap_or(class_desc)
        .strip_suffix(';')
        .unwrap_or(class_desc)
        .replace('/', ".");
    format!("{readable_class}.{method_name}")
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
    if config.block_other_ads
        && (descriptor.starts_with("Lcom/applovin/")
            || descriptor.starts_with("Lcom/ironsource/")
            || descriptor.starts_with("Lcom/bytedance/sdk/openadsdk/")
            || descriptor.starts_with("Lcom/vungle/")
            || descriptor.starts_with("Lcom/mbridge/"))
    {
        return true;
    }
    if config.block_attribution
        && (descriptor.starts_with("Lcom/appsflyer/")
            || descriptor.starts_with("Lcom/mixpanel/")
            || descriptor.starts_with("Lcom/adjust/sdk/"))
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

fn is_target_method(method_name: &str, is_custom_match: bool, is_builder_method: bool) -> bool {
    if method_name == "<init>" || method_name == "<clinit>" {
        return false;
    }
    if is_builder_method || is_custom_match {
        return !matches!(method_name, "equals" | "hashCode" | "toString" | "clone" | "finalize");
    }
    TARGET_METHOD_NAMES.contains(&method_name)
}

/// Collects `method_idx` values for `Landroid/view/Window;->setFlags` and `addFlags`.
fn find_window_flag_methods(dex: &[u8], header: &DexHeader) -> HashSet<u16> {
    let mut set = HashSet::new();
    for idx in 0..header.method_ids_size {
        if let Ok(mid) = header.get_method_id(dex, idx) {
            if let Ok(cls) = header.get_type_descriptor(dex, mid.class_idx as u32) {
                if cls == "Landroid/view/Window;" {
                    if let Ok(name) = header.get_string(dex, mid.name_idx) {
                        if name == "setFlags" || name == "addFlags" {
                            if let Ok(idx_u16) = u16::try_from(idx) {
                                set.insert(idx_u16);
                            }
                        }
                    }
                }
            }
        }
    }
    set
}

/// Scans a method's `insns` for `invoke-virtual` (`0x6e`, 3 code units) targeting `Window.setFlags`/`addFlags`
/// preceded within 6 code units by `0x2000` (`FLAG_SECURE`), replacing the `invoke-virtual` with `nop` (`0x0000`).
fn patch_flag_secure_in_method(
    dex: &mut [u8],
    insns_off: usize,
    insns_size: usize,
    window_flag_methods: &HashSet<u16>,
) -> bool {
    if insns_size < 5 || window_flag_methods.is_empty() {
        return false;
    }

    let mut modified = false;
    let mut i = 0usize;
    while i + 2 < insns_size {
        let unit0 = read_u16_le(dex, insns_off + i * 2).unwrap_or(0);
        let opcode = (unit0 & 0x00ff) as u8;
        if opcode == 0x6e {
            // invoke-virtual {vC..vG}, method@BBBB (3 code units)
            let method_ref = read_u16_le(dex, insns_off + (i + 1) * 2).unwrap_or(u16::MAX);
            if window_flag_methods.contains(&method_ref) {
                let lookback_start = i.saturating_sub(6);
                let mut found_flag_secure = false;
                for j in lookback_start..i {
                    let prev_unit = read_u16_le(dex, insns_off + j * 2).unwrap_or(0);
                    let prev_op = (prev_unit & 0x00ff) as u8;
                    // const/16 (0x13) or const (0x14) loading 0x2000
                    if (prev_op == 0x13 || prev_op == 0x14) && j + 1 < i {
                        let imm_lo = read_u16_le(dex, insns_off + (j + 1) * 2).unwrap_or(0);
                        if imm_lo == FLAG_SECURE_CONST {
                            found_flag_secure = true;
                            break;
                        }
                    }
                }
                if found_flag_secure {
                    // Replace 3 code units (6 bytes) with Dalvik nop (0x0000).
                    for k in 0..6 {
                        dex[insns_off + i * 2 + k] = 0x00;
                    }
                    modified = true;
                    i += 3;
                    continue;
                }
            }
        }
        i += 1;
    }
    modified
}

/// Scans and patches a `.dex` buffer in place, updating SHA-1 and Adler-32 headers if modified.
pub fn patch_dex_in_place(dex: &mut [u8], config: &PatchConfig) -> Result<PatchSummary, String> {
    let header = DexHeader::parse(dex)?;
    let custom_norm: Vec<String> = config
        .custom_prefixes
        .iter()
        .filter_map(|p| normalize_descriptor_prefix(p))
        .collect();

    let window_flag_methods = if config.bypass_flag_secure {
        find_window_flag_methods(dex, &header)
    } else {
        HashSet::new()
    };

    let mut summary = PatchSummary::default();

    for class_def_idx in 0..header.class_defs_size {
        let class_def = header.get_class_def(dex, class_def_idx)?;
        summary.classes_scanned += 1;

        if class_def.class_data_off == 0 {
            continue;
        }

        let class_desc = header.get_type_descriptor(dex, class_def.class_idx)?.to_string();
        let is_target_sdk = is_target_class(&class_desc, config, &custom_norm);
        if !is_target_sdk && window_flag_methods.is_empty() {
            continue;
        }

        let is_custom_match = custom_norm
            .iter()
            .any(|prefix| class_desc.starts_with(prefix.as_str()));

        let methods = header.parse_class_methods(dex, class_def.class_data_off)?;
        for enc_method in methods {
            if enc_method.code_off == 0 {
                if is_target_sdk {
                    summary.methods_skipped += 1;
                }
                continue;
            }

            let method_id = header.get_method_id(dex, enc_method.method_idx)?;
            let method_name = header.get_string(dex, method_id.name_idx)?.to_string();

            let code_off = enc_method.code_off as usize;
            let registers_size = read_u16_le(dex, code_off)?;
            let ins_size = read_u16_le(dex, code_off + 2)?;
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
                if is_target_sdk {
                    summary.methods_skipped += 1;
                }
                continue;
            }

            // Optional FLAG_SECURE bypass across all classes
            if !window_flag_methods.is_empty()
                && patch_flag_secure_in_method(
                    dex,
                    insns_off,
                    insns_size as usize,
                    &window_flag_methods,
                )
            {
                summary.methods_patched += 1;
                summary.patched_methods.push(format!(
                    "{} [FLAG_SECURE]",
                    format_readable_method(&class_desc, &method_name)
                ));
            }

            if !is_target_sdk {
                continue;
            }

            let ret_type_idx =
                header.get_proto_return_type_idx(dex, method_id.proto_idx as u32)?;
            let ret_desc = header.get_type_descriptor(dex, ret_type_idx)?;
            let is_non_static = (enc_method.access_flags & ACC_STATIC) == 0;
            let is_builder_method =
                is_non_static && ret_desc == class_desc && class_desc.ends_with("Builder;");

            if !is_target_method(&method_name, is_custom_match, is_builder_method) {
                continue;
            }

            if is_builder_method {
                if insns_size >= 1 && registers_size >= ins_size && ins_size >= 1 {
                    let p0_reg = registers_size - ins_size;
                    if p0_reg <= 0xFF {
                        // Dalvik return-object p0 (0x1100 | p0_reg<<8 -> [0x11, p0_reg]).
                        dex[insns_off] = 0x11;
                        dex[insns_off + 1] = p0_reg as u8;
                        summary.methods_patched += 1;
                        summary.patched_methods.push(format!(
                            "{} [Builder]",
                            format_readable_method(&class_desc, &method_name)
                        ));
                    } else {
                        summary.methods_skipped += 1;
                    }
                } else {
                    summary.methods_skipped += 1;
                }
                continue;
            }

            match ret_desc {
                "V" => {
                    if insns_size >= 1 {
                        // Dalvik return-void (0x0e00 in big-endian display, [0x0e, 0x00] LE).
                        dex[insns_off] = 0x0e;
                        dex[insns_off + 1] = 0x00;
                        summary.methods_patched += 1;
                        summary
                            .patched_methods
                            .push(format_readable_method(&class_desc, &method_name));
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
                        summary
                            .patched_methods
                            .push(format_readable_method(&class_desc, &method_name));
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
    /// - Class 0: `Lcom/google/android/gms/ads/AdView;` -> `loadAd()V`
    /// - Class 1: `Lcom/unity3d/ads/UnityAds;` -> `isLoaded()Z`, `isReady()Z` (too small)
    /// - Class 2: `Lcom/applovin/sdk/AppLovinSdk;` -> `initialize()V`
    /// - Class 3: `Lcom/appsflyer/AppsFlyerLib;` -> `start()V`
    /// - Class 4: `Lcom/google/android/gms/ads/AdRequest$Builder;` -> `addTestDevice()L...Builder;`
    /// - Class 5: `Lcom/example/SecureActivity;` -> `onCreate()V` calling `Window.setFlags` with `0x2000`
    /// - Class 6: `Landroid/view/Window;` (type-only / method ref target)
    fn build_test_dex() -> (Vec<u8>, usize, usize, usize, usize, usize, usize, usize) {
        let strings = [
            "Lcom/google/android/gms/ads/AdView;",          // 0
            "Lcom/unity3d/ads/UnityAds;",                   // 1
            "Lcom/applovin/sdk/AppLovinSdk;",               // 2
            "Lcom/appsflyer/AppsFlyerLib;",                 // 3
            "Lcom/google/android/gms/ads/AdRequest$Builder;", // 4
            "Lcom/example/SecureActivity;",                 // 5
            "Landroid/view/Window;",                        // 6
            "V",                                            // 7
            "Z",                                            // 8
            "loadAd",                                       // 9
            "isLoaded",                                     // 10
            "isReady",                                      // 11
            "initialize",                                   // 12
            "start",                                        // 13
            "addTestDevice",                                // 14
            "onCreate",                                     // 15
            "setFlags",                                     // 16
        ];

        // Types: 0..6 classes, 7=V, 8=Z
        let types: [u32; 9] = [0, 1, 2, 3, 4, 5, 6, 7, 8];

        // Protos: 0=()V, 1=()Z, 2=()L...Builder;
        let protos: [(u32, u32, u32); 3] = [(7, 7, 0), (8, 8, 0), (4, 4, 0)];

        // Methods:
        // 0: AdView.loadAd()V
        // 1: UnityAds.isLoaded()Z
        // 2: UnityAds.isReady()Z
        // 3: AppLovinSdk.initialize()V
        // 4: AppsFlyerLib.start()V
        // 5: AdRequest$Builder.addTestDevice()Builder
        // 6: SecureActivity.onCreate()V
        // 7: Window.setFlags()V
        let methods: [(u16, u16, u32); 8] = [
            (0, 0, 9),
            (1, 1, 10),
            (1, 1, 11),
            (2, 0, 12),
            (3, 0, 13),
            (4, 2, 14),
            (5, 0, 15),
            (6, 0, 16),
        ];

        let mut buf = vec![0u8; 0x70];
        buf[0x00..0x08].copy_from_slice(b"dex\n035\0");
        buf[0x24..0x28].copy_from_slice(&(0x70u32).to_le_bytes());
        buf[0x28..0x2C].copy_from_slice(&(0x1234_5678u32).to_le_bytes());

        let string_ids_off = buf.len() as u32;
        buf.resize(buf.len() + strings.len() * 4, 0);

        let type_ids_off = buf.len() as u32;
        for t in &types {
            buf.extend_from_slice(&t.to_le_bytes());
        }

        let proto_ids_off = buf.len() as u32;
        for (shorty, ret, params) in &protos {
            buf.extend_from_slice(&shorty.to_le_bytes());
            buf.extend_from_slice(&ret.to_le_bytes());
            buf.extend_from_slice(&params.to_le_bytes());
        }

        let method_ids_off = buf.len() as u32;
        for (cls, proto, name) in &methods {
            buf.extend_from_slice(&cls.to_le_bytes());
            buf.extend_from_slice(&proto.to_le_bytes());
            buf.extend_from_slice(&name.to_le_bytes());
        }

        let class_defs_off = buf.len() as u32;
        buf.resize(buf.len() + 6 * 32, 0);

        for (i, s) in strings.iter().enumerate() {
            let off = buf.len() as u32;
            let idx_off = string_ids_off as usize + i * 4;
            buf[idx_off..idx_off + 4].copy_from_slice(&off.to_le_bytes());
            push_uleb128(&mut buf, s.len() as u32);
            buf.extend_from_slice(s.as_bytes());
            buf.push(0);
        }

        while buf.len() % 4 != 0 {
            buf.push(0);
        }

        let mut push_code = |regs: u16, ins: u16, insns: &[u8]| -> (u32, usize) {
            let off = buf.len() as u32;
            buf.extend_from_slice(&regs.to_le_bytes());
            buf.extend_from_slice(&ins.to_le_bytes());
            buf.extend_from_slice(&0u16.to_le_bytes());
            buf.extend_from_slice(&0u16.to_le_bytes());
            buf.extend_from_slice(&0u32.to_le_bytes());
            buf.extend_from_slice(&((insns.len() / 2) as u32).to_le_bytes());
            let insns_off = buf.len();
            buf.extend_from_slice(insns);
            while buf.len() % 4 != 0 {
                buf.push(0);
            }
            (off, insns_off)
        };

        let (code0_off, code0_insns_off) = push_code(1, 1, &[0x01, 0x02, 0x0e, 0x00]);
        let (code1_off, code1_insns_off) = push_code(1, 1, &[0x12, 0x10, 0x0f, 0x00, 0x00, 0x00]);
        let (code2_off, code2_insns_off) = push_code(0, 0, &[0xaa, 0xbb]);
        let (code3_off, code3_insns_off) = push_code(1, 1, &[0x01, 0x02, 0x0e, 0x00]);
        let (code4_off, code4_insns_off) = push_code(1, 1, &[0x01, 0x02, 0x0e, 0x00]);
        // Builder: regs=3, ins=1 -> p0 = v2
        let (code5_off, code5_insns_off) = push_code(3, 1, &[0x01, 0x02, 0x11, 0x00]);
        // SecureActivity: const/16 v0, 0x2000 (0x13, 0x00, 0x00, 0x20) + invoke-virtual method@7 (0x6e, 0x30, 0x07, 0x00, 0x00, 0x00) + return-void
        let (code6_off, code6_insns_off) = push_code(
            4,
            1,
            &[0x13, 0x00, 0x00, 0x20, 0x6e, 0x30, 0x07, 0x00, 0x00, 0x00, 0x0e, 0x00],
        );

        let mut push_class_data = |methods_list: &[(u32, u32)]| -> u32 {
            let off = buf.len() as u32;
            push_uleb128(&mut buf, 0);
            push_uleb128(&mut buf, 0);
            push_uleb128(&mut buf, 0);
            push_uleb128(&mut buf, methods_list.len() as u32);
            let mut prev = 0u32;
            for &(m_idx, c_off) in methods_list {
                push_uleb128(&mut buf, m_idx - prev);
                prev = m_idx;
                push_uleb128(&mut buf, 1); // non-static PUBLIC
                push_uleb128(&mut buf, c_off);
            }
            off
        };

        let cd0_data = push_class_data(&[(0, code0_off)]);
        let cd1_data = push_class_data(&[(1, code1_off), (2, code2_off)]);
        let cd2_data = push_class_data(&[(3, code3_off)]);
        let cd3_data = push_class_data(&[(4, code4_off)]);
        let cd4_data = push_class_data(&[(5, code5_off)]);
        let cd5_data = push_class_data(&[(6, code6_off)]);

        for (i, data_off) in [cd0_data, cd1_data, cd2_data, cd3_data, cd4_data, cd5_data]
            .iter()
            .enumerate()
        {
            let cd = class_defs_off as usize + i * 32;
            buf[cd..cd + 4].copy_from_slice(&(i as u32).to_le_bytes());
            buf[cd + 24..cd + 28].copy_from_slice(&data_off.to_le_bytes());
        }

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
        buf[0x60..0x64].copy_from_slice(&6u32.to_le_bytes());
        buf[0x64..0x68].copy_from_slice(&class_defs_off.to_le_bytes());

        recalculate_checksums(&mut buf, file_size as usize).unwrap();
        (
            buf,
            code0_insns_off,
            code1_insns_off,
            code2_insns_off,
            code3_insns_off,
            code4_insns_off,
            code5_insns_off,
            code6_insns_off,
        )
    }

    #[test]
    fn test_patch_opcodes_builder_bounds_and_checksums() {
        let (mut dex, code0_off, code1_off, code2_off, code3_off, code4_off, code5_off, _) =
            build_test_dex();
        let config = PatchConfig {
            block_admob: true,
            block_unity_meta: true,
            block_other_ads: false,
            block_attribution: false,
            disable_firebase: false,
            bypass_flag_secure: false,
            custom_prefixes: vec![],
        };

        let summary = patch_dex_in_place(&mut dex, &config).expect("patch should succeed");
        assert_eq!(summary.classes_scanned, 6);
        assert_eq!(summary.methods_patched, 3);
        assert_eq!(summary.methods_skipped, 1);

        // void -> return-void
        assert_eq!(&dex[code0_off..code0_off + 2], &[0x0e, 0x00]);
        // boolean -> const/4 v0, 0 + return v0
        assert_eq!(&dex[code1_off..code1_off + 4], &[0x12, 0x00, 0x0f, 0x00]);
        // too small -> untouched
        assert_eq!(&dex[code2_off..code2_off + 2], &[0xaa, 0xbb]);
        // disabled rules -> untouched
        assert_eq!(&dex[code3_off..code3_off + 2], &[0x01, 0x02]);
        assert_eq!(&dex[code4_off..code4_off + 2], &[0x01, 0x02]);
        // Builder (regs=3, ins=1 -> p0=v2) -> return-object v2 (0x11, 0x02)
        assert_eq!(&dex[code5_off..code5_off + 2], &[0x11, 0x02]);

        let mut hasher = Sha1::new();
        hasher.update(&dex[0x20..]);
        assert_eq!(&dex[0x0C..0x20], hasher.finalize().as_slice());

        let expected_adler = adler::adler32_slice(&dex[0x0C..]);
        let actual_adler = u32::from_le_bytes(dex[0x08..0x0C].try_into().unwrap());
        assert_eq!(actual_adler, expected_adler);
    }

    #[test]
    fn test_flag_secure_bypass_and_other_sdks() {
        let (mut dex, _, _, _, code3_off, code4_off, _, code6_off) = build_test_dex();
        let config = PatchConfig {
            block_admob: false,
            block_unity_meta: false,
            block_other_ads: true,
            block_attribution: true,
            disable_firebase: false,
            bypass_flag_secure: true,
            custom_prefixes: vec![],
        };

        let summary = patch_dex_in_place(&mut dex, &config).expect("patch should succeed");
        assert_eq!(summary.methods_patched, 3);
        assert_eq!(&dex[code3_off..code3_off + 2], &[0x0e, 0x00]);
        assert_eq!(&dex[code4_off..code4_off + 2], &[0x0e, 0x00]);
        // invoke-virtual (bytes 4..10 of code6) replaced with 3 nop units (6 zero bytes)
        assert_eq!(&dex[code6_off + 4..code6_off + 10], &[0, 0, 0, 0, 0, 0]);
        assert!(summary
            .patched_methods
            .iter()
            .any(|m| m.contains("[FLAG_SECURE]")));
    }
}
