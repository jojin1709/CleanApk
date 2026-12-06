<p align="center">
  <img src="docs/assets/logo.png" width="140" height="140" alt="CleanApk Logo" />
</p>

<h1 align="center">CleanApk</h1>

<p align="center"><em>On-device Android APK bytecode patcher — powered by Rust &amp; Jetpack Compose.</em></p>

<p align="center"><em>In-place Dalvik <code>.dex</code> analysis, multi-dex &amp; split-APK repackaging, 4-byte zipalign, v2/v3 signing, and atomic <code>PackageInstaller</code> deployment.</em></p>

<p align="center">
  <a href="https://github.com/jojin1709/CleanApk/releases/latest"><img src="https://img.shields.io/github/v/release/jojin1709/CleanApk?style=flat-square&color=5aa2ff" alt="Latest Release"></a>
  <a href="https://github.com/jojin1709/CleanApk/actions/workflows/release.yml"><img src="https://img.shields.io/github/actions/workflow/status/jojin1709/CleanApk/release.yml?style=flat-square&label=build" alt="Build"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-All%20Rights%20Reserved-30363d?style=flat-square" alt="License"></a>
  <a href="https://www.rust-lang.org/"><img src="https://img.shields.io/badge/Engine-Rust%20JNI-orange?style=flat-square" alt="Rust JNI"></a>
  <a href="https://developer.android.com/compose"><img src="https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?style=flat-square" alt="Jetpack Compose"></a>
  <br>
  <a href="https://github.com/jojin1709/CleanApk"><img src="https://img.shields.io/github/stars/jojin1709/CleanApk?style=social" alt="GitHub stars"></a>
  <a href="https://github.com/sponsors/jojin1709"><img src="https://img.shields.io/github/sponsors/jojin1709?style=social&label=Sponsor" alt="GitHub Sponsors"></a>
</p>

<p align="center">Pure Rust + JNI · Multi-DEX &amp; Split-APK Support · Android 8.0+ (API 26–35) · Persistent PKCS12 Signing</p>

<p align="center">
  <a href="https://github.com/jojin1709/CleanApk/releases/latest">Download APK</a> ·
  <a href="https://github.com/jojin1709/CleanApk/issues">Issues</a> ·
  <a href="LICENSE">License</a>
</p>

<p align="center">Made in India 🇮🇳 by <a href="https://github.com/jojin1709">JOJIN JOHN</a> · <a href="https://github.com/sponsors/jojin1709">❤️ Sponsor me</a> · <a href="https://www.linkedin.com/in/jojin-john/">LinkedIn</a></p>

---

## Why CleanApk

- **High-Speed Rust `.dex` Engine (`libcleanapk_core.so`)** — Parses `.dex` headers, string/type/proto/method tables, and `class_data_item` bytecode in-place over JNI with bounds-checked byte slicing.
- **Strict Bytecode Safety Checks** — Verifies `insns_size >= 1` before writing Dalvik `return-void` (`0x0e00`) for `void` methods, and `registers_size >= 1 && insns_size >= 2` before writing `const/4 v0, 0x0` + `return v0` (`0x1200` + `0x0f00`) for `boolean` methods. Recalculates `.dex` SHA-1 and Adler-32 headers automatically.
- **Multi-DEX & Split-APK Pipeline** — Extracts `base.apk` and all `split_config.*.apk` files from installed apps (or external `.apk` files via Storage Access Framework) and patches every `classes*.dex`.
- **Android 11+ Compliant Packaging** — Stores `resources.arsc` and native `.so` libraries uncompressed (`ZipEntry.STORED`) with 4-byte `zipalign` padding (4096-byte page alignment for `.so`).
- **Persistent Keystore & v2/v3 Signing** — Generates a persistent PKCS12 keystore in `filesDir` and signs `base.apk` + every split APK with Google's `apksig` (`ApkSigner`), enabling future updates without losing app data.
- **Atomic Session Installer** — Commits `base.apk` and all split APKs in a single `PackageInstaller.Session` transaction with clear signature-conflict detection and uninstall prompts.

---

## Patch Rules

| Rule | Target Package Prefixes | Behavior |
| --- | --- | --- |
| **Block Google AdMob** | `Lcom/google/android/gms/ads/` | Stubs `loadAd`, `initialize`, `show`, `isLoaded`, etc. |
| **Block Unity & Meta Ads** | `Lcom/unity3d/ads/`, `Lcom/facebook/ads/` | Stubs ad initialization, loading, and readiness checks |
| **Disable Firebase Analytics & Crashlytics** | `Lcom/google/firebase/analytics/`, `Lcom/google/firebase/crashlytics/` | Stubs `logEvent`, `recordException`, and collection toggles |
| **Custom Package Prefix Filter** | User-defined comma-separated prefixes | Stubs matching `void` and `boolean` methods safely |

---

## Architecture

```mermaid
flowchart LR
    UI["Jetpack Compose UI (App Picker · Rules · Console)"] --> EXT["ApkExtractor (base.apk + splits)"]
    EXT --> ZIP["ZipAlignRepackager (classes*.dex loop)"]
    ZIP --> JNI["CleanApkBridge (JNI)"]
    JNI --> RUST["cleanapk_core (Rust DEX Parser & Patcher)"]
    ZIP --> SIGN["ApkSignerManager (PKCS12 + apksig v2/v3)"]
    SIGN --> INST["SessionInstaller (PackageInstaller.Session)"]
```

| Module | Responsibility |
| --- | --- |
| [`cleanapk_core`](cleanapk_core) | Rust library (`cdylib` + `rlib`) implementing `dex_parser.rs`, `patcher.rs`, `checksum.rs`, JNI bindings (`lib.rs`), and unit tests. |
| [`CleanApkBridge.kt`](app/src/main/java/com/cleanapk/patcher/CleanApkBridge.kt) | JNI bridge passing `classes*.dex` byte arrays and patch flags to `libcleanapk_core.so`. |
| [`pipeline/`](app/src/main/java/com/cleanapk/patcher/pipeline) | Split-APK extraction, 4-byte/4096-byte `zipalign` repackaging, persistent PKCS12 `apksig` signing, and `PackageInstaller.Session` deployment. |
| [`ui/`](app/src/main/java/com/cleanapk/patcher/ui) | Material 3 Compose screens: **App Picker**, **Patch Rules**, and live **Patching Console**. |

---

## Build from Source (Maintainer)

1. **Run Rust unit tests:**
   ```powershell
   cd cleanapk_core
   cargo test
   ```
2. **Compile Android `.so` libraries (`arm64-v8a` & `x86_64`):**
   ```powershell
   .\build_rust.ps1
   ```
   *(Or `./build_rust.sh` on Linux/macOS.)*
3. **Build the Android Debug APK:**
   ```powershell
   .\gradlew.bat assembleDebug
   ```

---

## Sponsors

<p align="center">
  <strong>CleanApk</strong> is provided as a free compiled <code>.apk</code> for personal use. If it helped you, please consider sponsoring development.<br>
  Your support helps cover testing devices, tooling, and ongoing maintenance.
</p>

<p align="center">
  <a href="https://github.com/sponsors/jojin1709"><img src="https://img.shields.io/badge/Sponsor_on_GitHub-%E2%9D%A4-db61a2?style=for-the-badge&logo=githubsponsors&logoColor=white" alt="Sponsor on GitHub"></a>
  <a href="https://buymeacoffee.com/jojin1709"><img src="https://img.shields.io/badge/Buy_me_a_coffee-%E2%98%95-FFDD00?style=for-the-badge&logo=buymeacoffee&logoColor=black" alt="Buy me a coffee"></a>
</p>

---

## Credits & Community

- **[Morphe](https://morphe.software)** & **[Morphe Manager](https://github.com/MorpheApp/morphe-manager)** — Inspiration for the zero-lag Coil + `AppIconLoader` pipeline, MicroG (`GmsCore`) redirection, and sleek dark Material 3 UX.
- **[Morphe Patches Community](https://morphe-patches.software/)** — Community-maintained third-party patch bundles and sources directory.

---

## License

**Copyright (c) 2026 JOJIN JOHN. All Rights Reserved.**

CleanApk is **proprietary software** ([LICENSE](LICENSE)):
- Users are permitted to download, install, and use the official compiled `.apk` binary for personal, non-commercial use only.
- Copying, reusing, modifying, redistributing, selling, sublicensing, or reverse-engineering/decompiling the source code or binaries is strictly prohibited.

<p align="center">
  <sub>Developed by <strong>JOJIN JOHN</strong> · <a href="mailto:jojinn1709@gmail.com">jojinn1709@gmail.com</a> · <a href="https://www.linkedin.com/in/jojin-john/">LinkedIn</a></sub>
</p>
