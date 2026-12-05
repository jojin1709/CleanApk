$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RustCrateDir = Join-Path $ScriptDir "cleanapk_core"
$JniLibsDir = Join-Path $ScriptDir "app\src\main\jniLibs"

# Detect ANDROID_NDK_HOME from environment or %LOCALAPPDATA%\Android\Sdk\ndk
if (-not $env:ANDROID_NDK_HOME -or -not (Test-Path $env:ANDROID_NDK_HOME)) {
    $NdkRoot = Join-Path $env:LOCALAPPDATA "Android\Sdk\ndk"
    if (Test-Path $NdkRoot) {
        $LatestNdk = Get-ChildItem -Path $NdkRoot -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($LatestNdk) {
            $env:ANDROID_NDK_HOME = $LatestNdk.FullName
        }
    }
}

if (-not $env:ANDROID_NDK_HOME -or -not (Test-Path $env:ANDROID_NDK_HOME)) {
    Write-Error "ANDROID_NDK_HOME not found. Install Android NDK via Android Studio SDK Manager or sdkmanager, or set `$env:ANDROID_NDK_HOME."
    exit 1
}

Write-Host "Using ANDROID_NDK_HOME: $env:ANDROID_NDK_HOME"

if (-not (Get-Command cargo-ndk -ErrorAction SilentlyContinue)) {
    Write-Error "cargo-ndk not found. Install with: cargo install cargo-ndk"
    exit 1
}

New-Item -ItemType Directory -Force -Path $JniLibsDir | Out-Null

Push-Location $RustCrateDir
try {
    cargo +stable-x86_64-pc-windows-gnu ndk -t arm64-v8a -t x86_64 -o ..\app\src\main\jniLibs build --release
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
} finally {
    Pop-Location
}

Write-Host "Generated JNI libraries:"
Get-ChildItem -Path $JniLibsDir -Recurse -Filter "libcleanapk_core.so" | Select-Object -ExpandProperty FullName
