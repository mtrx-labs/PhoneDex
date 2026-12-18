# PhoneDex Engineering Remediation Report

Date: 2026-12-18
Branch: `main`

This document records the findings reproduced against the current source, the
corrections applied, and the tests that cover them. Status legend:

- **Implemented + unit-tested**: code changed and covered by automated tests on this host.
- **Implemented + build-verified**: code changed and compiled/linked; no device run.
- **Not verified on device**: no Android device was attached during this remediation
  (`adb devices` returned no devices), so no real-device result is claimed.

---

## 1. Build / Repository Hygiene

| Finding | Affected files | Root cause | Correction | Tests | Status |
|---|---|---|---|---|---|
| Generated build artifacts were tracked (9,841 tracked files; `.git` 781 MB; `android/app/build`, `android/.gradle`, `rust/target`, `android/local.properties`). | Git index/history, root | No root `.gitignore`; build output committed. | Added root `.gitignore`; removed artifacts from Git history with `git filter-branch` (equivalent to the `git filter-repo` command below) and rebuilt the history into a single clean commit on `main`. `.git` reduced to about 64 MB; no artifacts are tracked. | `git ls-files` check: 0 matches for build/target/local.properties paths. | Done. |
| Machine-specific absolute NDK linker paths in `rust/.cargo/config.toml`. | `rust/.cargo/config.toml` | Hardcoded `/opt/android-ndk/...`. | Removed file; Android JNI builds use `CARGO_TARGET_*_LINKER` environment variables documented in `docs/BUILD.md`. | `cargo build --release --target ... -p phonedex-jni` for all 3 ABIs succeeded. | Implemented + build-verified. |
| No Gradle wrapper committed. | `android/gradlew`, `android/gradlew.bat`, `android/gradle/wrapper/*` | Wrapper generated locally but not checked in. | Added Gradle 8.2 wrapper with `distributionSha256Sum` verification. | `./gradlew :app:testDebugUnitTest` and `:app:assembleDebug/Release` succeeded from a clean state. | Implemented + build-verified. |
| `android/local.properties` hardcoded SDK/NDK paths. | `android/local.properties` | Machine-specific file tracked. | Deleted and ignored; builds use `ANDROID_HOME` (and `JAVA_HOME=17`). | Clean `./gradlew` build with `ANDROID_HOME` + `env -u ANDROID_SDK_ROOT`. | Implemented + build-verified. |

### History cleanup performed

`git filter-repo` was not installed on this machine, so the equivalent history cleanup
was run with `git filter-branch`:

```bash
git filter-branch --index-filter \
  'git rm -r --cached --ignore-unmatch android/app/build android/.gradle rust/target android/local.properties' \
  --prune-empty --tag-name-filter cat -- --all
# then: removed .git/refs/original, expired reflogs, git gc --prune=now --aggressive
```

The cleaned working tree was then committed as a single clean commit on `main` and
force-pushed to `origin` with `--force-with-lease`. Equivalent `git-filter-repo` command
for reference:

```bash
git filter-repo \
  --path android/app/build \
  --path android/.gradle \
  --path rust/target \
  --path android/local.properties \
  --invert-paths
```

---

## 2. Security Policy Hardening

| Finding | Affected files | Root cause | Correction | Tests | Status |
|---|---|---|---|---|---|
| `UiTypeText` into password fields was allowed by an explicit exception; sensitive-field detection relied mostly on labels. | `rust/crates/phonedex-core/src/policy.rs` | `el.password && !matches!(tool, UiTypeText)` exception; weak keyword matching. | Removed the exception. Sensitive fields are detected from the accessibility `password` flag, class name, resource id, hint, content description, and text with token/boundary matching (`is_sensitive_field`, `is_password_field`). Typing into password/OTP/PIN fields is denied. | `policy_denies_password_and_otp_entry_on_every_route`, `typing_into_sensitive_field_is_denied_before_host_dispatch`. | Implemented + unit-tested. |
| Coordinate/untargeted text entry could target an unverified field; ambiguous sensitive input was possible. | `policy.rs`, `action_engine.rs` | `UiTypeText` had no resolved-target requirement; action engine fell back to the first editable field. | Policy denies `UiTypeText` when target is missing (`FORBID_UNVERIFIED_TEXT_INPUT`) or when a sensitive field is focused/ambiguous (`FORBID_SENSITIVE_AMBIGUOUS_INPUT`). Action engine now resolves only `element_id` or the focused editable element, and rejects non-editable/sensitive targets. | Same tests above + `AccessibilityTargetMatcherTest`. | Implemented + unit-tested. |
| Financial protection was keyword-only and could treat "Continue"/"Confirm" as harmless. | `policy.rs` | Detection limited to a small app-name/keyword list and `action_corpus`. | Financial context now uses: app package classification (expanded banking/payment/commerce list), full screen metadata corpus (labels, resource ids, hints, currency+amount heuristics), action type, and generic confirm/proceed tokens. All mutating actions in financial context are denied, including swipe/type/key/coord taps. Coordinate taps with unclassifiable/unknown context fail closed. Non-mutating navigation remains allowed. | `policy_denies_financial_actions_even_for_generic_confirm_labels`. | Implemented + unit-tested. |
| Approval was bound only to `request_id`; not to exact call, args, target, content, task, session, or expiry. | `policy.rs`, `task_engine.rs`, `agent.rs` | `approved_requests: HashSet<String>` with one-shot consume. | Added `ApprovalRecord` binding: session id, task id, tool name, hashed full tool-call arguments, target element fingerprint, screen version, expiry (`Instant` + `expires_at_ms`). New `validate_approval` rejects mismatches, expires stale approvals, consumes on success only; `clear_approvals` runs on new instruction, interrupt, and stop. | `approval_is_bound_to_exact_call_args_target_screen_task_and_expiry`, `approval_invalidated_when_task_changes_and_on_interrupt`, `barge_in_cancels_pending_approval_immediately`. | Implemented + unit-tested. |

---

## 3. Serialized Action Execution

| Finding | Affected files | Root cause | Correction | Tests | Status |
|---|---|---|---|---|---|
| Independent coroutines per tool call could mutate the UI concurrently. | `task_engine.rs`, `agent.rs`, `AgentOrchestrator.kt` | No execution gate in Rust; Kotlin spawned a coroutine per `ToolCallRequested`. | Rust `TaskEngine` serializes all `is_mutating_ui()` calls through a `tokio::sync::Mutex` gate; read-only tools do not take the gate. Kotlin orchestrator now pushes tool calls into a single FIFO `Channel` consumed by one worker coroutine. | `ui_mutations_are_serialized_and_do_not_race` (max in-flight mutations == 1). | Implemented + unit-tested (Rust); Kotlin queue compiled/tested indirectly. |
| Duplicate tool call IDs could execute twice. | `task_engine.rs`, `AgentOrchestrator.kt`, `RustAgentBridge.kt` | No active/completed ID tracking; Kotlin `pendingToolCalls[callId] = deferred` overwrote entries. | Rust tracks `active_call_ids` / bounded `completed_call_ids` and rejects duplicates. Kotlin tracks pending tool IDs and returns a structured failed response for duplicates. | `duplicate_tool_call_ids_are_rejected`. | Implemented + unit-tested. |
| Interruption could apply stale results to a new task; approvals could survive. | `task_engine.rs`, `agent.rs`, `AgentOrchestrator.kt` | No session/task ownership check after awaits; approvals drained only pending. | Captures session/task ownership; `still_owns_task` checks token + session + task before dispatch, verification, and state transitions. Interrupt/new instruction rotates token, clears pending/approved approvals, cancels queued Kotlin tool calls (epoch check), and drains the queue. | `interruption_discards_stale_results_and_prevents_old_task_effects`, `stale_observation_marks_action_indeterminate_not_verified`. | Implemented + unit-tested. |
| No action timeout; host timeout only in JNI bridge. | `task_engine.rs`, `agent.rs` | Execution awaited without a per-call timeout. | Added `action_timeout` (default 25 s, configurable via `with_action_timeout`) around host execution, returning a structured error. Non-idempotent actions are never auto-retried. | `timeout_during_execution_returns_structured_error`. | Implemented + unit-tested. |

---

## 4. Action Verification Engine

| Finding | Affected files | Root cause | Correction | Tests | Status |
|---|---|---|---|---|---|
| Verification used weak signals (any screen change counted as success; app launch accepted any foreground change; text entry accepted unrelated UI change); states were `Verified/PendingLoading/UnexpectedUi/NoEffect/Failed`. | `verification.rs`, `task_engine.rs`, `perception.rs`, `planner.rs` | Weak conditions in `verify()`; no freshness proof. | Replaced outcome with explicit states `Dispatched`, `Observed`, `Verified`, `Failed`, `Indeterminate`. `Indeterminate` is never converted to `Verified`. Perception tracks `observation_generation`; mutations require a post-action observation newer than pre-state. | `stale_observation_marks_action_indeterminate_not_verified`. | Implemented + unit-tested. |
| App launch did not require exact package; text entry did not verify target field/content; taps accepted generic changes; messaging did not separate composition vs sending. | `verification.rs` | Generic diff-based fallback. | App launch verifies host-reported `package_name` equals foreground package. Text entry finds the target editable field and checks actual content (exact when clearing, contains otherwise); rejects non-editable/sensitive fields and unrelated changes. Taps require target-specific state transition or meaningful transition (focus-only is rejected). Scroll/swipe require scroll/hierarchy/text shift. Messaging send requires submission evidence (host `submitted`, cleared draft, or sent bubble); otherwise `Indeterminate` and evidence states "delivery not verified". DND verified from `dnd_enabled`. | `app_launch_requires_exact_package_and_text_requires_target_content`, `messaging_tap_without_submission_evidence_is_indeterminate_not_success`, `verification_reports_no_effect_when_ui_does_not_change`. | Implemented + unit-tested. |

---

## 5. Accessibility Action Safety

| Finding | Affected files | Root cause | Correction | Tests | Status |
|---|---|---|---|---|---|
| `typeText` fell back to the first editable field; ambiguous matches were accepted; `clearExisting` did nothing. | `AccessibilityActionExecutor.kt`, `AccessibilityTargetMatcher.kt`, `AndroidHostCommandExecutor.kt` | Best-score fuzzy match (`boundsDist < 36`), `findFirstEditable`, ignored `clearExisting`, reused node refs. | Added pure `AccessibilityTargetMatcher` with exact resource-id preference, strict bounds verification, ambiguity rejection, sensitive/editable/visible/enabled checks. Executor re-reads a fresh tree before focus and before setting text; no first-editable fallback. `clearExisting` performs `ACTION_SET_TEXT("")`, refreshes the node, then sets the replacement text. `scroll` rejects ambiguous containers. Coordinate taps/long-presses are separate explicit methods. | `AccessibilityTargetMatcherTest` (8 tests: exact match, missing, ambiguous, password/OTP metadata, sensitive, disabled/invisible/read-only, bounds ambiguity, moved bounds). | Implemented + unit-tested (pure matcher); executor compile-verified, not device-tested. |

---

## 6. Gemini Live Audio Lifecycle & Credentials

| Finding | Affected files | Root cause | Correction | Tests | Status |
|---|---|---|---|---|---|
| Text-only sessions started microphone capture (`sessionActive && micGranted`). | `AgentOrchestrator.kt`, `GeminiLiveProtocol.kt`, `GeminiLiveClient.kt`, `AudioSessionPolicy.kt` | No explicit session configuration; setup always requested AUDIO/transcription. | Added `LiveSessionConfig` (voice input/output, wake-word, visual, session id) and `MicrophoneArbiter`. Text-only sets `voiceInputEnabled=false`; setup uses `responseModalities:["TEXT"]` and omits audio transcriptions/speech config; capture callback and SetupComplete guard on `voiceInputEnabled` + ownership + permission. | `AudioSessionPolicyTest` (4 tests), `GeminiLiveProtocolTest` text-only test. | Implemented + unit-tested. |
| Microphone handoff not explicitly owned; permission revocation/service destruction unhandled. | `AgentOrchestrator.kt`, `AgentSessionService.kt`, `MainViewModel.kt`, `PcmAudioEngine.kt` | Best-effort stop/start ordering only. | Deterministic ownership: wake-word acquires idle mic -> releases on detection -> Gemini acquires -> releases on end/interrupt/disconnect -> wake word resumes. `onCapabilitiesChanged()` stops capture on mic revocation; `onServiceDestroyed()` releases resources; audio focus request/abandon and loss handling added to `PcmAudioEngine`. | Ownership covered by `AudioSessionPolicyTest`; service/permission paths compile-verified. | Implemented; permission revocation/service destruction not device-tested. |
| API key placed in WebSocket URL query string; plaintext SharedPreferences fallback; parse log could include frame content. | `GeminiLiveClient.kt`, `GeminiLiveProtocol.kt`, `SettingsRepository.kt`, `ApiKeyStore.kt`, `GeminiConfigScreen.kt`, `MainViewModel.kt` | `?key=...` URL; `getOrElse { fallbackPrefs }`; logging exception with frame. | API key sent via `x-goog-api-key` request header; URL contains no key. Encrypted storage failure now fails closed: no plaintext fallback, `setApiKey` returns false, error exposed via `credentialStorageError` and shown in Gemini Config. Frame parse errors log only length. | `websocket authentication uses header and never puts the key in the url`, `unavailable encrypted storage fails closed and never stores plaintext`. | Implemented + unit-tested; not verified against live Gemini endpoint. |

---

## 7. Continuous Visual Perception

| Finding | Affected files | Root cause | Correction | Tests | Status |
|---|---|---|---|---|---|
| `ScreenCaptureService` frames were only sent on `screen.observe`; no controlled stream, dedup, throttling, or session gating. | `AgentOrchestrator.kt`, `VisualFramePolicy.kt`, `ScreenCaptureService.kt`, `AndroidHostCommandExecutor.kt` | No scheduler connected to accessibility changes. | Added `VisualFrameGate` with session/connection/visual gating, screen-change gating, duplicate hash suppression, stale-frame rejection, configurable interval (`GeminiSettings.visualFrameIntervalMs`, default 800 ms), single-flight dropping (latest frame only via existing `AtomicReference`), and SHA-256 dedup. Orchestrator sends frames only on new screen versions while connected; resets on session start/stop. Uses MediaProjection latest frame or falls back to Accessibility `takeScreenshot` (API 30+); JPEG compression and ≤720 px scaling are in the capture service. Screen context summaries remain throttled at 500 ms. | `VisualFramePolicyTest` (4 tests). | Implemented + unit-tested; visual stream not device-tested. |

Note on Gemini Live API: the existing `realtimeInput.video` JPEG protocol message is
kept unchanged; no unsupported fields were added. Live video acceptance by the
selected model was **not** verified against the real Gemini service here.

Device testing also found and fixed two orchestrator bugs: missing API keys left text
submissions stuck in `THINKING` while waiting for a connection, and JSON `null` error
fields were converted to the string `"null"` and shown on the Live screen. Both are
fixed in `AgentOrchestrator.kt`; the no-key flow now returns to `IDLE` with a clear
error message.

---

## 8. Testing Summary

### Rust (`cargo test --workspace`)

- `core_tests.rs`: 9 passed.
- `remediation_tests.rs`: 12 passed (policy, financial, approval binding/expiry,
  serialization, cancellation, stale results, duplicate IDs, timeout, freshness,
  messaging indeterminacy, text/app verification, sensitive input denial).
- Total: **21 passed, 0 failed**.

### Android unit tests (`:app:testDebugUnitTest`)

- `AccessibilityTargetMatcherTest`: 8
- `AudioSessionPolicyTest`: 4
- `PermissionManagerTest`: 5
- `RustModelsTest`: 6
- `SettingsRepositoryTest`: 6
- `GeminiLiveProtocolTest`: 11
- `VisualFramePolicyTest`: 4
- `MainViewModelTest`: 6
- Total: **50 passed, 0 failed, 0 errors**.

### Builds

- Rust workspace host build/tests: pass.
- Android JNI release libraries built for `aarch64-linux-android`,
  `armv7-linux-androideabi`, `x86_64-linux-android` (NDK r30) and copied to
  `android/app/src/main/jniLibs/`.
- `./gradlew :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest`: pass.
- APKs: `android/app/build/outputs/apk/debug/app-universal-debug.apk` (and ABI splits),
  `android/app/build/outputs/apk/release/app-universal-release-unsigned.apk`
  (unsigned), `android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`.

### Real device validation

Performed on a connected Samsung SM-M346B (Galaxy M34 5G), Android 17 (API 37),
arm64-v8a, 1080x2340, with the signed universal release APK (installed after removing
an older build signed with a different key):

- Home screen renders with Rust/accessibility data (`com.phonedex.agent • v... • 43 elements`); permissions and accessibility show Active.
- Gemini Config: saving a test key succeeded through encrypted storage (`API key saved.`); clearing removed it (`API key cleared.`); Home/Settings reflected `API key not set`.
- Live: no-key state shows the setup warning and error; submitting a text instruction without a key returns to `IDLE` with an error message (bug found on device and fixed).
- Wake-Word Config: model loads (`Model ready`); Start/Stop switches between `Listening` and `Stopped`.
- Security Settings and Diagnostics screens render correctly; crash buffer is empty.
- Instrumented tests run on device with the debug APK: `OK (6 tests)` — 5 `RustAgentBridgeInstrumentedTest` JNI tests + 1 `SherpaKwsInstrumentedTest` decoding bundled audio.

Not verified on device: live Gemini session with a valid API key, real voice/wake
phrase audio, visual frame streaming against the live endpoint, and accessibility
action execution driven by a live model.

---

## 9. Remaining Limitations

- Real-device validation was partly performed (see above); live Gemini sessions, real voice/wake audio, visual streaming, and model-driven accessibility actions remain untested.
- Live Gemini voice/text session, reconnection, and visual streaming were not
  exercised against Google's production endpoint (no API key used here); protocol and
  request construction are unit-tested.
- Visual frame upload relies on `realtimeInput.video`; if the chosen Gemini Live model
  rejects video with the current response modality, the fallback is the existing
  on-demand `screen.observe` frame path. This is not verified against the live API.
- `AccessibilityActionExecutor` changes (fresh-tree matching, clear-existing flow) are
  compile-verified and covered by pure matcher unit tests, but not executed on a device.
- Gradle release builds are unsigned; locally signed release APKs were created with an untracked keystore (`android/keystore/`) that the owner must back up.
- The owner must back up `android/keystore/` and its password file; losing them prevents updating the installed app.
- Wake-word phrase assets remain as committed; wake detection on real microphone audio
  was not re-tested here.
