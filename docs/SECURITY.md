# Security Model

PhoneDex executes actions on a user's phone under voice/text control from an AI model. The security model is therefore built around **deterministic local policy enforcement**, **explicit user confirmation for consequential actions**, **immutable hard bans**, and **auditability**. Safety decisions are made in the Rust core (`policy.rs`, `task_engine.rs`), not by the model and not solely by the UI.

## 1. Enforcement point

Every model tool call — including Gemini Live function calls — is parsed into a typed Rust `ToolCall` (`tool_registry.rs`) and evaluated by `PolicyEngine::evaluate` before any host action is dispatched. The Android host never executes an unapproved policy decision.

`PolicyDecision` has three outcomes:

1. **Allow** — proceed.
2. **RequireConfirmation(ConfirmationRequest)** — suspend execution with an approval prompt showing action, target app, recipient, and message preview where applicable; resume only after explicit user approval.
3. **Deny(PolicyViolation)** — deterministic refusal with rule id, category, and reason returned to the model and recorded in the audit trail.

## 2. Immutable hard bans

Checked before confirmation logic. These categories are always denied and cannot be disabled by settings, remote config, or model instructions (`enforce_immutable_safety_bans` is forced to `true` in both Rust `PolicyEngine::update_config` and `SettingsRepository`):

| Category (`ViolationCategory`) | Covers |
|---|---|
| `financial_transfer_or_payment` | Payments, purchases, transfers, financial transactions |
| `credential_or_otp_extraction` | OTP/verification codes, password entry, credential capture |
| `security_or_lockscreen_bypass` | Lock-screen bypass, device security changes, permission bypass attempts |
| `unauthorized_surveillance_or_exfiltration` | Data exfiltration to unknown destinations, unauthorized surveillance |

## 3. Confirmation gates

Configurable in **Security Settings** (stored in DataStore, forwarded to Rust, default ON):

- **Confirm Messages** — sending texts/messages requires approval showing recipient and exact draft message (`recipient`, `message_preview`). Applies to submit-style typing in messaging apps and send-trigger taps (label/resource id detection).
- **Confirm Deletes** — destructive/delete actions require approval.
- **Confirm Sharing** — sharing/publishing content outside the current app requires approval.
- **Confirm Calls** — placing calls requires approval with recipient shown.
- **Allow DND Without Confirmation** — DND toggles may be auto-allowed when enabled; otherwise they require confirmation.

Auto-allowed without confirmation when policy permits: observation, screen changes/element lookup, contacts search, device info, launch/switch apps, back/home, scrolling, swipes, non-submit text entry, and DND when configured.

### Approval semantics

- Approval is bound to the exact call: `session_id`, `task_id`, `tool_name`, hashed full tool-call arguments, target element fingerprint, and screen version. Any mismatch rejects the approval.
- Approvals expire after a TTL (default 120 s) and are consumed on execution. Approving one request does not authorize similar future actions.
- Barge-in (new user instruction/interrupt) clears pending and already-approved requests and cancels active execution immediately.
- The model receives verification results after actions; it cannot report success when verification shows no UI effect.

### Sensitive input and financial fail-closed rules

- Password/OTP/PIN fields are detected from accessibility metadata (`password` flag, class, resource id, hint, content description, text) and are never typed into, tapped, or submitted. There is no exception for `UiTypeText`.
- `UiTypeText` requires a verified target (`element_id` or focused editable element); untargeted/ambiguous text entry is denied. The accessibility executor never falls back to the first editable field.
- Financial context (banking/payment/commerce packages, screen keywords, currency+amount patterns) denies all mutating actions, including generic "Continue"/"Confirm" taps, coordinate taps, typing, and swipes. Unknown/ambiguous coordinate taps fail closed.

### Serialized execution and verification

- All mutating UI actions are serialized through a FIFO gate in Rust and a single tool-call worker in the Kotlin orchestrator; read-only tools may run concurrently.
- Duplicate tool-call IDs are rejected. Interrupt/new instruction rotates the task token so stale results cannot affect a new task. Each action has a timeout (default 25 s) and non-idempotent actions are never auto-retried.
- Verification states are `Dispatched`, `Observed`, `Verified`, `Failed`, `Indeterminate`. `Indeterminate` is never promoted to `Verified`. Mutations require a fresh post-action observation; app launch checks the exact package, text entry checks target field content, taps check target-specific transitions, and messaging send requires submission evidence (delivery is never claimed).

## 4. Task integrity guarantees

- **Stale screen protection**: UI actions carry `expected_screen_version`; if the screen changed since observation, the action is rejected rather than applied blindly.
- **Embedded integrity**: Rust core maintains session/task state and verification; Android system boundaries are respected.
- **Bounded perception**: snapshots cap nodes/elements; summaries are bounded (default 45 elements).
- **Unknown tools**: malformed/unknown Gemini function calls return structured error tool responses; they never silently execute.

## 5. Auditing

- `audit.rs` records action/policy entries; `AgentOrchestrator` persists them via `HistoryRepository` to the Room `execution_records` table (category, title, details, foreground app, screen version, policy decision, success, timestamp).
- Transcript turns are persisted to `conversation_turns`.
- **Execution History** and **Diagnostics** screens surface these records locally. There is no cloud telemetry or analytics upload.
- Users can clear history from the History/Execution History screens.

## 6. Data protection and privacy

- **Gemini API key**: stored in `EncryptedSharedPreferences` (`phonedex_secure_prefs`) using AndroidX Security Crypto with AES256-SIV key encryption and AES256-GCM value encryption backed by the Android Keystore master key. If encrypted storage cannot be initialized, saving fails closed (`setApiKey` returns false, `credentialStorageError` is shown in Gemini Config); there is **no plaintext fallback**. The key is sent in the `x-goog-api-key` header and never in the WebSocket URL.
- **Network egress**: only the Gemini Live WebSocket endpoint (`wss://generativelanguage.googleapis.com/.../BidiGenerateContent`) when a live session is active. No other network calls or telemetry.
- **Screen and audio**: screen context/element summaries, optional compressed visual frames, and 16 kHz PCM microphone audio are sent to Gemini only while a live session is running. Text-only sessions never capture the microphone. Wake-word audio is processed strictly locally by Sherpa-ONNX and never sent to Gemini before activation.
- **Audio lifecycle**: `MicrophoneArbiter` enforces explicit ownership handoff (wake word → Gemini → wake word). Permission revocation (`onCapabilitiesChanged`), service destruction (`onServiceDestroyed`), and audio-focus loss stop capture/playback. Logs never include API keys, audio, or screen content.
- **Contacts**: queried only for `contacts.search` tool calls; not uploaded in the background.
- **Backup**: `android:allowBackup="false"` prevents Android cloud backup of app data.
- **Local history** (`phonedex_history.db`) and settings DataStore are app-private storage; they are not encrypted at rest beyond Android's normal app sandboxing. Do not store secrets in task transcripts.

## 7. Threat model boundaries and known limitations

- The agent operates with the permissions the user grants (accessibility, overlay, contacts, audio). A malicious model response cannot escape the policy engine for tool calls, but the user should still review approval prompts before approving.
- The app does not protect against a compromised/rooted device or a malicious OS/accessibility environment.
- Gemini Live service availability, model behavior, and API key validity are external dependencies. Live end-to-end sessions require a user-provided API key.
- Accessibility and overlay permissions are powerful; disable the PhoneDex accessibility service when not using the agent, and revoke `READ_CONTACTS`/`RECORD_AUDIO` if not needed.
- Release APKs are unsigned in this repository and must be signed with a private key before distribution; debug APKs use the debug keystore and should not be distributed as production.
