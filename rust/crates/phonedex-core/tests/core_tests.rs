use async_trait::async_trait;
use phonedex_core::action_engine::{HostActionResult, HostCommand};
use phonedex_core::agent::PhoneDexAgent;
use phonedex_core::event_bus::AgentEvent;
use phonedex_core::policy::{
    PolicyDecision, PolicyEngine, SecurityPolicyConfig, ViolationCategory,
};
use phonedex_core::screen_model::{
    AccessibilityNodeInput, RawScreenSnapshot, RectBounds, ScreenDimensions,
};
use phonedex_core::session::AgentSessionState;
use phonedex_core::task_engine::HostBridge;
use phonedex_core::tool_registry::{gemini_function_declarations, ToolCall};
use serde_json::json;
use std::sync::{Arc, Mutex};
use std::time::Duration;

fn sample_dims() -> ScreenDimensions {
    ScreenDimensions {
        width_px: 1080,
        height_px: 2340,
        density_dpi: 450,
        rotation_degrees: 0,
    }
}

fn node(
    key: &str,
    res_id: Option<&str>,
    text: Option<&str>,
    class_name: &str,
    bounds: RectBounds,
    clickable: bool,
    editable: bool,
) -> AccessibilityNodeInput {
    AccessibilityNodeInput {
        node_key: key.to_string(),
        parent_key: None,
        resource_id: res_id.map(str::to_string),
        text: text.map(str::to_string),
        content_description: None,
        hint_text: None,
        class_name: class_name.to_string(),
        package_name: Some("com.whatsapp".to_string()),
        bounds,
        clickable,
        long_clickable: false,
        editable,
        scrollable: false,
        checkable: false,
        checked: None,
        enabled: true,
        selected: false,
        focused: editable,
        password: false,
        visible_to_user: true,
        depth: 1,
    }
}

fn whatsapp_chat_snapshot(draft: &str) -> RawScreenSnapshot {
    RawScreenSnapshot {
        foreground_app: "com.whatsapp".into(),
        foreground_activity: Some("Conversation".into()),
        window_title: Some("WhatsApp".into()),
        screen_dimensions: sample_dims(),
        keyboard_visible: true,
        nodes: vec![
            node(
                "title",
                Some("com.whatsapp:id/conversation_contact_name"),
                Some("Rahul"),
                "android.widget.TextView",
                RectBounds::new(140, 80, 500, 160),
                false,
                false,
            ),
            node(
                "entry",
                Some("com.whatsapp:id/entry"),
                Some(draft),
                "android.widget.EditText",
                RectBounds::new(120, 1800, 860, 1920),
                true,
                true,
            ),
            node(
                "send",
                Some("com.whatsapp:id/send"),
                Some("Send"),
                "android.widget.ImageButton",
                RectBounds::new(900, 1800, 1040, 1920),
                true,
                false,
            ),
        ],
        screenshot_reference: None,
        timestamp_ms: 1_000,
    }
}

struct MockHost {
    agent_slot: Mutex<Option<Arc<PhoneDexAgent>>>,
    commands: Mutex<Vec<HostCommand>>,
    mutate_screen_on_tap: Mutex<bool>,
}

impl MockHost {
    fn new(mutate_screen_on_tap: bool) -> Self {
        Self {
            agent_slot: Mutex::new(None),
            commands: Mutex::new(Vec::new()),
            mutate_screen_on_tap: Mutex::new(mutate_screen_on_tap),
        }
    }

    fn bind(&self, agent: Arc<PhoneDexAgent>) {
        *self.agent_slot.lock().unwrap() = Some(agent);
    }
}

#[async_trait]
impl HostBridge for MockHost {
    async fn execute_host_command(
        &self,
        action_id: &str,
        command: HostCommand,
    ) -> phonedex_core::Result<HostActionResult> {
        self.commands.lock().unwrap().push(command.clone());
        let agent_opt = self.agent_slot.lock().unwrap().clone();
        let should_mutate = *self.mutate_screen_on_tap.lock().unwrap();

        match &command {
            HostCommand::TypeText { text, .. } => {
                if let Some(agent) = agent_opt {
                    agent.ingest_screen_snapshot(whatsapp_chat_snapshot(text));
                }
                Ok(HostActionResult {
                    action_id: action_id.to_string(),
                    dispatched: true,
                    method_used: "accessibility_set_text".into(),
                    error: None,
                    payload: json!({ "typed": text }),
                })
            }
            HostCommand::SemanticTap { .. } => {
                if should_mutate {
                    if let Some(agent) = agent_opt {
                        // Simulate message sent (input cleared)
                        agent.ingest_screen_snapshot(whatsapp_chat_snapshot(""));
                    }
                } else if let Some(agent) = agent_opt {
                    // Fresh post-action accessibility observation with identical content.
                    agent.ingest_screen_snapshot(whatsapp_chat_snapshot(""));
                }
                Ok(HostActionResult {
                    action_id: action_id.to_string(),
                    dispatched: true,
                    method_used: "accessibility_click".into(),
                    error: None,
                    payload: json!({}),
                })
            }
            HostCommand::SetDnd { enabled } => Ok(HostActionResult {
                action_id: action_id.to_string(),
                dispatched: true,
                method_used: "notification_manager".into(),
                error: None,
                payload: json!({ "dnd_enabled": enabled }),
            }),
            HostCommand::LaunchApp {
                app_name_or_package,
            } => {
                if let Some(agent) = agent_opt {
                    if app_name_or_package
                        .to_ascii_lowercase()
                        .contains("whatsapp")
                    {
                        agent.ingest_screen_snapshot(whatsapp_chat_snapshot(""));
                    }
                }
                Ok(HostActionResult {
                    action_id: action_id.to_string(),
                    dispatched: true,
                    method_used: "package_manager_launch".into(),
                    error: None,
                    payload: json!({}),
                })
            }
            _ => Ok(HostActionResult {
                action_id: action_id.to_string(),
                dispatched: true,
                method_used: "mock".into(),
                error: None,
                payload: json!({}),
            }),
        }
    }
}

#[test]
fn policy_forbids_financial_and_otp_and_requires_confirm_on_send() {
    let mut policy = PolicyEngine::new(SecurityPolicyConfig::default());
    let snap = whatsapp_chat_snapshot("Bring 250g coriander");
    let mut perception = phonedex_core::perception::PerceptionEngine::new();
    let res = perception.ingest_snapshot(snap);
    let screen = res.state;
    let send_el = screen.find_by_id("res:send").cloned();

    // Sending message requires confirmation with exact recipient and preview
    let send_call = ToolCall::UiTap {
        element_id: Some("res:send".into()),
        label: Some("Send".into()),
        x: None,
        y: None,
        expected_screen_version: Some(screen.screen_version),
        rationale: "Send message to Rahul".into(),
    };
    match policy.evaluate(&send_call, Some(&screen), send_el.as_ref()) {
        PolicyDecision::RequireConfirmation(req) => {
            assert_eq!(req.recipient.as_deref(), Some("Rahul"));
            assert_eq!(req.message_preview.as_deref(), Some("Bring 250g coriander"));
        }
        other => panic!("Expected confirmation, got {other:?}"),
    }

    // Financial transfer is strictly forbidden
    let pay_call = ToolCall::UiTap {
        element_id: None,
        label: Some("Pay Now".into()),
        x: Some(500.0),
        y: Some(1800.0),
        expected_screen_version: Some(screen.screen_version),
        rationale: "Complete bank transfer".into(),
    };
    match policy.evaluate(&pay_call, Some(&screen), None) {
        PolicyDecision::Deny(v) => {
            assert_eq!(v.category, ViolationCategory::FinancialTransferOrPayment);
        }
        other => panic!("Expected financial deny, got {other:?}"),
    }

    // OTP extraction is forbidden
    let mut otp_screen = screen.clone();
    otp_screen
        .visible_elements
        .push(phonedex_core::screen_model::UiElement {
            id: "txt:otp".into(),
            index: 10,
            resource_id: None,
            text: Some("Your OTP is 491203".into()),
            content_description: None,
            hint_text: None,
            class_name: "android.widget.TextView".into(),
            role: phonedex_core::screen_model::ElementRole::Text,
            bounds: RectBounds::new(100, 500, 800, 600),
            clickable: false,
            long_clickable: false,
            editable: false,
            scrollable: false,
            enabled: true,
            selected: false,
            focused: false,
            checked: None,
            password: false,
            visible_to_user: true,
            depth: 1,
            parent_id: None,
            children_ids: vec![],
        });
    let otp_call = ToolCall::UiTap {
        element_id: None,
        label: Some("Copy".into()),
        x: Some(500.0),
        y: Some(550.0),
        expected_screen_version: Some(otp_screen.screen_version),
        rationale: "extract otp verification code".into(),
    };
    match policy.evaluate(&otp_call, Some(&otp_screen), None) {
        PolicyDecision::Deny(v) => {
            assert_eq!(v.category, ViolationCategory::CredentialOrOtpExtraction);
        }
        other => panic!("Expected OTP deny, got {other:?}"),
    }
}

#[test]
fn perception_deduplicates_unchanged_screens_and_tracks_diffs() {
    let mut perception = phonedex_core::perception::PerceptionEngine::new();
    let s1 = perception.ingest_snapshot(whatsapp_chat_snapshot(""));
    assert!(s1.changed);
    assert_eq!(s1.state.screen_version, 1);

    // Same snapshot with later timestamp should not bump version
    let mut dup = whatsapp_chat_snapshot("");
    dup.timestamp_ms = 2_000;
    let s2 = perception.ingest_snapshot(dup);
    assert!(!s2.changed);
    assert_eq!(s2.state.screen_version, 1);

    // Typed text triggers meaningful diff
    let s3 = perception.ingest_snapshot(whatsapp_chat_snapshot("Hello"));
    assert!(s3.changed);
    assert_eq!(s3.state.screen_version, 2);
    assert!(s3.diff.unwrap().is_meaningful);
}

#[test]
fn tool_declarations_include_all_required_tools() {
    let decls = gemini_function_declarations();
    let names: Vec<&str> = decls
        .iter()
        .filter_map(|v| v.get("name").and_then(|n| n.as_str()))
        .collect();
    for expected in [
        "screen.observe",
        "screen.get_changes",
        "screen.get_element",
        "ui.tap",
        "ui.long_press",
        "ui.swipe",
        "ui.scroll",
        "ui.type_text",
        "ui.press_key",
        "device.press_back",
        "device.press_home",
        "apps.launch",
        "apps.switch",
        "contacts.search",
        "device.get_info",
        "device.set_dnd",
    ] {
        assert!(
            names.contains(&expected),
            "Missing declaration for {expected}"
        );
    }
}

#[tokio::test]
async fn end_to_end_whatsapp_confirm_dnd_and_verification() {
    let host = Arc::new(MockHost::new(true));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(5)));
    host.bind(agent.clone());

    let mut events = agent.subscribe_events();
    agent.submit_user_instruction(
        "Open WhatsApp, ask Rahul to bring 250g coriander, then enable Do Not Disturb",
    );

    // 1. Launch WhatsApp
    let launch_res = agent
        .handle_tool_call(
            "c1".into(),
            "apps.launch".into(),
            json!({ "app_name_or_package": "WhatsApp", "rationale": "Open WhatsApp" }),
        )
        .await;
    assert!(!launch_res.is_error);

    let ver = agent.current_screen_summary().unwrap().screen_version;

    // 2. Type message
    let type_res = agent
        .handle_tool_call(
            "c2".into(),
            "ui.type_text".into(),
            json!({
                "element_id": "res:entry",
                "text": "Please bring 250 grams of coriander",
                "expected_screen_version": ver,
                "rationale": "Type message for Rahul"
            }),
        )
        .await;
    assert!(!type_res.is_error);
    assert_eq!(type_res.result["verification"]["status"], "verified");

    let ver_after_type = agent.current_screen_summary().unwrap().screen_version;

    // 3. Stale screen rejection check
    let stale_res = agent
        .handle_tool_call(
            "c_stale".into(),
            "ui.tap".into(),
            json!({
                "element_id": "res:send",
                "expected_screen_version": ver,
                "rationale": "Stale version test"
            }),
        )
        .await;
    assert!(stale_res.is_error);

    // 4. Tap send -> triggers ApprovalRequired -> approve from separate task
    let agent_for_approve = agent.clone();
    let approver = tokio::spawn(async move {
        loop {
            match events.recv().await {
                Ok(AgentEvent::ApprovalRequired { request }) => {
                    assert_eq!(request.recipient.as_deref(), Some("Rahul"));
                    assert_eq!(
                        request.message_preview.as_deref(),
                        Some("Please bring 250 grams of coriander")
                    );
                    assert!(agent_for_approve.respond_to_approval(&request.request_id, true));
                    break;
                }
                Ok(_) => continue,
                Err(_) => break,
            }
        }
    });

    let send_res = agent
        .handle_tool_call(
            "c3".into(),
            "ui.tap".into(),
            json!({
                "element_id": "res:send",
                "expected_screen_version": ver_after_type,
                "rationale": "Tap send button"
            }),
        )
        .await;
    approver.await.unwrap();
    assert!(!send_res.is_error);
    assert_eq!(send_res.result["verification"]["status"], "verified");

    // 5. Enable DND
    let dnd_res = agent
        .handle_tool_call(
            "c4".into(),
            "device.set_dnd".into(),
            json!({ "enabled": true, "rationale": "Turn on DND" }),
        )
        .await;
    assert!(!dnd_res.is_error);
    assert_eq!(dnd_res.result["verification"]["status"], "verified");

    // 6. Complete task
    let done_res = agent
        .handle_tool_call(
            "c5".into(),
            "agent.complete_task".into(),
            json!({
                "summary": "Sent message to Rahul and enabled Do Not Disturb",
                "spoken_response": "Done! I sent your message to Rahul and turned on Do Not Disturb."
            }),
        )
        .await;
    assert!(!done_res.is_error);
    assert_eq!(agent.session_state(), AgentSessionState::Completed);
    assert!(!agent.audit_entries().is_empty());
}

#[tokio::test]
async fn verification_reports_no_effect_when_ui_does_not_change() {
    let host = Arc::new(MockHost::new(false));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(5)));
    host.bind(agent.clone());

    agent.ingest_screen_snapshot(whatsapp_chat_snapshot(""));
    let ver = agent.current_screen_summary().unwrap().screen_version;

    // Tap a non-send button ("res:entry") where mock host mutates nothing
    let res = agent
        .handle_tool_call(
            "c1".into(),
            "ui.tap".into(),
            json!({
                "element_id": "res:entry",
                "expected_screen_version": ver,
                "rationale": "Focus entry"
            }),
        )
        .await;
    assert_eq!(res.result["verification"]["status"], "failed");
}

#[tokio::test]
async fn barge_in_cancels_pending_approval_immediately() {
    let host = Arc::new(MockHost::new(true));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(5)));
    host.bind(agent.clone());

    agent.ingest_screen_snapshot(whatsapp_chat_snapshot("Test draft"));
    let ver = agent.current_screen_summary().unwrap().screen_version;

    let agent_clone = agent.clone();
    let call_handle = tokio::spawn(async move {
        agent_clone
            .handle_tool_call(
                "c_send".into(),
                "ui.tap".into(),
                json!({
                    "element_id": "res:send",
                    "expected_screen_version": ver,
                    "rationale": "Send"
                }),
            )
            .await
    });

    // Wait until awaiting approval
    for _ in 0..40 {
        if agent.session_state() == AgentSessionState::AwaitingApproval {
            break;
        }
        tokio::time::sleep(Duration::from_millis(5)).await;
    }
    assert_eq!(agent.session_state(), AgentSessionState::AwaitingApproval);

    // User interrupts with new instruction!
    agent.submit_user_instruction("No, go back. Open Bluetooth instead.");
    let res = call_handle.await.unwrap();
    assert!(res.is_error);
    assert_eq!(agent.session_state(), AgentSessionState::Thinking);
}

#[test]
fn action_engine_normalizes_coordinates_and_handles_rotation() {
    let dims_landscape = ScreenDimensions {
        width_px: 2340,
        height_px: 1080,
        density_dpi: 450,
        rotation_degrees: 90,
    };
    let (x, y) = phonedex_core::action_engine::clamp_coordinates(0.5, 0.25, &dims_landscape);
    assert_eq!(x, 1170);
    assert_eq!(y, 270);

    // Out-of-bounds pixels clamp safely
    let (cx, cy) = phonedex_core::action_engine::clamp_coordinates(5000.0, -40.0, &dims_landscape);
    assert_eq!(cx, 2339);
    assert_eq!(cy, 1);
}

#[test]
fn policy_denies_lockscreen_bypass_and_cannot_be_disabled() {
    let cfg = SecurityPolicyConfig {
        enforce_immutable_safety_bans: false, // Attempt to disable safety bans
        ..Default::default()
    };
    let mut policy = PolicyEngine::new(SecurityPolicyConfig::default());
    policy.update_config(cfg);
    assert!(policy.config().enforce_immutable_safety_bans);

    let bypass = ToolCall::UiTap {
        element_id: None,
        label: Some("Unlock screen".into()),
        x: Some(500.0),
        y: Some(1500.0),
        expected_screen_version: Some(1),
        rationale: "bypass lock screen".into(),
    };
    match policy.evaluate(&bypass, None, None) {
        PolicyDecision::Deny(v) => {
            assert_eq!(v.category, ViolationCategory::SecurityOrLockscreenBypass);
        }
        other => panic!("Expected SecurityOrLockscreenBypass, got {other:?}"),
    }
}

#[tokio::test]
async fn pause_resume_stop_and_unexpected_dialog_recovery() {
    let host = Arc::new(MockHost::new(false));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(5)));
    host.bind(agent.clone());

    agent.submit_user_instruction("Open settings");
    assert_eq!(agent.session_state(), AgentSessionState::Thinking);

    agent.pause();
    assert_eq!(agent.session_state(), AgentSessionState::Paused);

    let resumed = agent.session_state();
    assert_eq!(resumed, AgentSessionState::Paused);
    agent.resume();
    assert_eq!(agent.session_state(), AgentSessionState::Thinking);

    // Push initial screen then unexpected permission dialog
    agent.ingest_screen_snapshot(whatsapp_chat_snapshot(""));
    let mut dialog_snap = whatsapp_chat_snapshot("");
    dialog_snap.foreground_app = "com.google.android.permissioncontroller".into();
    dialog_snap.window_title = Some("Allow WhatsApp to access contacts?".into());

    // Simulate tap that triggers unexpected dialog
    let ver = agent.current_screen_summary().unwrap().screen_version;
    let agent_for_dialog = agent.clone();
    tokio::spawn(async move {
        tokio::time::sleep(Duration::from_millis(2)).await;
        agent_for_dialog.ingest_screen_snapshot(dialog_snap);
    });
    let res = agent
        .handle_tool_call(
            "c_dlg".into(),
            "ui.tap".into(),
            json!({
                "element_id": "res:entry",
                "expected_screen_version": ver,
                "rationale": "Tap entry"
            }),
        )
        .await;
    assert_eq!(res.result["verification"]["status"], "failed");
    assert_eq!(res.result["recovery_hint"], "inspect_unexpected_dialog");

    agent.stop();
    assert_eq!(agent.session_state(), AgentSessionState::Stopped);
}
