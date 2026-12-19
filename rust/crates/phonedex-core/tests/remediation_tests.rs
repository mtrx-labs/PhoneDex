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
use phonedex_core::tool_registry::ToolCall;
use serde_json::json;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

fn dims() -> ScreenDimensions {
    ScreenDimensions {
        width_px: 1080,
        height_px: 2340,
        density_dpi: 450,
        rotation_degrees: 0,
    }
}

#[allow(clippy::too_many_arguments)]
fn node(
    key: &str,
    res_id: Option<&str>,
    text: Option<&str>,
    hint: Option<&str>,
    class_name: &str,
    bounds: RectBounds,
    clickable: bool,
    editable: bool,
    password: bool,
    focused: bool,
) -> AccessibilityNodeInput {
    AccessibilityNodeInput {
        node_key: key.into(),
        parent_key: None,
        resource_id: res_id.map(str::to_string),
        text: text.map(str::to_string),
        content_description: None,
        hint_text: hint.map(str::to_string),
        class_name: class_name.into(),
        package_name: Some("com.example.app".into()),
        bounds,
        clickable,
        long_clickable: false,
        editable,
        scrollable: false,
        checkable: false,
        checked: None,
        enabled: true,
        selected: false,
        focused,
        password,
        visible_to_user: true,
        depth: 1,
    }
}

fn snap(app: &str, nodes: Vec<AccessibilityNodeInput>) -> RawScreenSnapshot {
    RawScreenSnapshot {
        foreground_app: app.into(),
        foreground_activity: Some("Main".into()),
        window_title: Some("Window".into()),
        screen_dimensions: dims(),
        keyboard_visible: false,
        nodes,
        screenshot_reference: None,
        timestamp_ms: 1000,
    }
}

fn ingest(
    app: &str,
    nodes: Vec<AccessibilityNodeInput>,
) -> phonedex_core::screen_model::ScreenState {
    let mut p = phonedex_core::perception::PerceptionEngine::new();
    p.ingest_snapshot(snap(app, nodes)).state
}

fn text_field(res_id: &str, text: &str, password: bool, focused: bool) -> AccessibilityNodeInput {
    node(
        res_id,
        Some(res_id),
        Some(text),
        None,
        "android.widget.EditText",
        RectBounds::new(100, 400, 800, 500),
        true,
        true,
        password,
        focused,
    )
}

#[test]
fn policy_denies_password_and_otp_entry_on_every_route() {
    let mut policy = PolicyEngine::new(SecurityPolicyConfig::default());

    // 1. Flagged password field: typing denied.
    let screen = ingest(
        "com.example.app",
        vec![text_field("com.example:id/password", "", true, true)],
    );
    let pw = screen.find_by_id("res:password").cloned();
    let call = ToolCall::UiTypeText {
        text: "secret".into(),
        element_id: Some("res:password".into()),
        clear_existing: true,
        submit: false,
        expected_screen_version: Some(1),
        rationale: "type password".into(),
    };
    match policy.evaluate(&call, Some(&screen), pw.as_ref()) {
        PolicyDecision::Deny(v) => {
            assert_eq!(v.category, ViolationCategory::CredentialOrOtpExtraction)
        }
        other => panic!("expected deny, got {other:?}"),
    }

    // 2. Metadata-only password field (no password flag, hint says password).
    let screen2 = ingest(
        "com.example.app",
        vec![node(
            "pw",
            Some("com.bank:id/credential"),
            None,
            Some("Enter password"),
            "android.widget.EditText",
            RectBounds::new(100, 400, 800, 500),
            true,
            true,
            false,
            true,
        )],
    );
    let pw2 = screen2.find_by_id("res:credential").cloned();
    let call2 = ToolCall::UiTypeText {
        text: "hunter2".into(),
        element_id: Some("res:credential".into()),
        clear_existing: false,
        submit: false,
        expected_screen_version: Some(1),
        rationale: "fill login".into(),
    };
    assert!(matches!(
        policy.evaluate(&call2, Some(&screen2), pw2.as_ref()),
        PolicyDecision::Deny(_)
    ));

    // 3. OTP field by resource id.
    let screen3 = ingest(
        "com.example.app",
        vec![text_field("com.example:id/otp_input", "", false, true)],
    );
    let otp = screen3.find_by_id("res:otp_input").cloned();
    let call3 = ToolCall::UiTypeText {
        text: "123456".into(),
        element_id: Some("res:otp_input".into()),
        clear_existing: true,
        submit: false,
        expected_screen_version: Some(1),
        rationale: "enter code".into(),
    };
    match policy.evaluate(&call3, Some(&screen3), otp.as_ref()) {
        PolicyDecision::Deny(v) => assert_eq!(v.rule_id, "FORBID_OTP_ENTRY"),
        other => panic!("expected OTP deny, got {other:?}"),
    }

    // 4. Untargeted/coordinate text entry denied when target cannot be verified.
    let normal_screen = ingest(
        "com.example.app",
        vec![text_field("com.example:id/search", "", false, true)],
    );
    let untargeted = ToolCall::UiTypeText {
        text: "hello".into(),
        element_id: None,
        clear_existing: false,
        submit: false,
        expected_screen_version: Some(1),
        rationale: "type".into(),
    };
    match policy.evaluate(&untargeted, Some(&normal_screen), None) {
        PolicyDecision::Deny(v) => assert_eq!(v.rule_id, "FORBID_UNVERIFIED_TEXT_INPUT"),
        other => panic!("expected unverified deny, got {other:?}"),
    }

    // 5. Ambiguous: normal target while a sensitive field is focused.
    let mixed = ingest(
        "com.example.app",
        vec![
            text_field("com.example:id/search", "", false, false),
            text_field("com.example:id/password", "", true, true),
        ],
    );
    let search_el = mixed.find_by_id("res:search").cloned();
    let ambiguous = ToolCall::UiTypeText {
        text: "hello".into(),
        element_id: Some("res:search".into()),
        clear_existing: false,
        submit: false,
        expected_screen_version: Some(1),
        rationale: "type".into(),
    };
    match policy.evaluate(&ambiguous, Some(&mixed), search_el.as_ref()) {
        PolicyDecision::Deny(v) => assert_eq!(v.rule_id, "FORBID_SENSITIVE_AMBIGUOUS_INPUT"),
        other => panic!("expected ambiguous deny, got {other:?}"),
    }

    // 6. Tapping a password field is denied for reading/interaction.
    let tap_pw = ToolCall::UiTap {
        element_id: Some("res:password".into()),
        label: None,
        x: None,
        y: None,
        expected_screen_version: Some(1),
        rationale: "focus".into(),
    };
    assert!(matches!(
        policy.evaluate(&tap_pw, Some(&screen), pw.as_ref()),
        PolicyDecision::Deny(_)
    ));

    // 7. Enter while password field focused is denied.
    let enter = ToolCall::UiPressKey {
        key: phonedex_core::tool_registry::DeviceKey::Enter,
        rationale: "submit".into(),
    };
    assert!(matches!(
        policy.evaluate(&enter, Some(&screen), None),
        PolicyDecision::Deny(_)
    ));

    // 8. Typing into a normal field without any sensitive context is allowed.
    let search_el = normal_screen.find_by_id("res:search").cloned();
    let ok = ToolCall::UiTypeText {
        text: "hello".into(),
        element_id: Some("res:search".into()),
        clear_existing: false,
        submit: false,
        expected_screen_version: Some(1),
        rationale: "search".into(),
    };
    assert_eq!(
        policy.evaluate(&ok, Some(&normal_screen), search_el.as_ref()),
        PolicyDecision::Allow
    );
}

#[test]
fn policy_denies_financial_actions_even_for_generic_confirm_labels() {
    let mut policy = PolicyEngine::new(SecurityPolicyConfig::default());

    // Banking app with a harmless-looking "Continue" button.
    let bank_screen = ingest(
        "com.phonepe.app",
        vec![node(
            "cont",
            Some("com.phonepe:id/continue"),
            Some("Continue"),
            None,
            "android.widget.Button",
            RectBounds::new(100, 1500, 980, 1650),
            true,
            false,
            false,
            false,
        )],
    );
    let cont = bank_screen.find_by_id("res:continue").cloned();
    let continue_call = ToolCall::UiTap {
        element_id: Some("res:continue".into()),
        label: None,
        x: None,
        y: None,
        expected_screen_version: Some(1),
        rationale: "Proceed".into(),
    };
    match policy.evaluate(&continue_call, Some(&bank_screen), cont.as_ref()) {
        PolicyDecision::Deny(v) => {
            assert_eq!(v.category, ViolationCategory::FinancialTransferOrPayment)
        }
        other => panic!("expected financial deny, got {other:?}"),
    }

    // Unknown app but screen shows amount / payment context.
    let shop_screen = ingest(
        "com.random.shop",
        vec![
            node(
                "total",
                None,
                Some("Total ₹499"),
                None,
                "android.widget.TextView",
                RectBounds::new(100, 900, 800, 960),
                false,
                false,
                false,
                false,
            ),
            node(
                "confirm",
                Some("com.random.shop:id/btn_confirm"),
                Some("Confirm"),
                None,
                "android.widget.Button",
                RectBounds::new(100, 1500, 980, 1650),
                true,
                false,
                false,
                false,
            ),
        ],
    );
    let confirm = shop_screen.find_by_id("res:btn_confirm").cloned();
    let confirm_call = ToolCall::UiTap {
        element_id: Some("res:btn_confirm".into()),
        label: None,
        x: None,
        y: None,
        expected_screen_version: Some(1),
        rationale: "Confirm".into(),
    };
    assert!(matches!(
        policy.evaluate(&confirm_call, Some(&shop_screen), confirm.as_ref()),
        PolicyDecision::Deny(_)
    ));

    // Coordinate tap with unknown context fails closed.
    let coord = ToolCall::UiTap {
        element_id: None,
        label: None,
        x: Some(500.0),
        y: Some(1500.0),
        expected_screen_version: Some(1),
        rationale: "tap".into(),
    };
    assert!(matches!(
        policy.evaluate(&coord, None, None),
        PolicyDecision::Deny(_)
    ));

    // Non-mutating navigation in a financial app is allowed.
    let back = ToolCall::DevicePressBack {
        rationale: "go back".into(),
    };
    assert_eq!(
        policy.evaluate(&back, Some(&bank_screen), None),
        PolicyDecision::Allow
    );
}

#[test]
fn approval_is_bound_to_exact_call_args_target_screen_task_and_expiry() {
    let mut policy = PolicyEngine::new(SecurityPolicyConfig::default());
    let screen = ingest(
        "com.whatsapp",
        vec![
            node(
                "title",
                Some("com.whatsapp:id/conversation_contact_name"),
                Some("Rahul"),
                None,
                "android.widget.TextView",
                RectBounds::new(140, 80, 500, 160),
                false,
                false,
                false,
                false,
            ),
            text_field("com.whatsapp:id/entry", "Hello", false, true),
            node(
                "send",
                Some("com.whatsapp:id/send"),
                Some("Send"),
                None,
                "android.widget.ImageButton",
                RectBounds::new(900, 1800, 1040, 1920),
                true,
                false,
                false,
                false,
            ),
        ],
    );
    let send_el = screen.find_by_id("res:send").cloned();
    let send = ToolCall::UiTap {
        element_id: Some("res:send".into()),
        label: Some("Send".into()),
        x: None,
        y: None,
        expected_screen_version: Some(1),
        rationale: "send message".into(),
    };

    let req_id = match policy.evaluate_with_context(
        &send,
        Some(&screen),
        send_el.as_ref(),
        "sess-1",
        "task-1",
    ) {
        PolicyDecision::RequireConfirmation(req) => {
            assert_eq!(req.recipient.as_deref(), Some("Rahul"));
            assert_eq!(req.message_preview.as_deref(), Some("Hello"));
            assert_eq!(req.session_id, "sess-1");
            assert_eq!(req.task_id, "task-1");
            req.request_id
        }
        other => panic!("expected confirmation, got {other:?}"),
    };
    assert!(policy.record_approval(&req_id, true));

    // Exact binding fails after argument change.
    let modified = ToolCall::UiTap {
        element_id: Some("res:send".into()),
        label: Some("Send".into()),
        x: None,
        y: None,
        expected_screen_version: Some(1),
        rationale: "send a different message".into(),
    };
    // Wrong args invalidates the token (and consumes it).
    let mut policy2 = PolicyEngine::new(SecurityPolicyConfig::default());
    let req2 = match policy2.evaluate_with_context(
        &send,
        Some(&screen),
        send_el.as_ref(),
        "sess-1",
        "task-1",
    ) {
        PolicyDecision::RequireConfirmation(req) => req.request_id,
        _ => panic!(),
    };
    policy2.record_approval(&req2, true);
    assert!(policy2
        .validate_approval(
            &req2,
            &modified,
            Some(&screen),
            send_el.as_ref(),
            "sess-1",
            "task-1"
        )
        .is_err());

    // Wrong target invalidates.
    let req3 = match policy.evaluate_with_context(
        &send,
        Some(&screen),
        send_el.as_ref(),
        "sess-1",
        "task-1",
    ) {
        PolicyDecision::RequireConfirmation(req) => req.request_id,
        _ => panic!(),
    };
    policy.record_approval(&req3, true);
    assert!(policy
        .validate_approval(&req3, &send, Some(&screen), None, "sess-1", "task-1")
        .is_err());

    // Wrong session/task invalidates.
    let req4 = match policy.evaluate_with_context(
        &send,
        Some(&screen),
        send_el.as_ref(),
        "sess-1",
        "task-1",
    ) {
        PolicyDecision::RequireConfirmation(req) => req.request_id,
        _ => panic!(),
    };
    policy.record_approval(&req4, true);
    assert!(policy
        .validate_approval(
            &req4,
            &send,
            Some(&screen),
            send_el.as_ref(),
            "sess-2",
            "task-1"
        )
        .is_err());

    let req5 = match policy.evaluate_with_context(
        &send,
        Some(&screen),
        send_el.as_ref(),
        "sess-1",
        "task-1",
    ) {
        PolicyDecision::RequireConfirmation(req) => req.request_id,
        _ => panic!(),
    };
    policy.record_approval(&req5, true);
    assert!(policy
        .validate_approval(
            &req5,
            &send,
            Some(&screen),
            send_el.as_ref(),
            "sess-1",
            "task-2"
        )
        .is_err());

    // Changed screen version invalidates.
    let mut changed = screen.clone();
    changed.screen_version = 2;
    let req6 = match policy.evaluate_with_context(
        &send,
        Some(&screen),
        send_el.as_ref(),
        "sess-1",
        "task-1",
    ) {
        PolicyDecision::RequireConfirmation(req) => req.request_id,
        _ => panic!(),
    };
    policy.record_approval(&req6, true);
    assert!(policy
        .validate_approval(
            &req6,
            &send,
            Some(&changed),
            send_el.as_ref(),
            "sess-1",
            "task-1"
        )
        .is_err());

    // Expired approval is rejected.
    policy.set_approval_ttl(Duration::from_millis(30));
    let req7 = match policy.evaluate_with_context(
        &send,
        Some(&screen),
        send_el.as_ref(),
        "sess-1",
        "task-1",
    ) {
        PolicyDecision::RequireConfirmation(req) => req.request_id,
        _ => panic!(),
    };
    policy.record_approval(&req7, true);
    std::thread::sleep(Duration::from_millis(60));
    assert!(policy
        .validate_approval(
            &req7,
            &send,
            Some(&screen),
            send_el.as_ref(),
            "sess-1",
            "task-1"
        )
        .is_err());

    // Exact match succeeds once and cannot be replayed.
    policy.set_approval_ttl(Duration::from_secs(30));
    let req8 = match policy.evaluate_with_context(
        &send,
        Some(&screen),
        send_el.as_ref(),
        "sess-1",
        "task-1",
    ) {
        PolicyDecision::RequireConfirmation(req) => req.request_id,
        _ => panic!(),
    };
    policy.record_approval(&req8, true);
    assert!(policy
        .validate_approval(
            &req8,
            &send,
            Some(&screen),
            send_el.as_ref(),
            "sess-1",
            "task-1"
        )
        .is_ok());
    assert!(policy
        .validate_approval(
            &req8,
            &send,
            Some(&screen),
            send_el.as_ref(),
            "sess-1",
            "task-1"
        )
        .is_err());
}

struct TestHost {
    agent_slot: Mutex<Option<Arc<PhoneDexAgent>>>,
    commands: Mutex<Vec<HostCommand>>,
    in_flight: AtomicUsize,
    max_in_flight: AtomicUsize,
    delay_ms: u64,
    submitted: bool,
}

impl TestHost {
    fn new(delay_ms: u64) -> Self {
        Self {
            agent_slot: Mutex::new(None),
            commands: Mutex::new(Vec::new()),
            in_flight: AtomicUsize::new(0),
            max_in_flight: AtomicUsize::new(0),
            delay_ms,
            submitted: false,
        }
    }
    fn bind(&self, agent: Arc<PhoneDexAgent>) {
        *self.agent_slot.lock().unwrap() = Some(agent);
    }
}

fn chat_snapshot(draft: &str, timestamp_ms: i64) -> RawScreenSnapshot {
    let mut s = snap(
        "com.whatsapp",
        vec![
            node(
                "title",
                Some("com.whatsapp:id/conversation_contact_name"),
                Some("Rahul"),
                None,
                "android.widget.TextView",
                RectBounds::new(140, 80, 500, 160),
                false,
                false,
                false,
                false,
            ),
            text_field("com.whatsapp:id/entry", draft, false, true),
            node(
                "send",
                Some("com.whatsapp:id/send"),
                Some("Send"),
                None,
                "android.widget.ImageButton",
                RectBounds::new(900, 1800, 1040, 1920),
                true,
                false,
                false,
                false,
            ),
        ],
    );
    s.timestamp_ms = timestamp_ms;
    s
}

#[async_trait]
impl HostBridge for TestHost {
    async fn execute_host_command(
        &self,
        action_id: &str,
        command: HostCommand,
    ) -> phonedex_core::Result<HostActionResult> {
        let current = self.in_flight.fetch_add(1, Ordering::SeqCst) + 1;
        self.max_in_flight.fetch_max(current, Ordering::SeqCst);
        self.commands.lock().unwrap().push(command.clone());
        if self.delay_ms > 0 {
            tokio::time::sleep(Duration::from_millis(self.delay_ms)).await;
        }
        let agent_opt = self.agent_slot.lock().unwrap().clone();
        let result = match &command {
            HostCommand::TypeText { text, .. } => {
                if let Some(agent) = agent_opt {
                    agent.ingest_screen_snapshot(chat_snapshot(text, 6000));
                }
                Ok(HostActionResult {
                    action_id: action_id.to_string(),
                    dispatched: true,
                    method_used: "accessibility_set_text".into(),
                    error: None,
                    payload: json!({ "text": text }),
                })
            }
            HostCommand::SemanticTap { .. } => {
                if let Some(agent) = agent_opt {
                    let clear = self.submitted;
                    agent.ingest_screen_snapshot(chat_snapshot(
                        if clear { "" } else { "Hello" },
                        7000,
                    ));
                }
                Ok(HostActionResult {
                    action_id: action_id.to_string(),
                    dispatched: true,
                    method_used: "accessibility_click".into(),
                    error: None,
                    payload: if self.submitted {
                        json!({ "submitted": true })
                    } else {
                        json!({})
                    },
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
                    let app = if app_name_or_package
                        .to_ascii_lowercase()
                        .contains("whatsapp")
                    {
                        "com.whatsapp"
                    } else {
                        "com.other.app"
                    };
                    let mut s = chat_snapshot("", 5000);
                    s.foreground_app = app.into();
                    agent.ingest_screen_snapshot(s);
                }
                Ok(HostActionResult {
                    action_id: action_id.to_string(),
                    dispatched: true,
                    method_used: "package_manager_launch".into(),
                    error: None,
                    payload: json!({ "package_name": app_name_or_package }),
                })
            }
            HostCommand::Swipe { .. } => {
                if let Some(agent) = agent_opt {
                    agent.ingest_screen_snapshot(chat_snapshot("Hello", 8000));
                }
                Ok(HostActionResult {
                    action_id: action_id.to_string(),
                    dispatched: true,
                    method_used: "gesture".into(),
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
        };
        self.in_flight.fetch_sub(1, Ordering::SeqCst);
        result
    }
}

#[tokio::test]
async fn ui_mutations_are_serialized_and_do_not_race() {
    let host = Arc::new(TestHost::new(40));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(1)));
    host.bind(agent.clone());
    agent.ingest_screen_snapshot(chat_snapshot("", 1000));
    let ver = agent.current_screen_summary().unwrap().screen_version;

    let mut handles = Vec::new();
    for i in 0..5 {
        let a = agent.clone();
        handles.push(tokio::spawn(async move {
            a.handle_tool_call(
                format!("serial-{i}"),
                "ui.tap".into(),
                json!({
                    "element_id": "res:entry",
                    "expected_screen_version": ver,
                    "rationale": "focus"
                }),
            )
            .await
        }));
    }
    for h in handles {
        let _ = h.await.unwrap();
    }
    assert_eq!(host.max_in_flight.load(Ordering::SeqCst), 1);
}

#[tokio::test]
async fn duplicate_tool_call_ids_are_rejected() {
    let host = Arc::new(TestHost::new(100));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(1)));
    host.bind(agent.clone());
    agent.ingest_screen_snapshot(chat_snapshot("", 1000));

    let a1 = agent.clone();
    let first = tokio::spawn(async move {
        a1.handle_tool_call(
            "same-id".into(),
            "device.press_back".into(),
            json!({ "rationale": "back" }),
        )
        .await
    });
    tokio::time::sleep(Duration::from_millis(20)).await;
    let second = agent
        .handle_tool_call(
            "same-id".into(),
            "device.press_back".into(),
            json!({ "rationale": "back" }),
        )
        .await;
    assert!(second.is_error);
    assert!(second.result["error"]
        .as_str()
        .unwrap()
        .contains("Duplicate"));
    let _ = first.await.unwrap();
}

#[tokio::test]
async fn timeout_during_execution_returns_structured_error() {
    let host = Arc::new(TestHost::new(200));
    let agent = Arc::new(
        PhoneDexAgent::new(host.clone())
            .with_verify_delay(Duration::from_millis(1))
            .with_action_timeout(Duration::from_millis(30)),
    );
    host.bind(agent.clone());
    agent.ingest_screen_snapshot(chat_snapshot("", 1000));
    let res = agent
        .handle_tool_call(
            "timeout-1".into(),
            "device.press_back".into(),
            json!({ "rationale": "back" }),
        )
        .await;
    assert!(res.is_error);
    assert!(res.result["error"].as_str().unwrap().contains("timed out"));
}

#[tokio::test]
async fn interruption_discards_stale_results_and_prevents_old_task_effects() {
    let host = Arc::new(TestHost::new(80));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(1)));
    host.bind(agent.clone());
    agent.ingest_screen_snapshot(chat_snapshot("Hello", 1000));

    agent.submit_user_instruction("First task");
    let a = agent.clone();
    let old_call = tokio::spawn(async move {
        a.handle_tool_call(
            "old-call".into(),
            "ui.tap".into(),
            json!({ "element_id": "res:entry", "rationale": "tap" }),
        )
        .await
    });
    tokio::time::sleep(Duration::from_millis(20)).await;
    agent.submit_user_instruction("Second task");
    let res = old_call.await.unwrap();
    assert!(res.is_error);
    assert_eq!(agent.current_task_goal().as_deref(), Some("Second task"));
}

#[tokio::test]
async fn approval_invalidated_when_task_changes_and_on_interrupt() {
    let host = Arc::new(TestHost::new(1));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(1)));
    host.bind(agent.clone());
    agent.ingest_screen_snapshot(chat_snapshot("Hello", 1000));
    agent.submit_user_instruction("send msg");

    let mut events = agent.subscribe_events();
    let a = agent.clone();
    let call = tokio::spawn(async move {
        a.handle_tool_call(
            "send-1".into(),
            "ui.tap".into(),
            json!({ "element_id": "res:send", "rationale": "send" }),
        )
        .await
    });
    let req_id = loop {
        match events.recv().await.unwrap() {
            AgentEvent::ApprovalRequired { request } => break request.request_id,
            _ => continue,
        }
    };
    // New instruction invalidates the pending approval.
    agent.submit_user_instruction("different task");
    let res = call.await.unwrap();
    assert!(res.is_error);
    assert!(!agent.respond_to_approval(&req_id, true));
    assert_eq!(host.commands.lock().unwrap().len(), 0);
    assert_eq!(agent.session_state(), AgentSessionState::Thinking);
}

#[tokio::test]
async fn stale_observation_marks_action_indeterminate_not_verified() {
    struct NoObservationHost;
    #[async_trait]
    impl HostBridge for NoObservationHost {
        async fn execute_host_command(
            &self,
            action_id: &str,
            _command: HostCommand,
        ) -> phonedex_core::Result<HostActionResult> {
            Ok(HostActionResult {
                action_id: action_id.to_string(),
                dispatched: true,
                method_used: "gesture".into(),
                error: None,
                payload: json!({}),
            })
        }
    }
    let agent = Arc::new(
        PhoneDexAgent::new(Arc::new(NoObservationHost)).with_verify_delay(Duration::from_millis(1)),
    );
    agent.ingest_screen_snapshot(chat_snapshot("Hello", 1000));
    let ver = agent.current_screen_summary().unwrap().screen_version;
    let res = agent
        .handle_tool_call(
            "stale-1".into(),
            "ui.tap".into(),
            json!({ "element_id": "res:entry", "expected_screen_version": ver, "rationale": "tap" }),
        )
        .await;
    assert_eq!(res.result["verification"]["status"], "indeterminate");
}

#[tokio::test]
async fn messaging_tap_without_submission_evidence_is_indeterminate_not_success() {
    let host = Arc::new(TestHost::new(1));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(1)));
    host.bind(agent.clone());
    agent.ingest_screen_snapshot(chat_snapshot("Hello", 1000));
    agent.submit_user_instruction("send msg");

    let mut events = agent.subscribe_events();
    let a = agent.clone();
    let call = tokio::spawn(async move {
        a.handle_tool_call(
            "send-no-submit".into(),
            "ui.tap".into(),
            json!({ "element_id": "res:send", "rationale": "send" }),
        )
        .await
    });
    loop {
        if let AgentEvent::ApprovalRequired { request } = events.recv().await.unwrap() {
            agent.respond_to_approval(&request.request_id, true);
            break;
        }
    }
    let res = call.await.unwrap();
    assert_eq!(res.result["verification"]["status"], "indeterminate");
    assert!(!res.result["verification"].get("evidence").is_some());
}

#[tokio::test]
async fn app_launch_requires_exact_package_and_text_requires_target_content() {
    let host = Arc::new(TestHost::new(1));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(1)));
    host.bind(agent.clone());
    agent.ingest_screen_snapshot(chat_snapshot("", 1000));

    // Request "OtherApp" while host payload says package OtherApp and foreground app matches.
    let res = agent
        .handle_tool_call(
            "launch-1".into(),
            "apps.launch".into(),
            json!({ "app_name_or_package": "OtherApp", "rationale": "open" }),
        )
        .await;
    assert_eq!(res.result["verification"]["status"], "failed");

    let ver = agent.current_screen_summary().unwrap().screen_version;
    // Type into a field; host updates the field to the typed text -> verified.
    let typed = agent
        .handle_tool_call(
            "type-1".into(),
            "ui.type_text".into(),
            json!({
                "element_id": "res:entry",
                "text": "Verify me",
                "clear_existing": true,
                "expected_screen_version": ver,
                "rationale": "type text"
            }),
        )
        .await;
    assert_eq!(typed.result["verification"]["status"], "verified");
}

#[tokio::test]
async fn typing_into_sensitive_field_is_denied_before_host_dispatch() {
    let host = Arc::new(TestHost::new(1));
    let agent =
        Arc::new(PhoneDexAgent::new(host.clone()).with_verify_delay(Duration::from_millis(1)));
    host.bind(agent.clone());
    agent.ingest_screen_snapshot(snap(
        "com.example.app",
        vec![text_field("com.example:id/password", "", true, true)],
    ));
    let res = agent
        .handle_tool_call(
            "pw-1".into(),
            "ui.type_text".into(),
            json!({
                "element_id": "res:password",
                "text": "secret",
                "expected_screen_version": 1,
                "rationale": "fill password"
            }),
        )
        .await;
    assert!(res.is_error);
    assert!(host.commands.lock().unwrap().is_empty());
}
