# PhoneDex Architecture

## 1. System Overview

PhoneDex is a native Android application (Kotlin + Jetpack Compose) plus a Rust core linked as a JNI shared library (`libphonedex_jni.so`). The design keeps all portable agent logic, screen modeling, verification, and safety policy in Rust, while Android-specific I/O (accessibility, audio, MediaProjection, overlays, app launching, contacts, notifications) stays behind a narrow host-command interface implemented in Kotlin.

```
Gemini Live API (WebSocket)
        │ setup / audio / text / toolCall / toolResponse
        ▼
GeminiLiveClient (OkHttp) ──► GeminiLiveProtocol (pure JSON build/parse)
        │ events                                  ▲
        ▼                                         │ tool responses
AgentOrchestrator (singleton, application scope) │
   │  ├── RustAgentBridge (JNI) ──► Rust core (agent, session, planner,
   │  │                              perception, screen_model, action_engine,
   │  │                              verification, policy, tool_registry,
   │  │                              event_bus, conversation, audit)
   │  ├── PhoneDexAccessibilityService ──► RawScreenSnapshotDto ──► Rust perception
   │  ├── AndroidHostCommandExecutor  ◄── host commands from Rust ──► Accessibility / OS
   │  ├── PcmAudioEngine (mic capture / playback)
   │  ├── SherpaWakeWordEngine (local KWS)
   │  └── FloatingOverlayController (capsule + annotations + approvals)
        │
        ▼ StateFlow
MainViewModel ──► MainUiState ──► Jetpack Compose screens
```

## 2. Android Presentation Layer

- **`MainActivity`** hosts the Compose tree and requests runtime permissions via `ActivityResultContracts.RequestMultiplePermissions`. A lifecycle observer refreshes capability state on `ON_RESUME`.
- **`MainViewModel`** combines six flows into `MainUiState` using unidirectional data flow:
  - `AgentOrchestrator.sessionSnapshot`
  - `FloatingOverlayController.uiModel`
  - capability snapshot (`PermissionManager`)
  - settings (`SettingsRepository`: API key, Gemini, wake-word, agent, security policy)
  - Room history (`HistoryRepository`: conversation turns + execution records)
- **`PhoneDexRoot`** is the Navigation Compose host with bottom navigation (Home, Live, History, Settings) and routes to all 10 screens: Home, Live, Conversation History, Gemini Config, Wake-Word Config, Permissions & Capabilities, Agent Settings, Security Settings, Execution History, Diagnostics.
- UI is dark-first Material 3 with a custom PhoneDex theme (`Theme.kt`), shared components (`AgentComponents.kt`, `ScreenScaffold.kt`).

## 3. AgentOrchestrator

`AgentOrchestrator` is the only stateful coordinator between subsystems. On creation (application-scoped singleton) it:

1. Ensures the Rust bridge is initialized.
2. Observes settings flows and forwards security policy updates to Rust.
3. Collects Rust events (screen updates, plans, actions, audit entries, approval requests, clarifications, verification failures, completion) and maps them to `LiveSessionSnapshot` + overlay state.
4. Collects Rust host commands and executes them via `AndroidHostCommandExecutor`, returning results to Rust.
5. Seeds accessibility perception immediately from the connected `PhoneDexAccessibilityService` and then collects the snapshot `SharedFlow` (which has `replay = 1` so a late subscriber never misses the latest frame).
6. Collects Gemini Live events (connected, setup complete, audio chunks, transcripts, tool calls, errors) and drives audio, history, Rust tool execution, and UI state.
7. Tracks mic level / mute / playback state and syncs overlay state.

Session lifecycle:

- `startLiveSession(withVoice)` rejects without an API key, stops the wake-word listener to release the mic, starts the foreground session notification service, optionally shows the floating capsule, computes Gemini settings and Rust-generated tool declarations, then connects the Gemini Live WebSocket.
- On `SetupComplete`, the orchestrator pushes a fresh accessibility snapshot to Rust/Gemini, starts PCM mic capture, and sets Rust session state to `listening`.
- `stopSession()` disconnects Gemini, stops audio, stops Rust, hides the overlay, and automatically resumes wake-word listening if enabled + mic granted.
- `pauseSession`, `resumeSession`, `toggleMute`, `interruptCurrentTask`, `respondToApproval`, `answerClarification`, and `submitTextInstruction` route directly to Rust/Gemini/audio.

## 4. Rust Core (`rust/crates/phonedex-core`)

Modules:

| Module | Responsibility |
|---|---|
| `agent.rs` | Top-level agent state machine: instruction submission, barge-in token rotation, snapshot ingestion, screen summary, pause/resume/stop, event emission |
| `session.rs` | Session identity and cancellation tokens (`interrupt_and_rotate_token`, `stop`) |
| `planner.rs` | Task planning / step representation and replanning hooks |
| `perception.rs` | Deduplicates snapshots, computes screen diffs, tracks screen version and foreground app |
| `screen_model.rs` | `UiElement`, screen state, visible element summaries, element lookup |
| `action_engine.rs` | Coordinate normalization/rotation handling, tool argument resolution, action construction |
| `verification.rs` | Post-action UI diff verification; detects no-effect actions and triggers replanning |
| `policy.rs` | Deterministic `PolicyEngine`, risk levels, confirmation requests, immutable forbidden-category bans |
| `tool_registry.rs` | Typed `ToolCall` enum, snake_case/dotted tool-name normalization, Gemini declarations |
| `tool_registry.rs` / `task_engine.rs` | Tool execution pipeline, approval wait/resume, unknown-tool error responses, host command dispatch |
| `event_bus.rs` | Typed agent events consumed by JNI/Android |
| `conversation.rs` | Conversation and transcript state |
| `audit.rs` | Append-only audit entry model |
| `errors.rs` | Typed errors |

### Execution loop

1. **Observe**: Android accessibility snapshots enter `perception.ingest_snapshot`; Rust increments `screen_version`, computes diffs, and builds a bounded `ScreenContextSummary` (default 45 elements, configurable up to app limits).
2. **Plan/Act**: Gemini calls a declared tool (e.g. `ui.tap`, `ui.type_text`, `apps.launch`). `ToolCall::from_gemini_call` parses and normalizes arguments; unknown tools/malformed variants return a structured `is_error` tool response rather than crashing.
3. **Policy**: `PolicyEngine::evaluate` checks immutable bans first, then confirmation gates, then allows low-risk navigation/read/scroll/DND actions.
4. **Execute**: Approved/allowed actions become host commands executed by `AndroidHostCommandExecutor`. Actions carry `expected_screen_version`; stale versions are rejected before touching the screen.
5. **Verify**: Android captures a fresh snapshot after the action; Rust compares diffs and reports verification status/no-effect so the model can replan. Faulty actions or unexpected dialogs are surfaced.
6. **Confirm**: Sensitive actions suspend in `awaiting_approval` until `respondToApproval` resumes execution or denies it; barge-in cancels pending approvals immediately.
7. **Complete**: `agent.complete_task` ends the task with summary and spoken response.

## 5. JNI Contract (`phonedex-jni` + `RustAgentBridge`)

`libphonedex_jni.so` exports JNI entry points used by `RustAgentBridge.kt`. Data crosses as JSON strings serialized/deserialized with kotlinx.serialization (`RustModels.kt`) and serde (`serde_json`), keeping contracts explicit and testable. Host commands flow Rust → JNI callback → `AndroidHostCommandExecutor` → JNI result.

Android-side model notes:

- `UiElement` fields include `id`, `text`, `class_name`, `clickable` (no `label` field); element lookup supports semantic text/description matching.
- `screen.get_element` snake_case aliases normalize to dotted names (`ui_tap` → `ui.tap`, etc.).
- Unknown tool calls yield `ToolExecutionResponse { is_error: true, result.error = "Invalid tool arguments: unknown variant ..." }`.

Instrumented test `RustAgentBridgeInstrumentedTest` exercises the real JNI library on-device against the Android DTO contracts.

## 6. Perception Pipeline

- **`PhoneDexAccessibilityService`** (manifest-exported with `BIND_ACCESSIBILITY_SERVICE`, config in `res/xml/accessibility_service_config.xml`):
  - On connect: creates `AccessibilityActionExecutor`, registers `instance`, schedules an immediate snapshot.
  - On accessibility events: tracks foreground package/activity and schedules snapshots (immediate for window-state changes, 85 ms debounce otherwise).
  - Exposes `snapshots` (`MutableSharedFlow(replay = 1, extraBufferCapacity = 15)`) and `captureSnapshotNow()`.
  - Also provides `captureCompressedScreenshot()` via `AccessibilityService.takeScreenshot` (Android 11+), downscaling to 720 px and JPEG-compressing at quality 62 when MediaProjection is unavailable.
- **`AccessibilityTreeExtractor`** builds a `RawScreenSnapshotDto`: active window root plus a cached non-PhoneDex system dialog root (so permission/overlay dialogs are visible), node bounds/text/description/resource-id/content flags/keyboard visibility, window title, foreground package fallback, and screen dimensions/rotation. Nodes are traversed defensively with node capping, and extraction handles transient null roots/windows while windows close.
- **`MediaProjectionPromptActivity` + `ScreenCaptureService`** implement the user-consent MediaProjection flow (foreground service type `mediaProjection`) and feed screenshot references when visual frames are enabled.
- Rust deduplicates unchanged snapshots and emits diffs, feeding both the model's screen context and post-action verification.

## 7. Android Action Host

`AndroidHostCommandExecutor` executes Rust host commands on the Android side:

- Semantic taps/long-presses by element id/label or coordinates, swipes, scrolls, typing (with clear/submit options), key events, back/home.
- App launch/switch by package or label (using PackageManager launcher intent lookup).
- Contacts search via `READ_CONTACTS` (only when invoked by the `contacts.search` tool).
- Device info and Do Not Disturb changes (using notification policy access).
- State-changing commands capture a fresh accessibility snapshot and return it in the host result so Rust can verify semantics and update screen version.

`AccessibilityActionExecutor` performs node-targeted accessibility actions and dispatches gestures through the accessibility service when needed.

## 7a. Continuous visual perception

Visual frames are gated by `VisualFrameGate`: only while a live session is active and connected, only when visual frames are enabled, only on screen changes, with duplicate-hash suppression, stale-frame rejection, configurable interval (`visualFrameIntervalMs`, default 800 ms), and latest-frame-only backpressure. Frames are JPEG-compressed and scaled to at most 720 px by `ScreenCaptureService`; the stream stops on session end. See `docs/REMEDIATION.md` for what was and was not verified.

## 8. Gemini Live Integration

- **`GeminiLiveProtocol`** (pure Kotlin, no Android/OkHttp imports) builds and parses all wire messages for `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent`:
  - Setup: normalized `models/...` path, `responseModalities` (`["AUDIO"]` for voice sessions, `["TEXT"]` for text-only with no speech config or audio transcriptions), uppercase `thinkingLevel`, speech config with voice name, input/output transcriptions, session resumption handle, system instruction (default PhoneDex prompt + optional user prompt), and Rust-generated function declarations.
  - Realtime input: base64 PCM16 16 kHz mono audio chunks; text instructions; screen context updates.
  - Realtime playback: 24 kHz PCM chunks.
  - Tool responses: function responses keyed by call id, including error payloads for invalid tools.
  - Server frame parsing: setup complete, audio data, transcriptions, tool calls, session resumption updates, errors.
- **`GeminiLiveClient`** owns the OkHttp WebSocket, reconnection/resumption state, active API key, and event flow; it delegates serialization/parsing to `GeminiLiveProtocol`.
- Screen context pushes are throttled to at most one every 500 ms while connected.

## 9. Audio and Wake-Word Pipeline

- **`PcmAudioEngine`** manages `AudioRecord` capture at 16 kHz mono PCM16 (chunked for Gemini) and `AudioTrack` playback of 24 kHz PCM chunks with mute/flush/tracking of mic level and speaking state.
- **`SherpaWakeWordEngine`** uses the Sherpa-ONNX `KeywordSpotter` with the GigaSpeech zipformer KWS model assets in `assets/kws/`:
  - `encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx` (standard model encoder — do **not** substitute the mobile-optimized encoder; it crashes `onnxruntime` in `Reshape` on this model).
  - `decoder-epoch-12-avg-2-chunk-16-left-64.onnx`, `joiner-...int8.onnx`, `tokens.txt`, `bpe.model`.
  - `keywords.txt`: `▁HE Y ▁PH ONE :1.5 #-0.5 @Hey_Phone` (configurable active phrase model file).
  - `AudioRecord` source `VOICE_RECOGNITION`, 16 kHz mono, 100 ms chunk loop (`ShortArray(1600)`), float normalization, decode + result check; resets stream on hit.
- **Microphone ownership handoff**: `MicrophoneArbiter` enforces explicit ownership (wake word → Gemini → wake word). Text-only sessions never capture the microphone. Permission revocation and service destruction stop capture; `PcmAudioEngine` requests/abandons audio focus and handles focus loss. Push-to-talk/text fallback remains available.
- Model initialization/decoding is proven on-device by `SherpaKwsInstrumentedTest` against bundled `test_wavs/0.wav`.

## 10. Overlay

`FloatingOverlayController` uses `WindowManager` with `TYPE_APPLICATION_OVERLAY` to show:

- A compact session capsule with pause/resume, mute, stop, and status indicators.
- Visual annotations (`OverlayAnnotationView`) for target bounds, tap points, and scroll indicators driven by Rust action/event data.
- An approval prompt when the policy engine awaits confirmation.

`AgentOrchestrator.syncOverlay()` maps `LiveSessionSnapshot` to the overlay UI model; everything is hidden when disabled or stopped.

## 11. Persistence

- **Room** (`phonedex_history.db`): `conversation_turns` and `execution_records` tables; exposed as flows and rendered in Conversation History / Execution History / Home counters.
- **DataStore Preferences** (`phonedex_settings`): Gemini model/voice/thinking/visual/system-prompt settings, wake-word settings, agent/perception settings, security policy toggles.
- **EncryptedSharedPreferences** (`phonedex_secure_prefs`): Gemini API key encrypted with AndroidX Security Crypto (AES256-SIV keys, AES256-GCM values). If hardware-backed keystore setup fails, the repository falls back to app-private SharedPreferences.

## 12. Concurrency & Compatibility

- All coroutines run on injected dispatchers (`@IoDispatcher`, `@DefaultDispatcher`, `@MainDispatcher`, `@ApplicationScope`) rather than hardcoded `Dispatchers.IO`; no disk/network work runs on the main thread.
- `minSdk 26`, `compileSdk/targetSdk 34`, Kotlin 1.9.24, AGP 8.2.2, Compose BOM 2024.06.00, Hilt 2.51.1, Room 2.6.1, OkHttp 4.12.0.
- Native libraries are packaged with `jniLibs.useLegacyPackaging = true` so the loader extracts page-aligned `.so` files on 16 KB-page devices (Android 15+ / verified on Android 17 API 37).
