# Building and Testing PhoneDex

All commands below run from the repository root unless noted. No machine-specific
paths are required; set the environment variables for your own toolchain.

## Prerequisites

- Linux x86_64 host (macOS/Windows work for the Android build; native library
  rebuild commands assume a POSIX shell)
- JDK 17 (`JAVA_HOME` must point to it; newer JDKs may break AGP 8.2)
- Android SDK with platform 34 and matching build-tools (`ANDROID_HOME`; unset
  `ANDROID_SDK_ROOT` if it points to a different SDK)
- Android NDK r26+ (r30 tested) for rebuilding Rust JNI libraries
- Rust toolchain with targets `aarch64-linux-android`, `armv7-linux-androideabi`,
  `x86_64-linux-android` (`rustup target add ...`)
- `adb` and a physical/emulated Android device for instrumented tests (minSdk 26)

Key versions (`android/gradle/libs.versions.toml`): AGP 8.2.2, Gradle 8.2 (wrapper
committed with SHA-256 verification), Kotlin 1.9.24, Compose BOM 2024.06.00, Hilt
2.51.1, Room 2.6.1, DataStore 1.1.1, OkHttp 4.12.0, kotlinx.serialization 1.6.3,
sherpa-onnx 2.0.4 (`android/app/libs/sherpa-onnx-2.0.4.aar`).

## Rust core

Run host unit/integration tests:

```bash
cargo test --workspace --manifest-path rust/Cargo.toml
```

Expected: 21 passed (9 in `core_tests.rs`, 12 in `remediation_tests.rs`), 0 failed.

Rebuild Android JNI libraries (only needed when Rust code changes). The linkers are
supplied through environment variables; there is no committed `.cargo/config.toml`:

```bash
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/<version>}"
TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/aarch64-linux-android26-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$TOOLCHAIN/armv7a-linux-androideabi26-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$TOOLCHAIN/x86_64-linux-android26-clang"

cd rust
cargo build --release --target aarch64-linux-android -p phonedex-jni
cargo build --release --target armv7-linux-androideabi -p phonedex-jni
cargo build --release --target x86_64-linux-android -p phonedex-jni

cp target/aarch64-linux-android/release/libphonedex_jni.so ../android/app/src/main/jniLibs/arm64-v8a/
cp target/armv7-linux-androideabi/release/libphonedex_jni.so ../android/app/src/main/jniLibs/armeabi-v7a/
cp target/x86_64-linux-android/release/libphonedex_jni.so ../android/app/src/main/jniLibs/x86_64/
```

The prebuilt `.so` files are committed under `android/app/src/main/jniLibs/`.

## Android build

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
unset ANDROID_SDK_ROOT   # if it points to a different SDK than ANDROID_HOME
cd android
```

Unit tests:

```bash
./gradlew :app:testDebugUnitTest --rerun-tasks --console=plain
```

Expected: 50 tests, 0 failures / errors / skipped across 8 suites:
`AccessibilityTargetMatcherTest` (8), `AudioSessionPolicyTest` (4),
`PermissionManagerTest` (5), `RustModelsTest` (6), `SettingsRepositoryTest` (6),
`GeminiLiveProtocolTest` (11), `VisualFramePolicyTest` (4), `MainViewModelTest` (6).
XML reports: `android/app/build/test-results/testDebugUnitTest/`.

Build APKs (debug, instrumented test, unsigned release):

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease --console=plain
```

### APK outputs

| Variant | Path |
|---|---|
| Debug arm64-v8a | `android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk` |
| Debug armeabi-v7a | `android/app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk` |
| Debug x86_64 | `android/app/build/outputs/apk/debug/app-x86_64-debug.apk` |
| Debug universal | `android/app/build/outputs/apk/debug/app-universal-debug.apk` |
| Instrumented test APK | `android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |
| Release arm64-v8a (unsigned) | `android/app/build/outputs/apk/release/app-arm64-v8a-release-unsigned.apk` |
| Release armeabi-v7a (unsigned) | `android/app/build/outputs/apk/release/app-armeabi-v7a-release-unsigned.apk` |
| Release x86_64 (unsigned) | `android/app/build/outputs/apk/release/app-x86_64-release-unsigned.apk` |
| Release universal (unsigned) | `android/app/build/outputs/apk/release/app-universal-release-unsigned.apk` |

Release builds have `isMinifyEnabled = false`, are unsigned, and must be signed with
`apksigner` before installation. Debug APKs are debug-signed and install directly.

## Install and instrumented tests on a device

```bash
adb -s <SERIAL> install -r android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
adb -s <SERIAL> install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s <SERIAL> shell am instrument -w com.phonedex.agent.test/androidx.test.runner.AndroidJUnitRunner
```

Instrumented tests: 5 in `RustAgentBridgeInstrumentedTest` (JNI calls on-device) and 1
in `SherpaKwsInstrumentedTest` (Sherpa-ONNX model initialization + decoding bundled
`kws/test_wavs/0.wav`). These were **not executed during the 2026-12-18 remediation**
because no device was attached; the test APK compiles.

If `connectedDebugAndroidTest` fails in UTP/Test Orchestrator with an APK parse error,
use the manual install + `am instrument` flow above.

After installing/updating the app, verify or re-apply the accessibility service
enablement (procedures in [PERMISSIONS.md](PERMISSIONS.md)). If `dumpsys accessibility`
shows the service under `Binding services` (or `dumpsys activity services` shows
`DEAD` connections) instead of `Bound services`, remove and re-add
`com.phonedex.agent/com.phonedex.agent.accessibility.PhoneDexAccessibilityService` in
`enabled_accessibility_services` (preserving other services).

## Device setup (reference)

```bash
SERIAL=<device-serial>

adb -s $SERIAL shell pm grant com.phonedex.agent android.permission.RECORD_AUDIO
adb -s $SERIAL shell pm grant com.phonedex.agent android.permission.READ_CONTACTS
adb -s $SERIAL shell pm grant com.phonedex.agent android.permission.POST_NOTIFICATIONS
adb -s $SERIAL shell appops set com.phonedex.agent SYSTEM_ALERT_WINDOW allow

cur=$(adb -s $SERIAL shell settings get secure enabled_accessibility_services | tr -d '\r')
case "$cur" in
  *com.phonedex.agent/com.phonedex.agent.accessibility.PhoneDexAccessibilityService*) ;;
  *) adb -s $SERIAL shell "settings put secure enabled_accessibility_services '${cur}:com.phonedex.agent/com.phonedex.agent.accessibility.PhoneDexAccessibilityService'" ;;
esac
adb -s $SERIAL shell settings put secure accessibility_enabled 1
```

Do **not** use `am force-stop com.phonedex.agent` if you want to keep the accessibility
service enabled; Android removes force-stopped packages from
`enabled_accessibility_services`. Launch with
`am start -n com.phonedex.agent/.MainActivity` instead.

## Wake-word assets

Bundled under `android/app/src/main/assets/kws/` from the standard Sherpa-ONNX
GigaSpeech KWS archive (`sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2`):

- `encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx` — standard encoder, SHA-256
  starts with `1e721676`. **Do not replace this with the mobile-optimized encoder from
  other sherpa-onnx release assets**: it produces
  `Input shape:{17,1,128}, requested shape:{8,2,1,128}` in `onnxruntime` and aborts
  with SIGABRT (upstream `k2-fsa/sherpa-onnx` issue #4443).
- `decoder-epoch-12-avg-2-chunk-16-left-64.onnx`,
  `joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx`, `tokens.txt`, `bpe.model`.
- `keywords.txt` (active wake phrase `▁HE Y ▁PH ONE :1.5 #-0.5 @Hey_Phone`),
  `keywords_raw.txt`, `test_wavs/` included for the instrumented KWS test.

## Manual smoke check

```bash
adb -s $SERIAL shell am start -W -n com.phonedex.agent/.MainActivity
adb -s $SERIAL logcat -d -b crash -v brief | tail -20   # expect empty
```
