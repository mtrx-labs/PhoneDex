# PhoneDex

PhoneDex is a voice-first Android computer-use agent ("Skydive for Android"): a Jetpack Compose app backed by a deterministic Rust safety/execution core, real Android Accessibility perception and actions, MediaProjection screen capture, Gemini Live voice + tool calling, and a local Sherpa-ONNX "Hey Phone" wake-word engine.

The agent runs a continuous **observe → plan → act → verify → replan** loop, supports barge-in and multi-app workflows, and routes every action through a local policy gate that requires confirmation for messaging/sharing/deleting/calling and hard-denies payments, OTP/password entry, security bypass, and data exfiltration.

## Features

- **Voice-first live agent session** via local "Hey Phone" wake word (Sherpa-ONNX KWS), push-to-talk orb, or text instruction. Barge-in interrupts the current task and cancels pending approvals.
- **Real screen perception**: accessibility snapshot extraction (root + system dialog windows), incremental diffing and element indexing in Rust, stale-screen-version checks before actions, optional MediaProjection visual frames (or Android 11+ `AccessibilityService.takeScreenshot` fallback).
- **Gemini Live API** (`v1beta` `BidiGenerateContent`) over OkHttp WebSocket: streaming 16 kHz PCM input, 24 kHz PCM output, input/output transcriptions, system instructions, session resumption, and JSON function declarations/tool calls/responses. Protocol message building and parsing live in the pure, unit-tested `GeminiLiveProtocol`.
- **Rust core via JNI** (`libphonedex_jni.so`): agent, session, planner, perception, screen model, action engine, verification, policy, tool registry, event bus, conversation, audit, and error types. Android DTOs mirror the serde JSON contracts.
- **Deterministic policy engine**: configurable confirmation gates (messages, deletes, sharing, calls) with recipient/message preview, auto-allow navigation/open/search/scroll/DND when permitted, and immutable hard bans that cannot be disabled by settings, remote config, or model instructions.
- **Floating overlay**: session capsule, pause/resume/stop/mute controls, approval prompt, and visual target annotations rendered from Rust action events.
- **Premium dark-first Compose UI** with 10 screens: Home, Live, Conversation History, Gemini Config, Wake-Word Config, Permissions & Capabilities, Agent Settings, Security Settings, Execution History, and Diagnostics.
- **Local history and settings**: Room (`phonedex_history.db`) for conversation turns and execution/audit records; DataStore for settings; encrypted SharedPreferences for the Gemini API key (fails closed if encrypted storage is unavailable; no plaintext fallback).
- **Multi-ABI packaging**: arm64-v8a, armeabi-v7a, x86_64 plus universal APKs. Native libs are packaged with legacy extraction so they load on 16 KB page-size Android devices.

## Architecture at a glance

```
┌──────────────────────────── Jetpack Compose UI ────────────────────────────┐
│ Home · Live · History · Gemini Config · Wake-Word · Permissions · Settings │
└─────────────────────────────────┬──────────────────────────────────────────┘
                                  │ StateFlow / UDF (MainViewModel)
┌─────────────────────────────────▼──────────────────────────────────────────┐
│                           AgentOrchestrator                                │
│  settings observers · Rust events · host command execution · overlay sync  │
└───────┬──────────────────┬───────────────────┬───────────────────┬─────────┘
        │ JNI              │ OkHttp WS         │ flows             │ MediaProjection
┌───────▼────────┐  ┌──────▼─────────┐  ┌──────▼─────────┐  ┌──────▼─────────┐
│  Rust core     │  │ Gemini Live    │  │ Accessibility  │  │ Audio / Wake   │
│  phonedex-core │  │ Gemini LiveClient│  │ Service        │  │ Word (Sherpa)  │
│  phonedex-jni  │  │ Protocol layer │  │ + tree extract │  │ PcmAudioEngine │
└────────────────┘  └────────────────┘  └────────────────┘  └────────────────┘
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for component and data-flow details.

## Repository layout

```
android/                     Android app (Gradle Kotlin DSL, AGP 8.2.2, Kotlin 1.9.24)
  app/src/main/java/...      Compose UI, orchestrator, accessibility, Gemini, audio, overlay
  app/src/main/assets/kws/   Sherpa-ONNX KWS models, keywords file, test WAVs
  app/src/main/jniLibs/      Prebuilt Rust JNI libraries for 3 ABIs
  app/src/test/              JVM unit tests (50 tests)
  app/src/androidTest/       On-device instrumented tests (6 tests; not run in latest remediation)
rust/                        Rust workspace: phonedex-core + phonedex-jni
docs/                        Architecture, build, permissions, security documentation
Agent.md                     Existing repository guidelines (preserved)
```

## Build and test

The Gradle 8.2 wrapper is committed with distribution SHA-256 verification. See [docs/BUILD.md](docs/BUILD.md) for prerequisites, environment variables, and native library rebuild steps.

```bash
# Rust core tests (21 tests)
cargo test --workspace --manifest-path rust/Cargo.toml

# Android unit tests + debug/release APKs
cd android
JAVA_HOME=/path/to/jdk-17 ANDROID_HOME=/path/to/android-sdk \
  ./gradlew :app:testDebugUnitTest --rerun-tasks :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

APK outputs are under `android/app/build/outputs/apk/`:

- Debug (installable): `debug/app-arm64-v8a-debug.apk` (also `armeabi-v7a`, `x86_64`, `universal`)
- Test APK: `androidTest/debug/app-debug-androidTest.apk`
- Release (unsigned): `release/app-arm64-v8a-release-unsigned.apk` (also other ABIs + universal). Sign with `apksigner` before installing.

## Install and configure on a device

```bash
adb install -r android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
```

Grant permissions and enable the accessibility service using the exact adb flow in [docs/PERMISSIONS.md](docs/PERMISSIONS.md). Then open **PhoneDex**:

1. **Gemini Config** → paste your Gemini API key → **Save API Key**. (Required for live sessions; not needed to explore screens or run offline tests.)
2. **Permissions & Capabilities** → verify runtime permissions, overlay, DND access, and **Accessibility Service: Active**.
3. **Wake-Word Config** → optionally **Start Listening** for local "Hey Phone" detection, or use the Live screen orb/text input as push-to-talk fallback.
4. **Live** → tap the orb for push-to-talk, type an instruction, or speak after "Hey Phone". Existing prompts like "Open Settings and go to Bluetooth" are available as quick starts.
5. During execution, sensitive actions (send/share/delete/call) show a confirmation card with recipient and exact message preview. Approve or deny; all decisions are written to Execution History and Diagnostics.

## Security and privacy

- All tool calls, including Gemini function calls, are evaluated by the Rust `PolicyEngine` before the Android host executes them.
- Hard-banned categories (payments/transfers, OTP/password/credential entry, lockscreen/security bypass, exfiltration) return a deterministic denial that cannot be overridden from the UI or by the model.
- The Gemini API key is stored with AndroidX Security Crypto (`EncryptedSharedPreferences`, AES256-GCM/SIV). If encrypted storage cannot be initialized, saving fails closed with an error and no plaintext fallback is used. The key is sent in the `x-goog-api-key` header, never in the URL. Audio and screen context are sent only to the Gemini Live endpoint while a live session is active.
- Full security model and auditable artifacts: [docs/SECURITY.md](docs/SECURITY.md).

## Verified status (2026-12-18 remediation)

Verified on this build host:

| Check | Result |
|---|---|
| `cargo test --workspace --offline` | 21 passed, 0 failed (9 core + 12 remediation) |
| `./gradlew :app:testDebugUnitTest --offline` | 50 tests across 8 suites, 0 failed / 0 errors / 0 skipped |
| `./gradlew :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest --offline` | BUILD SUCCESSFUL |
| Rust JNI release builds for arm64-v8a / armeabi-v7a / x86_64 | Succeeded with NDK r30 linkers via environment variables |
| Signed universal release APK on Samsung SM-M346B (Android 17) | Installed, launched, key save/clear, wake-word start/stop, security/diagnostics screens, empty crash buffer |
| Instrumented tests on device (debug APK) | `OK (6 tests)` (5 Rust JNI + 1 Sherpa KWS) |

See [docs/REMEDIATION.md](docs/REMEDIATION.md) for the full findings, fixes, test mapping, and remaining limitations.

### Known limitations / not verified in this environment

- **Device validation** covered install, UI screens, encrypted key save/clear, no-key text flow, wake-word start/stop, and instrumented JNI/KWS tests. Model-driven accessibility actions, live mic handoff during a connected session, and overlay annotations were not exercised on device.
- **Live Gemini voice/text session end-to-end** (real network audio with a valid API key) was not exercised here; protocol, header auth, and text-only setup are covered by unit tests.
- **Visual frame streaming** uses `realtimeInput.video`; acceptance by the live Gemini model was not verified against the production endpoint.
- **Release APK is unsigned** (debug-signed debug APK is installable as-is).
- Test device force-stop disables the accessibility service by Android design; re-enable it via Settings/adb after force-stopping the app.

## Documentation

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — components, data flows, Rust/JNI contract, perception, audio, Gemini Live, storage.
- [docs/BUILD.md](docs/BUILD.md) — toolchain, exact build/test commands, native library builds, APK locations, device test setup.
- [docs/PERMISSIONS.md](docs/PERMISSIONS.md) — permission rationale, accessibility service setup, adb commands.
- [docs/SECURITY.md](docs/SECURITY.md) — policy engine, confirmation gates, immutable bans, audit trail, privacy.
- [docs/REMEDIATION.md](docs/REMEDIATION.md) — remediation findings, fixes, tests, and remaining limitations.

## License

Apache License 2.0. See [LICENSE](LICENSE).
