pub mod checksum;
pub mod dex_parser;
pub mod patcher;

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jstring, JNI_TRUE};
use jni::JNIEnv;
use patcher::{packages_to_json, patch_dex_in_place, scan_dex_packages, PatchConfig};

fn error_json(msg: &str) -> String {
    let escaped = msg.replace('\\', "\\\\").replace('"', "\\\"");
    format!(
        r#"{{"classes_scanned":0,"methods_patched":0,"methods_skipped":0,"patched_methods":[],"error":"{}"}}"#,
        escaped
    )
}

/// JNI entrypoint exposed to `com.cleanapk.patcher.CleanApkBridge.patchDexBuffer`.
#[no_mangle]
pub extern "system" fn Java_com_cleanapk_patcher_CleanApkBridge_patchDexBuffer<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    dex_bytes: JByteArray<'local>,
    block_admob: jboolean,
    block_unity_meta: jboolean,
    block_other_ads: jboolean,
    block_attribution: jboolean,
    disable_firebase: jboolean,
    bypass_flag_secure: jboolean,
    block_obfuscated_strings: jboolean,
    enable_microg: jboolean,
    custom_prefixes_csv: JString<'local>,
) -> jstring {
    let result_json = (|| -> Result<String, String> {
        let len = env
            .get_array_length(&dex_bytes)
            .map_err(|e| format!("Failed to get byte array length: {e}"))?
            as usize;

        let mut raw_i8 = vec![0i8; len];
        env.get_byte_array_region(&dex_bytes, 0, &mut raw_i8)
            .map_err(|e| format!("Failed to read byte array region: {e}"))?;

        let custom_csv: String = if !custom_prefixes_csv.is_null() {
            env.get_string(&custom_prefixes_csv)
                .map(|s| s.into())
                .unwrap_or_default()
        } else {
            String::new()
        };

        let custom_prefixes: Vec<String> = custom_csv
            .split([',', ';', '\n'])
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .collect();

        let config = PatchConfig {
            block_admob: block_admob == JNI_TRUE,
            block_unity_meta: block_unity_meta == JNI_TRUE,
            block_other_ads: block_other_ads == JNI_TRUE,
            block_attribution: block_attribution == JNI_TRUE,
            disable_firebase: disable_firebase == JNI_TRUE,
            bypass_flag_secure: bypass_flag_secure == JNI_TRUE,
            block_obfuscated_strings: block_obfuscated_strings == JNI_TRUE,
            enable_microg: enable_microg == JNI_TRUE,
            custom_prefixes,
        };

        let dex_u8 =
            unsafe { std::slice::from_raw_parts_mut(raw_i8.as_mut_ptr() as *mut u8, len) };

        let summary = patch_dex_in_place(dex_u8, &config)?;

        if summary.methods_patched > 0 {
            env.set_byte_array_region(&dex_bytes, 0, &raw_i8)
                .map_err(|e| format!("Failed to write patched bytes back: {e}"))?;
        }

        Ok(summary.to_json())
    })()
    .unwrap_or_else(|err| error_json(&err));

    env.new_string(&result_json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// JNI entrypoint exposed to `com.cleanapk.patcher.CleanApkBridge.scanDexPackages`.
#[no_mangle]
pub extern "system" fn Java_com_cleanapk_patcher_CleanApkBridge_scanDexPackages<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    dex_bytes: JByteArray<'local>,
) -> jstring {
    let result_json = (|| -> Result<String, String> {
        let len = env
            .get_array_length(&dex_bytes)
            .map_err(|e| format!("Failed to get byte array length: {e}"))?
            as usize;
        let mut raw_i8 = vec![0i8; len];
        env.get_byte_array_region(&dex_bytes, 0, &mut raw_i8)
            .map_err(|e| format!("Failed to read byte array region: {e}"))?;
        let dex_u8 = unsafe { std::slice::from_raw_parts(raw_i8.as_ptr() as *const u8, len) };
        let packages = scan_dex_packages(dex_u8)?;
        Ok(packages_to_json(&packages))
    })()
    .unwrap_or_else(|err| {
        let escaped = err.replace('\\', "\\\\").replace('"', "\\\"");
        format!(r#"{{"packages":[],"error":"{}"}}"#, escaped)
    });

    env.new_string(&result_json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}
