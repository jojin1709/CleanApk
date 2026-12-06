use std::collections::{HashMap, HashSet};

use crate::checksum::recalculate_checksums;
use crate::dex_parser::{read_u16_le, read_u32_le, DexHeader};

/// Configuration flags controlling which SDKs and bytecode features are patched.
#[derive(Debug, Clone, Default)]
pub struct PatchConfig {
    pub block_admob: bool,
    pub block_unity_meta: bool,
    pub block_other_ads: bool,
    pub block_attribution: bool,
    pub disable_firebase: bool,
    pub bypass_flag_secure: bool,
    pub block_obfuscated_strings: bool,
    pub enable_microg: bool,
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

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DetectedPackage {
    pub package_name: String,
    pub class_count: u32,
    pub suspected_ad: bool,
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

const AD_STRING_FINGERPRINTS: &[&str] = &[
    "googleads.g.doubleclick.net",
    "https://googlesyndication.com",
    "ca-app-pub-",
];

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
    if config.enable_microg
        && (descriptor.starts_with("Lcom/google/android/gms/auth/")
            || descriptor.starts_with("Lcom/google/android/gms/signin/")
            || descriptor.starts_with("Lcom/google/android/gms/common/"))
    {
        return false;
    }
    if config.block_admob
        && (descriptor.starts_with("Lcom/google/android/gms/ads/")
            || descriptor.starts_with("Lcom/google/android/gms/internal/ads/")
            || descriptor.starts_with("Lcom/google/ads/"))
    {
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
            || descriptor.starts_with("Lcom/mbridge/")
            || descriptor.starts_with("Lcom/qq/e/")
            || descriptor.starts_with("Lcom/kwad/")
            || descriptor.starts_with("Lcom/inmobi/")
            || descriptor.starts_with("Lcom/startapp/")
            || descriptor.starts_with("Lcom/chartboost/")
            || descriptor.starts_with("Lcom/smaato/")
            || descriptor.starts_with("Lcom/tapjoy/")
            || descriptor.starts_with("Lcom/yandex/mobile/ads/")
            || descriptor.starts_with("Lnet/pubnative/")
            || descriptor.starts_with("Lio/bidmachine/"))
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

fn is_excluded_for_string_fingerprint(descriptor: &str) -> bool {
    descriptor.starts_with("Landroid/")
        || descriptor.starts_with("Landroidx/")
        || descriptor.starts_with("Ljava/")
        || descriptor.starts_with("Ljavax/")
        || descriptor.starts_with("Lkotlin/")
        || descriptor.starts_with("Lkotlinx/")
        || descriptor.starts_with("Ldalvik/")
        || descriptor.starts_with("Lokhttp3/")
        || descriptor.starts_with("Lokio/")
        || descriptor.starts_with("Lorg/chromium/")
        || descriptor.starts_with("Lcom/android/")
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

/// Collects `string_idx` values matching ad-serving URLs or keys.
fn find_ad_string_indices(dex: &[u8], header: &DexHeader) -> HashSet<u32> {
    let mut set = HashSet::new();
    for idx in 0..header.string_ids_size {
        if let Ok(s) = header.get_string(dex, idx) {
            let lower = s.to_ascii_lowercase();
            if AD_STRING_FINGERPRINTS.iter().any(|fp| lower.contains(fp)) {
                set.insert(idx);
            }
        }
    }
    set
}

/// Checks if a method's `insns` contains `const-string` (`0x1a`) or `const-string/jumbo` (`0x1b`)
/// referencing any `string_idx` in `ad_strings`.
fn method_references_ad_string(
    dex: &[u8],
    insns_off: usize,
    insns_size: usize,
    ad_strings: &HashSet<u32>,
) -> bool {
    if ad_strings.is_empty() || insns_size < 2 {
        return false;
    }
    let mut i = 0usize;
    while i + 1 < insns_size {
        let unit0 = read_u16_le(dex, insns_off + i * 2).unwrap_or(0);
        let opcode = (unit0 & 0x00ff) as u8;
        if opcode == 0x1a {
            let str_idx = read_u16_le(dex, insns_off + (i + 1) * 2).unwrap_or(0) as u32;
            if ad_strings.contains(&str_idx) {
                return true;
            }
            i += 2;
            continue;
        } else if opcode == 0x1b && i + 2 < insns_size {
            let lo = read_u16_le(dex, insns_off + (i + 1) * 2).unwrap_or(0) as u32;
            let hi = read_u16_le(dex, insns_off + (i + 2) * 2).unwrap_or(0) as u32;
            let str_idx = lo | (hi << 16);
            if ad_strings.contains(&str_idx) {
                return true;
            }
            i += 3;
            continue;
        }
        i += 1;
    }
    false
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

fn patch_flag_secure_in_method(
    dex: &[u8],
    insns_off: usize,
    insns_size: usize,
    window_flag_methods: &HashSet<u16>,
) -> Vec<usize> {
    let mut offsets_to_nop = Vec::new();
    if insns_size < 5 || window_flag_methods.is_empty() {
        return offsets_to_nop;
    }

    let mut i = 0usize;
    while i + 2 < insns_size {
        let unit0 = read_u16_le(dex, insns_off + i * 2).unwrap_or(0);
        let opcode = (unit0 & 0x00ff) as u8;
        if opcode == 0x6e {
            let method_ref = read_u16_le(dex, insns_off + (i + 1) * 2).unwrap_or(u16::MAX);
            if window_flag_methods.contains(&method_ref) {
                let lookback_start = i.saturating_sub(6);
                let mut found_flag_secure = false;
                for j in lookback_start..i {
                    let prev_unit = read_u16_le(dex, insns_off + j * 2).unwrap_or(0);
                    let prev_op = (prev_unit & 0x00ff) as u8;
                    if (prev_op == 0x13 || prev_op == 0x14) && j + 1 < i {
                        let imm_lo = read_u16_le(dex, insns_off + (j + 1) * 2).unwrap_or(0);
                        if imm_lo == FLAG_SECURE_CONST {
                            found_flag_secure = true;
                            break;
                        }
                    }
                }
                if found_flag_secure {
                    offsets_to_nop.push(insns_off + i * 2);
                    i += 3;
                    continue;
                }
            }
        }
        i += 1;
    }
    offsets_to_nop
}

/// Scans `class_defs` in a `.dex` buffer and returns top non-framework package prefixes sorted by class count.
pub fn scan_dex_packages(dex: &[u8]) -> Result<Vec<DetectedPackage>, String> {
    let header = DexHeader::parse(dex)?;
    let mut counts: HashMap<String, u32> = HashMap::new();

    for class_def_idx in 0..header.class_defs_size {
        let class_def = header.get_class_def(dex, class_def_idx)?;
        let desc = header.get_type_descriptor(dex, class_def.class_idx)?;
        let trimmed = desc.strip_prefix('L').unwrap_or(desc);
        let pkg_raw = match trimmed.rfind('/') {
            Some(pos) => &trimmed[..pos],
            None => continue,
        };
        let pkg_dot = pkg_raw.replace('/', ".");
        if pkg_dot.starts_with("android.")
            || pkg_dot.starts_with("androidx.")
            || pkg_dot.starts_with("java.")
            || pkg_dot.starts_with("javax.")
            || pkg_dot.starts_with("kotlin.")
            || pkg_dot.starts_with("kotlinx.")
            || pkg_dot.starts_with("dalvik.")
        {
            continue;
        }

        let parts: Vec<&str> = pkg_dot.split('.').collect();
        let prefix = if pkg_dot.starts_with("com.google.android.gms.internal.ads") {
            "com.google.android.gms.internal.ads".to_string()
        } else if pkg_dot.starts_with("com.google.android.gms.ads") {
            "com.google.android.gms.ads".to_string()
        } else if pkg_dot.starts_with("com.bytedance.sdk.openadsdk") {
            "com.bytedance.sdk.openadsdk".to_string()
        } else if parts.len() >= 3 {
            parts[..3].join(".")
        } else {
            pkg_dot
        };

        *counts.entry(prefix).or_insert(0) += 1;
    }

    let mut list: Vec<DetectedPackage> = counts
        .into_iter()
        .map(|(package_name, class_count)| {
            let lower = package_name.to_ascii_lowercase();
            let suspected_ad = lower.contains(".ads")
                || lower.contains(".ad.")
                || lower.contains("admob")
                || lower.contains("applovin")
                || lower.contains("ironsource")
                || lower.contains("vungle")
                || lower.contains("unity3d")
                || lower.contains("qq.e")
                || lower.contains("kwad")
                || lower.contains("openadsdk")
                || lower.contains("inmobi")
                || lower.contains("chartboost")
                || lower.contains("smaato")
                || lower.contains("tapjoy")
                || lower.contains("mbridge")
                || lower.contains("appsflyer")
                || lower.contains("mixpanel")
                || lower.contains("adjust.sdk")
                || lower.contains("analytics")
                || lower.contains("crashlytics");
            DetectedPackage {
                package_name,
                class_count,
                suspected_ad,
            }
        })
        .collect();

    list.sort_by(|a, b| b.class_count.cmp(&a.class_count).then(a.package_name.cmp(&b.package_name)));
    list.truncate(40);
    Ok(list)
}

pub fn packages_to_json(packages: &[DetectedPackage]) -> String {
    let items: Vec<String> = packages
        .iter()
        .map(|p| {
            format!(
                r#"{{"package":"{}","count":{},"suspected_ad":{}}}"#,
                escape_json(&p.package_name),
                p.class_count,
                p.suspected_ad
            )
        })
        .collect();
    format!(r#"{{"packages":[{}],"error":null}}"#, items.join(","))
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

    let ad_string_indices = if config.block_obfuscated_strings {
        find_ad_string_indices(dex, &header)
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
        let can_string_fingerprint =
            !ad_string_indices.is_empty() && !is_excluded_for_string_fingerprint(&class_desc);

        if !is_target_sdk && window_flag_methods.is_empty() && !can_string_fingerprint {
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
            if !window_flag_methods.is_empty() {
                let nop_offsets = patch_flag_secure_in_method(
                    dex,
                    insns_off,
                    insns_size as usize,
                    &window_flag_methods,
                );
                if !nop_offsets.is_empty() {
                    for off in nop_offsets {
                        for k in 0..6 {
                            dex[off + k] = 0x00;
                        }
                    }
                    summary.methods_patched += 1;
                    summary.patched_methods.push(format!(
                        "{} [FLAG_SECURE]",
                        format_readable_method(&class_desc, &method_name)
                    ));
                }
            }

            let ret_type_idx =
                header.get_proto_return_type_idx(dex, method_id.proto_idx as u32)?;
            let ret_desc = header.get_type_descriptor(dex, ret_type_idx)?;

            // Check obfuscated ad string-pool fingerprint match if not already matched by SDK prefix
            let matched_by_string = if !is_target_sdk
                && can_string_fingerprint
                && method_name != "<init>"
                && method_name != "<clinit>"
                && (ret_desc == "V" || ret_desc == "Z")
            {
                method_references_ad_string(dex, insns_off, insns_size as usize, &ad_string_indices)
            } else {
                false
            };

            if !is_target_sdk && !matched_by_string {
                continue;
            }

            let is_non_static = (enc_method.access_flags & ACC_STATIC) == 0;
            let is_builder_method =
                is_target_sdk && is_non_static && ret_desc == class_desc && class_desc.ends_with("Builder;");

            if is_target_sdk && !matched_by_string && !is_target_method(&method_name, is_custom_match, is_builder_method) {
                continue;
            }

            if is_builder_method {
                if insns_size >= 1 && registers_size >= ins_size && ins_size >= 1 {
                    let p0_reg = registers_size - ins_size;
                    if p0_reg <= 0xFF {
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

            let tag = if matched_by_string { " [StringFingerprint]" } else { "" };

            match ret_desc {
                "V" => {
                    if insns_size >= 1 {
                        dex[insns_off] = 0x0e;
                        dex[insns_off + 1] = 0x00;
                        summary.methods_patched += 1;
                        summary.patched_methods.push(format!(
                            "{}{}",
                            format_readable_method(&class_desc, &method_name),
                            tag
                        ));
                    } else {
                        summary.methods_skipped += 1;
                    }
                }
                "Z" => {
                    if registers_size >= 1 && insns_size >= 2 {
                        dex[insns_off] = 0x12;
                        dex[insns_off + 1] = 0x00;
                        dex[insns_off + 2] = 0x0f;
                        dex[insns_off + 3] = 0x00;
                        summary.methods_patched += 1;
                        summary.patched_methods.push(format!(
                            "{}{}",
                            format_readable_method(&class_desc, &method_name),
                            tag
                        ));
                    } else {
                        summary.methods_skipped += 1;
                    }
                }
                _ => {
                    if is_target_sdk {
                        summary.methods_skipped += 1;
                    }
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

    fn build_test_dex() -> (Vec<u8>, usize, usize, usize, usize, usize, usize, usize) {
        let strings = [
            "Lcom/google/android/gms/internal/ads/zzAd;",      // 0
            "Lcom/qq/e/ads/BannerView;",                      // 1
            "Lcom/unity3d/ads/UnityAds;",                     // 2
            "Lcom/google/android/gms/ads/AdRequest$Builder;", // 3
            "Lcom/example/SecureActivity;",                   // 4
            "La/b/ObfuscatedAd;",                             // 5
            "Landroid/view/Window;",                          // 6
            "V",                                              // 7
            "Z",                                              // 8
            "loadAd",                                         // 9
            "isLoaded",                                       // 10
            "isReady",                                        // 11
            "addTestDevice",                                  // 12
            "onCreate",                                       // 13
            "setFlags",                                       // 14
            "fetchBanner",                                    // 15
            "https://googleads.g.doubleclick.net/mads/gma",   // 16
        ];

        let types: [u32; 9] = [0, 1, 2, 3, 4, 5, 6, 7, 8];
        let protos: [(u32, u32, u32); 3] = [(7, 7, 0), (8, 8, 0), (3, 3, 0)];

        // Methods:
        // 0: gms.internal.ads.zzAd.loadAd()V
        // 1: qq.e.ads.BannerView.loadAd()V
        // 2: UnityAds.isLoaded()Z
        // 3: UnityAds.isReady()Z
        // 4: AdRequest$Builder.addTestDevice()Builder
        // 5: SecureActivity.onCreate()V
        // 6: a.b.ObfuscatedAd.fetchBanner()V (const-string idx 16 -> doubleclick.net)
        // 7: Window.setFlags()V
        let methods: [(u16, u16, u32); 8] = [
            (0, 0, 9),
            (1, 0, 9),
            (2, 1, 10),
            (2, 1, 11),
            (3, 2, 12),
            (4, 0, 13),
            (5, 0, 15),
            (6, 0, 14),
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
        let (code1_off, code1_insns_off) = push_code(1, 1, &[0x01, 0x02, 0x0e, 0x00]);
        let (code2_off, code2_insns_off) = push_code(1, 1, &[0x12, 0x10, 0x0f, 0x00, 0x00, 0x00]);
        let (code3_off, code3_insns_off) = push_code(0, 0, &[0xaa, 0xbb]);
        let (code4_off, code4_insns_off) = push_code(3, 1, &[0x01, 0x02, 0x11, 0x00]);
        let (code5_off, code5_insns_off) = push_code(
            4,
            1,
            &[0x13, 0x00, 0x00, 0x20, 0x6e, 0x30, 0x07, 0x00, 0x00, 0x00, 0x0e, 0x00],
        );
        // const-string v0, string@16 (0x1a, 0x00, 16, 0x00) + return-void
        let (code6_off, code6_insns_off) = push_code(2, 1, &[0x1a, 0x00, 16, 0x00, 0x0e, 0x00]);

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
                push_uleb128(&mut buf, 1);
                push_uleb128(&mut buf, c_off);
            }
            off
        };

        let cd0_data = push_class_data(&[(0, code0_off)]);
        let cd1_data = push_class_data(&[(1, code1_off)]);
        let cd2_data = push_class_data(&[(2, code2_off), (3, code3_off)]);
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
    fn test_internal_ads_regional_sdks_and_builder() {
        let (mut dex, code0_off, code1_off, code2_off, code3_off, code4_off, _, _) =
            build_test_dex();
        let config = PatchConfig {
            block_admob: true,
            block_unity_meta: true,
            block_other_ads: true,
            block_attribution: false,
            disable_firebase: false,
            bypass_flag_secure: false,
            block_obfuscated_strings: false,
            enable_microg: false,
            custom_prefixes: vec![],
        };

        let summary = patch_dex_in_place(&mut dex, &config).expect("patch should succeed");
        assert_eq!(summary.classes_scanned, 6);
        assert_eq!(summary.methods_patched, 4);
        assert_eq!(summary.methods_skipped, 1);

        assert_eq!(&dex[code0_off..code0_off + 2], &[0x0e, 0x00]); // gms.internal.ads
        assert_eq!(&dex[code1_off..code1_off + 2], &[0x0e, 0x00]); // qq.e.ads
        assert_eq!(&dex[code2_off..code2_off + 4], &[0x12, 0x00, 0x0f, 0x00]); // unity3d
        assert_eq!(&dex[code3_off..code3_off + 2], &[0xaa, 0xbb]); // skipped
        assert_eq!(&dex[code4_off..code4_off + 2], &[0x11, 0x02]); // Builder return-object v2

        let mut hasher = Sha1::new();
        hasher.update(&dex[0x20..]);
        assert_eq!(&dex[0x0C..0x20], hasher.finalize().as_slice());
    }

    #[test]
    fn test_obfuscated_string_fingerprint_and_package_scanner() {
        let (mut dex, _, _, _, _, _, code5_off, code6_off) = build_test_dex();

        let pkgs = scan_dex_packages(&dex).expect("scan packages should succeed");
        assert!(pkgs.iter().any(|p| p.package_name == "com.google.android.gms.internal.ads" && p.suspected_ad));
        assert!(pkgs.iter().any(|p| p.package_name == "com.qq.e" && p.suspected_ad));

        let config = PatchConfig {
            block_admob: false,
            block_unity_meta: false,
            block_other_ads: false,
            block_attribution: false,
            disable_firebase: false,
            bypass_flag_secure: true,
            block_obfuscated_strings: true,
            enable_microg: false,
            custom_prefixes: vec![],
        };

        let summary = patch_dex_in_place(&mut dex, &config).expect("patch should succeed");
        assert_eq!(summary.methods_patched, 2);
        // FLAG_SECURE nopped
        assert_eq!(&dex[code5_off + 4..code5_off + 10], &[0, 0, 0, 0, 0, 0]);
        // ObfuscatedAd.fetchBanner stubbed via doubleclick.net string fingerprint
        assert_eq!(&dex[code6_off..code6_off + 2], &[0x0e, 0x00]);
        assert!(summary
            .patched_methods
            .iter()
            .any(|m| m.contains("[StringFingerprint]")));
    }
}
