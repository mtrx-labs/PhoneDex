# Permissions and Device Setup

PhoneDex needs several Android capabilities to observe the screen, execute semantic actions, capture audio, and draw its control overlay. Every permission is used only for its stated user-facing purpose.

## Manifest permissions

| Permission | Type | Purpose |
|---|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | Normal | Connect to Gemini Live WebSocket API and detect connectivity |
| `RECORD_AUDIO` | Runtime (dangerous) | Gemini Live voice input, push-to-talk, and local wake-word microphone capture |
| `MODIFY_AUDIO_SETTINGS` | Normal | Audio capture/playback configuration |
| `READ_CONTACTS` | Runtime (dangerous) | Only when a task invokes `contacts.search` (e.g., finding a recipient) |
| `POST_NOTIFICATIONS` | Runtime (dangerous, API 33+) | Foreground session/capture service notifications |
| `ACCESS_NOTIFICATION_POLICY` | Special access (DND) | Change Do Not Disturb mode when permitted by policy |
| `SYSTEM_ALERT_WINDOW` | Special access (overlay) | Floating session capsule, approval prompts, visual annotations |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `FOREGROUND_SERVICE_SPECIAL_USE` | Normal | Foreground services for live agent audio session, screen capture, and capsule |
| `WAKE_LOCK` | Normal | Keep session processing alive while active |
| Accessibility service binding (`BIND_ACCESSIBILITY_SERVICE` on `PhoneDexAccessibilityService`) | User-enabled in Settings | Screen structure perception and semantic accessibility actions |
| MediaProjection consent (runtime dialog) | User consent per capture grant | Screen visual frames via `ScreenCaptureService` |

## First-run setup in the app

Open **PhoneDex → Permissions & Capabilities** (or Settings → Permissions & Capabilities):

1. **Request Runtime Permissions** — grants microphone, contacts, and notifications through Android prompts.
2. **Accessibility Service** — tap to open Android Accessibility Settings, find PhoneDex (under Installed apps / Downloaded services), enable it, and confirm the system warning. When active, the row shows **Active** and Home displays a screen summary line (e.g. `com.phonedex.agent • v1 • 43 elements`).
3. **System Overlay** — tap to open "Display over other apps" and allow PhoneDex.
4. **Do Not Disturb Access** — tap to open notification policy access and allow PhoneDex (needed for DND actions).
5. **Screen Capture / MediaProjection** — when visual analysis is enabled, Android shows a MediaProjection consent dialog via the transparent helper activity; approval is required each capture grant.
6. **Gemini API Key** — Settings → Gemini Config. Stored encrypted on-device; required only for live sessions.

## adb setup (used for testing)

Replace `<SERIAL>` with your device serial (`adb devices`).

```bash
# Runtime permissions
adb -s <SERIAL> shell pm grant com.phonedex.agent android.permission.RECORD_AUDIO
adb -s <SERIAL> shell pm grant com.phonedex.agent android.permission.READ_CONTACTS
adb -s <SERIAL> shell pm grant com.phonedex.agent android.permission.POST_NOTIFICATIONS

# Overlay permission
adb -s <SERIAL> shell appops set com.phonedex.agent SYSTEM_ALERT_WINDOW allow

# Accessibility service — append rather than replace existing enabled services
cur=$(adb -s <SERIAL> shell settings get secure enabled_accessibility_services | tr -d '\r')
case "$cur" in
  *com.phonedex.agent/com.phonedex.agent.accessibility.PhoneDexAccessibilityService*) ;;
  *) adb -s <SERIAL> shell "settings put secure enabled_accessibility_services '${cur}:com.phonedex.agent/com.phonedex.agent.accessibility.PhoneDexAccessibilityService'" ;;
esac
adb -s <SERIAL> shell settings put secure accessibility_enabled 1

# Verify
adb -s <SERIAL> shell settings get secure enabled_accessibility_services
adb -s <SERIAL> shell dumpsys accessibility | grep -A4 "Bound services"
```

## Important operational notes

- **`am force-stop` disables the accessibility service**: Android removes a force-stopped package from the enabled accessibility list. After a force-stop you must re-enable it (Settings UI or the settings command above). Prefer `am start -n com.phonedex.agent/.MainActivity` or simply navigate back to the app.
- **Accessibility service must bind**: `enabled_accessibility_services` listing the component is necessary but the system must also bind it (`dumpsys accessibility` shows it under `Bound services`). PhoneDex seeds its Rust perception from the connected service on launch, so Home/Live show a screen summary as soon as the service is bound.
- **After an app update (`adb install -r`), the service can get stuck in `Binding services`** with dead system connections. If so, remove the PhoneDex component from `enabled_accessibility_services`, then add it back (keeping other services) and re-launch; it rebinds and snapshots resume. Toggling the PhoneDex accessibility service off/on in Android Settings does the same.
- **Contacts are read only on demand**: `READ_CONTACTS` is used only when the model calls the `contacts.search` tool; otherwise contact data is not accessed.
- **Overlay is optional**: if `SYSTEM_ALERT_WINDOW` is denied, in-app controls still work; only the floating capsule/annotations are unavailable.
- **Do Not Disturb**: without policy access, `device.set_dnd` host execution cannot change DND and the model receives an error result.
- **Microphone ownership is exclusive**: the local wake-word listener releases `AudioRecord` before Gemini Live starts, and resumes after the live session stops if wake word is enabled.

## Uninstall / reset

```bash
adb uninstall com.phonedex.agent
adb uninstall com.phonedex.agent.test
```
