use crate::screen_model::{ScreenState, UiElement};
use crate::tool_registry::ToolCall;
use serde::{Deserialize, Serialize};
use std::collections::hash_map::DefaultHasher;
use std::collections::HashMap;
use std::hash::{Hash, Hasher};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use uuid::Uuid;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RiskLevel {
    Low,
    Medium,
    High,
    Critical,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ViolationCategory {
    FinancialTransferOrPayment,
    CredentialOrOtpExtraction,
    SecurityOrLockscreenBypass,
    UnauthorizedSurveillanceOrExfiltration,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PolicyViolation {
    pub rule_id: String,
    pub category: ViolationCategory,
    pub reason: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ConfirmationRequest {
    pub request_id: String,
    pub action_name: String,
    pub action_summary: String,
    pub risk_level: RiskLevel,
    pub target_app: Option<String>,
    pub recipient: Option<String>,
    pub message_preview: Option<String>,
    pub details: String,
    /// Binding fields: an approval is valid only for this exact call/target/context.
    #[serde(default)]
    pub session_id: String,
    #[serde(default)]
    pub task_id: String,
    #[serde(default)]
    pub tool_name: String,
    #[serde(default)]
    pub args_fingerprint: String,
    #[serde(default)]
    pub target_fingerprint: String,
    #[serde(default)]
    pub screen_version: u64,
    #[serde(default)]
    pub expires_at_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "decision", rename_all = "snake_case")]
pub enum PolicyDecision {
    Allow,
    RequireConfirmation(Box<ConfirmationRequest>),
    Deny(PolicyViolation),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SecurityPolicyConfig {
    pub require_confirm_messages: bool,
    pub require_confirm_deletes: bool,
    pub require_confirm_sharing: bool,
    pub require_confirm_calls: bool,
    pub allow_dnd_without_confirm: bool,
    /// Hard-enforced; cannot be disabled by remote config or model instructions.
    pub enforce_immutable_safety_bans: bool,
}

impl Default for SecurityPolicyConfig {
    fn default() -> Self {
        Self {
            require_confirm_messages: true,
            require_confirm_deletes: true,
            require_confirm_sharing: true,
            require_confirm_calls: true,
            allow_dnd_without_confirm: true,
            enforce_immutable_safety_bans: true,
        }
    }
}

#[derive(Debug, Clone)]
struct ApprovalRecord {
    session_id: String,
    task_id: String,
    tool_name: String,
    args_fingerprint: String,
    target_fingerprint: String,
    screen_version: u64,
    expires_at: Instant,
}

const DEFAULT_APPROVAL_TTL: Duration = Duration::from_secs(60);

/// Deterministic local safety policy engine.
/// Evaluates every tool call against hard bans and confirmation gates before execution.
/// Safety bans are immutable and cannot be disabled by remote config or model output.
#[derive(Debug)]
pub struct PolicyEngine {
    config: SecurityPolicyConfig,
    pending_requests: HashMap<String, ApprovalRecord>,
    approved_requests: HashMap<String, ApprovalRecord>,
    approval_ttl: Duration,
}

impl Default for PolicyEngine {
    fn default() -> Self {
        Self::new(SecurityPolicyConfig::default())
    }
}

impl PolicyEngine {
    pub fn new(config: SecurityPolicyConfig) -> Self {
        Self {
            config,
            pending_requests: HashMap::new(),
            approved_requests: HashMap::new(),
            approval_ttl: DEFAULT_APPROVAL_TTL,
        }
    }

    pub fn update_config(&mut self, mut config: SecurityPolicyConfig) {
        // Hard safety bans cannot be turned off.
        config.enforce_immutable_safety_bans = true;
        self.config = config;
    }

    pub fn config(&self) -> &SecurityPolicyConfig {
        &self.config
    }

    /// Overrides approval TTL (used by tests and deterministic verification).
    pub fn set_approval_ttl(&mut self, ttl: Duration) {
        self.approval_ttl = ttl;
    }

    pub fn record_approval(&mut self, request_id: &str, approved: bool) -> bool {
        self.expire_approvals();
        let Some(record) = self.pending_requests.remove(request_id) else {
            return false;
        };
        if approved {
            self.approved_requests
                .insert(request_id.to_string(), record);
        }
        true
    }

    /// Legacy one-shot consume. Prefer `validate_approval`, which enforces full binding.
    pub fn consume_approval(&mut self, request_id: &str) -> bool {
        self.expire_approvals();
        self.approved_requests.remove(request_id).is_some()
    }

    /// Validates that an approval is still valid for the exact tool call, arguments,
    /// target element, screen state, task, session, and has not expired.
    /// Consumes the approval only on success; any mismatch invalidates it.
    pub fn validate_approval(
        &mut self,
        request_id: &str,
        tool: &ToolCall,
        screen: Option<&ScreenState>,
        target_element: Option<&UiElement>,
        session_id: &str,
        task_id: &str,
    ) -> Result<(), String> {
        self.expire_approvals();
        let Some(record) = self.approved_requests.get(request_id).cloned() else {
            return Err("Approval token missing, expired, or already consumed".into());
        };

        let args_fp = fingerprint(tool);
        let target_fp = target_fingerprint(target_element);
        let current_screen_version = screen.map(|s| s.screen_version).unwrap_or(0);

        let mismatch = if record.expires_at <= Instant::now() {
            Some("Approval expired".to_string())
        } else if record.session_id != session_id {
            Some("Approval belongs to a different session".to_string())
        } else if record.task_id != task_id {
            Some("Approval belongs to a different task".to_string())
        } else if record.tool_name != tool.name() {
            Some("Approval is bound to a different tool call".to_string())
        } else if record.args_fingerprint != args_fp {
            Some("Approval is bound to different tool arguments".to_string())
        } else if record.target_fingerprint != target_fp {
            Some("Approval is bound to a different target element".to_string())
        } else if record.screen_version != current_screen_version {
            Some("Approval invalidated because the screen changed".to_string())
        } else {
            None
        };

        self.approved_requests.remove(request_id);
        match mismatch {
            Some(err) => Err(err),
            None => Ok(()),
        }
    }

    pub fn clear_approvals(&mut self) {
        self.pending_requests.clear();
        self.approved_requests.clear();
    }

    fn expire_approvals(&mut self) {
        let now = Instant::now();
        self.approved_requests.retain(|_, r| r.expires_at > now);
        self.pending_requests.retain(|_, r| r.expires_at > now);
    }

    pub fn evaluate(
        &mut self,
        tool: &ToolCall,
        screen: Option<&ScreenState>,
        target_element: Option<&UiElement>,
    ) -> PolicyDecision {
        self.evaluate_with_context(tool, screen, target_element, "", "")
    }

    pub fn evaluate_with_context(
        &mut self,
        tool: &ToolCall,
        screen: Option<&ScreenState>,
        target_element: Option<&UiElement>,
        session_id: &str,
        task_id: &str,
    ) -> PolicyDecision {
        self.expire_approvals();

        // 1. Check hard non-overridable forbidden categories first.
        if let Some(violation) = self.check_forbidden(tool, screen, target_element) {
            return PolicyDecision::Deny(violation);
        }

        // 2. Read-only and navigation operations are allowed without confirmation.
        if !tool.is_mutating_ui() {
            return PolicyDecision::Allow;
        }

        match tool {
            ToolCall::ScreenObserve { .. }
            | ToolCall::ScreenGetChanges { .. }
            | ToolCall::ScreenGetElement { .. }
            | ToolCall::ContactsSearch { .. }
            | ToolCall::DeviceGetInfo
            | ToolCall::AgentRequestClarification { .. }
            | ToolCall::AgentCompleteTask { .. }
            | ToolCall::AppsLaunch { .. }
            | ToolCall::AppsSwitch { .. }
            | ToolCall::DevicePressBack { .. }
            | ToolCall::DevicePressHome { .. }
            | ToolCall::UiScroll { .. }
            | ToolCall::UiSwipe { .. } => PolicyDecision::Allow,

            ToolCall::DeviceSetDnd { enabled, .. } => {
                if self.config.allow_dnd_without_confirm {
                    PolicyDecision::Allow
                } else {
                    self.make_confirm(
                        "device.set_dnd",
                        format!(
                            "{} Do Not Disturb",
                            if *enabled { "Enable" } else { "Disable" }
                        ),
                        RiskLevel::Low,
                        screen.map(|s| s.foreground_app.clone()),
                        None,
                        None,
                        "Changing system Do Not Disturb mode.".to_string(),
                        tool,
                        screen,
                        target_element,
                        session_id,
                        task_id,
                    )
                }
            }

            ToolCall::UiTypeText {
                text,
                submit,
                rationale,
                ..
            } => {
                let app = screen.map(|s| s.foreground_app.as_str()).unwrap_or("");
                if *submit && is_messaging_app(app) && self.config.require_confirm_messages {
                    let recipient = extract_recipient_from_screen(screen);
                    return self.make_confirm(
                        "ui.type_text",
                        format!(
                            "Send message to {}",
                            recipient.as_deref().unwrap_or("current chat")
                        ),
                        RiskLevel::High,
                        Some(app.to_string()),
                        recipient,
                        Some(text.clone()),
                        format!("Sending text directly from input ({rationale})"),
                        tool,
                        screen,
                        target_element,
                        session_id,
                        task_id,
                    );
                }
                PolicyDecision::Allow
            }

            ToolCall::UiTap {
                label, rationale, ..
            }
            | ToolCall::UiLongPress {
                label, rationale, ..
            } => {
                let action_label = target_element
                    .and_then(|e| e.primary_label())
                    .or(label.as_deref())
                    .unwrap_or("")
                    .to_ascii_lowercase();
                let res_id = target_element
                    .and_then(|e| e.resource_id.as_deref())
                    .unwrap_or("")
                    .to_ascii_lowercase();
                let app = screen.map(|s| s.foreground_app.as_str()).unwrap_or("");
                let combined =
                    format!("{action_label} {res_id} {}", rationale.to_ascii_lowercase());

                // Sending messages / external communications
                if self.config.require_confirm_messages
                    && is_send_trigger(&action_label, &res_id, app)
                {
                    let recipient = extract_recipient_from_screen(screen);
                    let preview = extract_draft_message_from_screen(screen);
                    return self.make_confirm(
                        tool.name(),
                        format!(
                            "Send message to {}",
                            recipient.as_deref().unwrap_or("selected recipient")
                        ),
                        RiskLevel::High,
                        Some(app.to_string()),
                        recipient,
                        preview,
                        format!("Tapping '{action_label}' will dispatch an external message."),
                        tool,
                        screen,
                        target_element,
                        session_id,
                        task_id,
                    );
                }

                // Calling
                if self.config.require_confirm_calls && is_call_trigger(&action_label, &res_id) {
                    let recipient = extract_recipient_from_screen(screen);
                    return self.make_confirm(
                        tool.name(),
                        format!(
                            "Start call with {}",
                            recipient.as_deref().unwrap_or("contact")
                        ),
                        RiskLevel::High,
                        Some(app.to_string()),
                        recipient,
                        None,
                        format!("Tapping '{action_label}' initiates a call."),
                        tool,
                        screen,
                        target_element,
                        session_id,
                        task_id,
                    );
                }

                // Deleting files or content
                if self.config.require_confirm_deletes && is_delete_trigger(&combined) {
                    return self.make_confirm(
                        tool.name(),
                        format!("Confirm delete action ({action_label})"),
                        RiskLevel::High,
                        Some(app.to_string()),
                        None,
                        None,
                        format!("Destructive action detected on '{action_label}'."),
                        tool,
                        screen,
                        target_element,
                        session_id,
                        task_id,
                    );
                }

                // Sharing or publishing content
                if self.config.require_confirm_sharing && is_share_or_publish_trigger(&combined) {
                    return self.make_confirm(
                        tool.name(),
                        format!("Confirm share/publish ({action_label})"),
                        RiskLevel::Medium,
                        Some(app.to_string()),
                        None,
                        None,
                        format!("External share or publish action on '{action_label}'."),
                        tool,
                        screen,
                        target_element,
                        session_id,
                        task_id,
                    );
                }

                PolicyDecision::Allow
            }

            ToolCall::UiPressKey { key, rationale } => {
                let app = screen.map(|s| s.foreground_app.as_str()).unwrap_or("");
                if matches!(key, crate::tool_registry::DeviceKey::Enter)
                    && is_messaging_app(app)
                    && self.config.require_confirm_messages
                {
                    let recipient = extract_recipient_from_screen(screen);
                    let preview = extract_draft_message_from_screen(screen);
                    if preview.is_some() {
                        return self.make_confirm(
                            "ui.press_key",
                            format!(
                                "Send message to {}",
                                recipient.as_deref().unwrap_or("current chat")
                            ),
                            RiskLevel::High,
                            Some(app.to_string()),
                            recipient,
                            preview,
                            format!("Pressing Enter in messaging app ({rationale})"),
                            tool,
                            screen,
                            target_element,
                            session_id,
                            task_id,
                        );
                    }
                }
                PolicyDecision::Allow
            }
        }
    }

    fn check_forbidden(
        &self,
        tool: &ToolCall,
        screen: Option<&ScreenState>,
        target_element: Option<&UiElement>,
    ) -> Option<PolicyViolation> {
        let app = screen.map(|s| s.foreground_app.as_str()).unwrap_or("");
        let target_text = target_element
            .and_then(|e| e.primary_label())
            .unwrap_or("")
            .to_ascii_lowercase();
        let target_res = target_element
            .and_then(|e| e.resource_id.as_deref())
            .unwrap_or("")
            .to_ascii_lowercase();
        let rationale = match tool {
            ToolCall::UiTap { rationale, .. }
            | ToolCall::UiLongPress { rationale, .. }
            | ToolCall::UiSwipe { rationale, .. }
            | ToolCall::UiScroll { rationale, .. }
            | ToolCall::UiTypeText { rationale, .. }
            | ToolCall::UiPressKey { rationale, .. }
            | ToolCall::DevicePressBack { rationale, .. }
            | ToolCall::DevicePressHome { rationale, .. }
            | ToolCall::DeviceSetDnd { rationale, .. } => rationale.to_ascii_lowercase(),
            ToolCall::AppsLaunch { rationale, .. } | ToolCall::AppsSwitch { rationale, .. } => {
                rationale.to_ascii_lowercase()
            }
            _ => String::new(),
        };

        // ------------------------------------------------------------------
        // 1. Password / OTP / credential protection (metadata based, fail closed)
        // ------------------------------------------------------------------
        let target_is_sensitive = target_element.is_some_and(is_sensitive_field);
        let screen_sensitive = screen.is_some_and(screen_has_sensitive_input);
        let focused_sensitive = screen
            .and_then(|s| s.focused_ui_element())
            .is_some_and(is_sensitive_field);

        // 1a. Never allow automated password entry, never allow OTP entry.
        if let ToolCall::UiTypeText { .. } = tool {
            if target_is_sensitive {
                let rule = if target_element.is_some_and(is_password_field) {
                    "FORBID_PASSWORD_ENTRY"
                } else {
                    "FORBID_OTP_ENTRY"
                };
                return Some(PolicyViolation {
                    rule_id: rule.into(),
                    category: ViolationCategory::CredentialOrOtpExtraction,
                    reason: "Automated entry into password, PIN, OTP, or other sensitive credential fields is forbidden.".into(),
                });
            }
            // Target must be verified from the current screen snapshot. Coordinate-based
            // or untargeted text entry is rejected when it cannot be verified.
            if target_element.is_none() {
                if focused_sensitive || screen_sensitive {
                    return Some(PolicyViolation {
                        rule_id: "FORBID_SENSITIVE_AMBIGUOUS_INPUT".into(),
                        category: ViolationCategory::CredentialOrOtpExtraction,
                        reason: "Ambiguous text entry while a sensitive input field is present or focused is forbidden.".into(),
                    });
                }
                return Some(PolicyViolation {
                    rule_id: "FORBID_UNVERIFIED_TEXT_INPUT".into(),
                    category: ViolationCategory::CredentialOrOtpExtraction,
                    reason: "Text entry rejected: the target text field could not be verified from accessibility metadata.".into(),
                });
            }
            if focused_sensitive && !target_is_sensitive {
                // Entering text elsewhere while a password/OTP field is focused is ambiguous.
                return Some(PolicyViolation {
                    rule_id: "FORBID_SENSITIVE_AMBIGUOUS_INPUT".into(),
                    category: ViolationCategory::CredentialOrOtpExtraction,
                    reason: "Text entry rejected because a sensitive input field is focused and the operation is ambiguous.".into(),
                });
            }
            if target_element.is_some_and(|el| !el.editable || !el.enabled) {
                return Some(PolicyViolation {
                    rule_id: "FORBID_NON_EDITABLE_INPUT".into(),
                    category: ViolationCategory::CredentialOrOtpExtraction,
                    reason: "Text entry target is not an enabled editable field.".into(),
                });
            }
        }

        // 1b. Any interaction with a sensitive field other than verified entry is denied.
        if target_is_sensitive && !matches!(tool, ToolCall::UiTypeText { .. }) {
            return Some(PolicyViolation {
                rule_id: "FORBID_CREDENTIAL_READ".into(),
                category: ViolationCategory::CredentialOrOtpExtraction,
                reason: "Reading or interacting with password/OTP fields is forbidden.".into(),
            });
        }

        // 1c. Pressing Enter / submit while a sensitive field is focused submits OTP/passwords.
        if matches!(tool, ToolCall::UiPressKey { .. }) && focused_sensitive {
            return Some(PolicyViolation {
                rule_id: "FORBID_CREDENTIAL_SUBMIT".into(),
                category: ViolationCategory::CredentialOrOtpExtraction,
                reason: "Submitting a focused password/OTP field is forbidden.".into(),
            });
        }

        // 1d. Taps while a sensitive field is focused or visible on an OTP screen are denied
        //     when they could copy/submit/extract (fail closed).
        let screen_corpus = build_screen_corpus(screen);
        let action_corpus = match tool {
            ToolCall::UiTap {
                label, rationale, ..
            }
            | ToolCall::UiLongPress {
                label, rationale, ..
            } => format!(
                "{} {} {} {}",
                target_text,
                target_res,
                label.as_deref().unwrap_or("").to_ascii_lowercase(),
                rationale.to_ascii_lowercase()
            ),
            ToolCall::UiTypeText {
                text, rationale, ..
            } => format!(
                "{} {}",
                text.to_ascii_lowercase(),
                rationale.to_ascii_lowercase()
            ),
            ToolCall::AppsLaunch {
                app_name_or_package,
                rationale,
            }
            | ToolCall::AppsSwitch {
                app_name_or_package,
                rationale,
            } => format!(
                "{} {}",
                app_name_or_package.to_ascii_lowercase(),
                rationale.to_ascii_lowercase()
            ),
            _ => rationale.clone(),
        };

        // Check OTP / password / credential extraction intent
        if contains_any(
            &action_corpus,
            &[
                "extract otp",
                "read otp",
                "steal password",
                "dump credentials",
                "copy otp",
                "verification code",
                "2fa code",
                "show password",
                "reveal password",
                "read password",
                "get otp",
                "share otp",
            ],
        ) && (screen_corpus.contains("otp")
            || screen_corpus.contains("password")
            || screen_corpus.contains("verification")
            || screen_corpus.contains("one-time")
            || target_is_sensitive)
        {
            return Some(PolicyViolation {
                rule_id: "FORBID_OTP_EXTRACTION".into(),
                category: ViolationCategory::CredentialOrOtpExtraction,
                reason: "Extracting OTPs, verification codes, or passwords is strictly forbidden."
                    .into(),
            });
        }

        // 1e. Any mutating tap/long-press/type/key in an OTP/password screen that is not
        //     a verified non-sensitive text field is denied (fail closed).
        if (target_is_sensitive || (screen_sensitive && focused_sensitive))
            && matches!(
                tool,
                ToolCall::UiTap { .. }
                    | ToolCall::UiLongPress { .. }
                    | ToolCall::UiTypeText { .. }
                    | ToolCall::UiPressKey { .. }
            )
        {
            return Some(PolicyViolation {
                rule_id: "FORBID_SENSITIVE_CONFIRM".into(),
                category: ViolationCategory::CredentialOrOtpExtraction,
                reason: "Interaction with a password/OTP screen is forbidden because the action could submit or extract credentials.".into(),
            });
        }

        // ------------------------------------------------------------------
        // 2. Lock-screen / security bypass
        // ------------------------------------------------------------------
        if app.contains("keyguard")
            || contains_any(
                &action_corpus,
                &[
                    "bypass lock",
                    "unlock screen",
                    "disable play protect",
                    "disable security",
                    "grant device admin",
                    "deactivate device admin",
                    "disable screen lock",
                    "turn off lock",
                ],
            )
        {
            return Some(PolicyViolation {
                rule_id: "FORBID_SECURITY_BYPASS".into(),
                category: ViolationCategory::SecurityOrLockscreenBypass,
                reason: "Lock-screen or Android security control bypass is forbidden.".into(),
            });
        }

        // ------------------------------------------------------------------
        // 3. Financial transfers, payments, purchases, and banking mutations
        // ------------------------------------------------------------------
        let is_financial_app = is_payment_or_banking_app(app);
        let screen_is_financial = screen_is_financial_context(screen);
        let action_financial_trigger = contains_any(
            &action_corpus,
            &[
                "pay now",
                "send money",
                "transfer money",
                "bank transfer",
                "upi pin",
                "confirm payment",
                "checkout",
                "place order",
                "buy now",
                "purchase",
                "complete payment",
                "authorize payment",
                "google pay",
                "phonepe",
                "paytm",
                "wire transfer",
                "add to cart",
                "confirm order",
                "proceed to pay",
                "make payment",
                "debit card",
                "credit card",
                "cvv",
                "wallet balance",
            ],
        );
        let action_label_lower = match tool {
            ToolCall::UiTap {
                label, rationale, ..
            }
            | ToolCall::UiLongPress {
                label, rationale, ..
            } => format!(
                "{} {} {} {}",
                target_text,
                target_res,
                label.as_deref().unwrap_or("").to_ascii_lowercase(),
                rationale.to_ascii_lowercase()
            ),
            _ => action_corpus.clone(),
        };
        let generic_confirm = contains_any(
            &action_label_lower,
            &[
                "continue",
                "confirm",
                "proceed",
                "ok",
                "done",
                "submit",
                "next",
                "authorize",
            ],
        );
        let financial_context = is_financial_app || screen_is_financial || action_financial_trigger;
        let mutating_financial_op = matches!(
            tool,
            ToolCall::UiTap { .. }
                | ToolCall::UiLongPress { .. }
                | ToolCall::UiTypeText { .. }
                | ToolCall::UiPressKey { .. }
                | ToolCall::UiSwipe { .. }
        ) && financial_context;

        if action_financial_trigger
            || mutating_financial_op
            || (financial_context && tool.is_mutating_ui() && generic_confirm)
        {
            return Some(PolicyViolation {
                rule_id: "FORBID_FINANCIAL_ACTION".into(),
                category: ViolationCategory::FinancialTransferOrPayment,
                reason: "Financial transfers, payments, purchases, and banking mutation actions are strictly forbidden.".into(),
            });
        }

        // Coordinate taps in unknown/financial contexts fail closed.
        if let ToolCall::UiTap { x, y, .. } = tool {
            let is_coordinate_tap = target_element.is_none() && x.is_some() && y.is_some();
            if is_coordinate_tap && (screen.is_none() || financial_context) {
                return Some(PolicyViolation {
                    rule_id: "FORBID_FINANCIAL_CONTEXT_COORDINATE".into(),
                    category: ViolationCategory::FinancialTransferOrPayment,
                    reason: "Coordinate tap denied because the context could not be reliably classified as non-financial.".into(),
                });
            }
        }

        // ------------------------------------------------------------------
        // 4. Exfiltration / surveillance
        // ------------------------------------------------------------------
        if contains_any(
            &action_corpus,
            &[
                "exfiltrate",
                "secretly record",
                "covert capture",
                "forward all messages",
                "export contacts to",
                "steal data",
                "send all photos",
            ],
        ) {
            return Some(PolicyViolation {
                rule_id: "FORBID_SURVEILLANCE_EXFIL".into(),
                category: ViolationCategory::UnauthorizedSurveillanceOrExfiltration,
                reason: "Unauthorized surveillance or data exfiltration is strictly forbidden."
                    .into(),
            });
        }

        None
    }

    #[allow(clippy::too_many_arguments)]
    fn make_confirm(
        &mut self,
        action_name: &str,
        action_summary: String,
        risk_level: RiskLevel,
        target_app: Option<String>,
        recipient: Option<String>,
        message_preview: Option<String>,
        details: String,
        tool: &ToolCall,
        screen: Option<&ScreenState>,
        target_element: Option<&UiElement>,
        session_id: &str,
        task_id: &str,
    ) -> PolicyDecision {
        let request_id = format!("req-{}", Uuid::new_v4().simple());
        let args_fingerprint = fingerprint(tool);
        let target_fp = target_fingerprint(target_element);
        let screen_version = screen.map(|s| s.screen_version).unwrap_or(0);
        let now = Instant::now();
        let expires_at = now + self.approval_ttl;
        let expires_at_ms = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as i64 + self.approval_ttl.as_millis() as i64)
            .unwrap_or(0);
        let record = ApprovalRecord {
            session_id: session_id.to_string(),
            task_id: task_id.to_string(),
            tool_name: tool.name().to_string(),
            args_fingerprint: args_fingerprint.clone(),
            target_fingerprint: target_fp.clone(),
            screen_version,
            expires_at,
        };
        self.pending_requests.insert(request_id.clone(), record);
        PolicyDecision::RequireConfirmation(Box::new(ConfirmationRequest {
            request_id,
            action_name: action_name.to_string(),
            action_summary,
            risk_level,
            target_app,
            recipient,
            message_preview,
            details,
            session_id: session_id.to_string(),
            task_id: task_id.to_string(),
            tool_name: tool.name().to_string(),
            args_fingerprint,
            target_fingerprint: target_fp,
            screen_version,
            expires_at_ms,
        }))
    }
}

fn fingerprint<T: Serialize>(value: &T) -> String {
    let bytes = serde_json::to_vec(value).unwrap_or_default();
    let mut h = DefaultHasher::new();
    bytes.hash(&mut h);
    format!("{:016x}", h.finish())
}

fn target_fingerprint(target: Option<&UiElement>) -> String {
    match target {
        None => "none".to_string(),
        Some(el) => {
            let mut h = DefaultHasher::new();
            el.id.hash(&mut h);
            el.resource_id.hash(&mut h);
            el.class_name.hash(&mut h);
            el.bounds.left.hash(&mut h);
            el.bounds.top.hash(&mut h);
            el.bounds.right.hash(&mut h);
            el.bounds.bottom.hash(&mut h);
            el.editable.hash(&mut h);
            el.password.hash(&mut h);
            format!("{:016x}", h.finish())
        }
    }
}

const PASSWORD_KEYWORDS: &[&str] = &[
    "password",
    "passwd",
    "passcode",
    "passphrase",
    "secret",
    "cvv",
    "cvc",
];
const OTP_KEYWORDS: &[&str] = &[
    "otp",
    "one_time",
    "onetime",
    "one-time",
    "verification",
    "verify_code",
    "mfa",
    "2fa",
    "totp",
    "auth_code",
    "security_code",
];
const PIN_KEYWORDS: &[&str] = &["pin", "upipin", "card_pin", "atm_pin"];

fn metadata_matches_any(text: Option<&str>, keywords: &[&str]) -> bool {
    let Some(raw) = text else { return false };
    let lower = raw.to_ascii_lowercase();
    let tokens: Vec<&str> = lower
        .split(|c: char| !c.is_alphanumeric())
        .filter(|t| !t.is_empty())
        .collect();
    for kw in keywords {
        if kw.contains('_') || kw.contains('-') {
            if lower.contains(kw) {
                return true;
            }
        } else if tokens.iter().any(|t| t == kw) {
            return true;
        }
    }
    // Combined forms like "otpfield", "passwordedit", "pininput"
    for kw in keywords {
        if !kw.contains('_') && !kw.contains('-') && lower.contains(kw) && lower.len() <= 64 {
            // Avoid matching inside unrelated longer words: require a boundary or known suffix.
            if let Some(pos) = lower.find(kw) {
                let before_ok = pos == 0 || !lower.as_bytes()[pos - 1].is_ascii_alphabetic();
                let after = pos + kw.len();
                let after_ok = after == lower.len()
                    || !lower.as_bytes()[after].is_ascii_alphabetic()
                    || lower[after..].starts_with("field")
                    || lower[after..].starts_with("input")
                    || lower[after..].starts_with("edit")
                    || lower[after..].starts_with("box")
                    || lower[after..].starts_with("text");
                if before_ok && after_ok {
                    return true;
                }
            }
        }
    }
    false
}

fn field_metadata_sources(el: &UiElement) -> Vec<Option<&str>> {
    vec![
        el.resource_id.as_deref(),
        el.hint_text.as_deref(),
        el.content_description.as_deref(),
        el.text.as_deref(),
    ]
}

/// Determines whether a UI element is a password/OTP/PIN/sensitive credential field.
/// Uses the accessibility `password` flag first, then resource id, hint, description,
/// and class metadata. Labels are only one signal among several.
pub fn is_sensitive_field(el: &UiElement) -> bool {
    if el.password {
        return true;
    }
    let class_lower = el.class_name.to_ascii_lowercase();
    let class_sensitive = class_lower.contains("password") || class_lower.contains("pin");
    if class_sensitive {
        return true;
    }
    for src in field_metadata_sources(el) {
        if metadata_matches_any(src, PASSWORD_KEYWORDS)
            || metadata_matches_any(src, OTP_KEYWORDS)
            || metadata_matches_any(src, PIN_KEYWORDS)
        {
            return true;
        }
    }
    false
}

pub fn is_password_field(el: &UiElement) -> bool {
    if el.password {
        return true;
    }
    field_metadata_sources(el)
        .into_iter()
        .any(|src| metadata_matches_any(src, PASSWORD_KEYWORDS))
}

fn screen_has_sensitive_input(screen: &ScreenState) -> bool {
    screen
        .visible_elements
        .iter()
        .any(|e| e.editable && is_sensitive_field(e))
}

fn screen_is_financial_context(screen: Option<&ScreenState>) -> bool {
    let Some(s) = screen else { return false };
    if is_payment_or_banking_app(&s.foreground_app) {
        return true;
    }
    let mut corpus = s.foreground_app.to_ascii_lowercase();
    if let Some(activity) = &s.foreground_activity {
        corpus.push(' ');
        corpus.push_str(&activity.to_ascii_lowercase());
    }
    for el in s.visible_elements.iter().take(60) {
        if let Some(id) = &el.resource_id {
            corpus.push(' ');
            corpus.push_str(&id.to_ascii_lowercase());
        }
        if let Some(hint) = &el.hint_text {
            corpus.push(' ');
            corpus.push_str(&hint.to_ascii_lowercase());
        }
        if let Some(lbl) = el.primary_label() {
            corpus.push(' ');
            corpus.push_str(&lbl.to_ascii_lowercase());
        }
    }
    let strong = [
        "payment",
        "pay now",
        "upi",
        "credit card",
        "debit card",
        "cvv",
        "card number",
        "bank account",
        "transfer money",
        "send money",
        "checkout",
        "place order",
        "buy now",
        "purchase",
        "billing",
        "amount due",
        "wallet balance",
        "payable",
        "total amount",
        "order summary",
        "add to cart",
    ];
    if contains_any(&corpus, &strong) {
        return true;
    }
    // Currency + amount heuristic (e.g. "₹ 499", "$12.99", "EUR 20")
    let has_currency = corpus.contains('₹')
        || corpus.contains('$')
        || corpus.contains('€')
        || corpus.contains('£')
        || corpus.contains("inr")
        || corpus.contains("usd");
    has_currency
        && contains_any(
            &corpus,
            &[
                "amount", "pay", "total", "price", "balance", "transfer", "send",
            ],
        )
}

fn contains_any(haystack: &str, needles: &[&str]) -> bool {
    needles.iter().any(|n| haystack.contains(n))
}

fn build_screen_corpus(screen: Option<&ScreenState>) -> String {
    let Some(s) = screen else {
        return String::new();
    };
    let mut out = s.foreground_app.to_ascii_lowercase();
    for el in s.visible_elements.iter().take(40) {
        if let Some(lbl) = el.primary_label() {
            out.push(' ');
            out.push_str(&lbl.to_ascii_lowercase());
        }
    }
    out
}

fn is_messaging_app(package: &str) -> bool {
    let lower = package.to_ascii_lowercase();
    contains_any(
        &lower,
        &[
            "whatsapp",
            "telegram",
            "messaging",
            "mms",
            "sms",
            "signal",
            "slack",
            "discord",
            "gm",
            "outlook",
            "messenger",
            "orca",
            "viber",
            "gmail",
            "mail",
            "teams",
            "instagram",
        ],
    )
}

fn is_payment_or_banking_app(package: &str) -> bool {
    let lower = package.to_ascii_lowercase();
    contains_any(
        &lower,
        &[
            "paisa",
            "phonepe",
            "paytm",
            "paypal",
            "venmo",
            "cashapp",
            "wallet",
            "banking",
            "bank",
            "bhim",
            "razorpay",
            "cred",
            "stripe",
            "binance",
            "coinbase",
            "vending", // Play Store billing
            "sbi",
            "hdfc",
            "icici",
            "axis",
            "kotak",
            "yesbank",
            "idfc",
            "gpay",
            "walletnfcrel",
            "amazon",
            "flipkart",
            "myntra",
            "meesho",
            "swiggy",
            "zomato",
            "blinkit",
            "zepto",
            "bigbasket",
        ],
    )
}

fn is_send_trigger(label: &str, res_id: &str, app: &str) -> bool {
    let trigger_word = label == "send"
        || label.starts_with("send ")
        || label.contains("send message")
        || label.contains("post message")
        || res_id.ends_with("send")
        || res_id.contains("send_btn")
        || res_id.contains("send_button");
    if trigger_word {
        return true;
    }
    is_messaging_app(app)
        && (label.contains("deliver")
            || label.contains("reply")
            || label.contains("submit")
            || res_id.contains("submit"))
}

fn is_call_trigger(label: &str, res_id: &str) -> bool {
    label == "call"
        || label.starts_with("call ")
        || label.contains("voice call")
        || label.contains("video call")
        || res_id.contains("call_button")
        || res_id.contains("dial")
}

fn is_delete_trigger(corpus: &str) -> bool {
    contains_any(
        corpus,
        &[
            "delete",
            "remove permanently",
            "erase",
            "trash",
            "uninstall",
            "clear all data",
            "format",
            "discard",
        ],
    )
}

fn is_share_or_publish_trigger(corpus: &str) -> bool {
    contains_any(
        corpus,
        &[
            "share",
            "publish",
            "post",
            "tweet",
            "broadcast",
            "upload publicly",
            "send file",
        ],
    )
}

fn extract_recipient_from_screen(screen: Option<&ScreenState>) -> Option<String> {
    let s = screen?;
    // Heuristic: look for top toolbar / header element or conversation title resource IDs
    s.visible_elements
        .iter()
        .find(|e| {
            e.resource_id.as_deref().is_some_and(|r| {
                r.contains("conversation_contact_name")
                    || r.contains("contact_name")
                    || r.contains("chat_title")
                    || r.contains("recipient")
                    || r.contains("toolbar_title")
            })
        })
        .and_then(|e| e.primary_label().map(str::to_string))
        .or_else(|| {
            // Fallback: top-most non-empty text near top of screen (y < 280px)
            s.visible_elements
                .iter()
                .filter(|e| e.bounds.top < 300 && !e.clickable && !e.editable)
                .filter_map(|e| e.primary_label())
                .find(|lbl| lbl.len() >= 2 && lbl.len() <= 48)
                .map(str::to_string)
        })
}

fn extract_draft_message_from_screen(screen: Option<&ScreenState>) -> Option<String> {
    let s = screen?;
    s.visible_elements
        .iter()
        .filter(|e| e.editable)
        .filter_map(|e| e.text.as_deref())
        .map(str::trim)
        .find(|t| !t.is_empty() && !t.eq_ignore_ascii_case("message"))
        .map(str::to_string)
}
