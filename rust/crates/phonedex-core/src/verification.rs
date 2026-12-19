use crate::action_engine::HostActionResult;
use crate::perception::compute_diff;
use crate::screen_model::{ScreenChangeKind, ScreenState, UiElement};
use crate::tool_registry::ToolCall;
use serde::{Deserialize, Serialize};

/// Explicit lifecycle states for an executed action.
/// `Indeterminate` is never converted into `Verified`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum VerificationOutcome {
    /// The host accepted and dispatched the action, but verification has not run yet.
    Dispatched { method_used: String },
    /// A read-only observation completed and returned data.
    Observed { summary: String },
    /// The expected postcondition was confirmed with fresh evidence.
    Verified { evidence: String },
    /// A definitive postcondition failure was observed.
    Failed { reason: String },
    /// The outcome could not be determined reliably (stale observation, timeout, ambiguous UI).
    Indeterminate { reason: String },
}

impl VerificationOutcome {
    pub fn is_success(&self) -> bool {
        matches!(self, Self::Verified { .. })
    }

    pub fn status_label(&self) -> &'static str {
        match self {
            Self::Dispatched { .. } => "dispatched",
            Self::Observed { .. } => "observed",
            Self::Verified { .. } => "verified",
            Self::Failed { .. } => "failed",
            Self::Indeterminate { .. } => "indeterminate",
        }
    }
}

/// Verifies that an executed action produced an observable, intended effect.
/// Never assumes an action succeeded merely because dispatch returned true.
#[derive(Debug, Default)]
pub struct VerificationEngine;

impl VerificationEngine {
    pub fn new() -> Self {
        Self
    }

    /// Verifies an action against a fresh post-action observation.
    ///
    /// `fresh_observation` must be true only when perception observed the device
    /// *after* the action was dispatched. Stale cached snapshots must never verify.
    pub fn verify(
        &self,
        tool: &ToolCall,
        host_result: &HostActionResult,
        before: Option<&ScreenState>,
        after: Option<&ScreenState>,
        fresh_observation: bool,
    ) -> VerificationOutcome {
        if !host_result.dispatched {
            return VerificationOutcome::Failed {
                reason: host_result
                    .error
                    .clone()
                    .unwrap_or_else(|| "Host did not dispatch action".into()),
            };
        }

        // Non-UI queries verify directly via host result payload.
        match tool {
            ToolCall::ScreenObserve { .. }
            | ToolCall::ScreenGetChanges { .. }
            | ToolCall::ScreenGetElement { .. }
            | ToolCall::ContactsSearch { .. }
            | ToolCall::DeviceGetInfo => {
                return VerificationOutcome::Observed {
                    summary: format!("{} completed via {}", tool.name(), host_result.method_used),
                };
            }
            ToolCall::DeviceSetDnd { enabled, .. } => {
                let confirmed = host_result
                    .payload
                    .get("dnd_enabled")
                    .and_then(|v| v.as_bool())
                    .map(|b| b == *enabled)
                    .unwrap_or(false);
                return if confirmed {
                    VerificationOutcome::Verified {
                        evidence: format!("System DND state confirmed: enabled={enabled}"),
                    }
                } else {
                    VerificationOutcome::Failed {
                        reason: "DND state did not match requested value (check Notification Policy permission)"
                            .into(),
                    }
                };
            }
            _ => {}
        }

        // Every UI-mutating action requires a fresh post-action observation.
        if !fresh_observation {
            return VerificationOutcome::Indeterminate {
                reason: "No fresh post-action screen observation was received; refusing to verify from a stale snapshot".into(),
            };
        }

        let (Some(prev), Some(curr)) = (before, after) else {
            return VerificationOutcome::Indeterminate {
                reason: "Missing before/after ScreenState for post-action verification".into(),
            };
        };

        // If fresh state is not newer than the pre-action state, it is stale.
        if curr.screen_version < prev.screen_version || curr.timestamp < prev.timestamp {
            return VerificationOutcome::Indeterminate {
                reason: "Post-action observation is older than the pre-action state".into(),
            };
        }

        // Unexpected permission or error dialog: definitive failure of intended effect.
        if !prev.dialog_present && curr.dialog_present {
            let dialog_text = curr
                .window_title
                .clone()
                .unwrap_or_else(|| "Unexpected dialog appeared".into());
            return VerificationOutcome::Failed {
                reason: format!("Unexpected dialog appeared: {dialog_text}"),
            };
        }

        if curr.is_loading && prev.state_hash == curr.state_hash {
            return VerificationOutcome::Indeterminate {
                reason: "Screen shows loading indicator; waiting for settle".into(),
            };
        }

        let diff = compute_diff(prev, curr);

        match tool {
            ToolCall::AppsLaunch {
                app_name_or_package,
                ..
            }
            | ToolCall::AppsSwitch {
                app_name_or_package,
                ..
            } => verify_app_launch(app_name_or_package, host_result, curr),

            ToolCall::UiTypeText {
                text,
                element_id,
                clear_existing,
                ..
            } => verify_text_entry(
                text,
                element_id.as_deref(),
                *clear_existing,
                prev,
                curr,
                host_result,
            ),

            ToolCall::UiScroll { .. } => verify_scroll(&diff, curr),

            ToolCall::UiSwipe { .. } => verify_scroll(&diff, curr),

            ToolCall::UiTap {
                element_id, label, ..
            } => verify_tap(
                element_id.as_deref(),
                label.as_deref(),
                prev,
                curr,
                host_result,
                &diff,
            ),

            ToolCall::UiLongPress {
                element_id, label, ..
            } => verify_tap(
                element_id.as_deref(),
                label.as_deref(),
                prev,
                curr,
                host_result,
                &diff,
            ),

            ToolCall::UiPressKey { key, .. } => {
                if matches!(key, crate::tool_registry::DeviceKey::Enter) {
                    let submit_ev = submission_evidence(prev, curr, host_result);
                    if let Some(evidence) = submit_ev {
                        return VerificationOutcome::Verified { evidence };
                    }
                }
                if has_meaningful_transition(&diff) {
                    VerificationOutcome::Verified {
                        evidence: format!("Key press verified ({})", diff.summary),
                    }
                } else {
                    VerificationOutcome::Failed {
                        reason: "Key press produced no observable screen change".into(),
                    }
                }
            }

            ToolCall::DevicePressBack { .. } | ToolCall::DevicePressHome { .. } => {
                if has_meaningful_transition(&diff) {
                    VerificationOutcome::Verified {
                        evidence: format!("Navigation verified ({})", diff.summary),
                    }
                } else {
                    VerificationOutcome::Failed {
                        reason: "Back/Home produced no observable screen change".into(),
                    }
                }
            }

            _ => {
                if has_meaningful_transition(&diff) {
                    VerificationOutcome::Verified {
                        evidence: format!("Screen transitioned ({})", diff.summary),
                    }
                } else {
                    VerificationOutcome::Failed {
                        reason: "Dispatched interaction produced no observable screen change"
                            .into(),
                    }
                }
            }
        }
    }
}

fn has_meaningful_transition(diff: &crate::screen_model::ScreenDiff) -> bool {
    diff.changes.iter().any(|c| {
        !matches!(
            c,
            ScreenChangeKind::FocusChanged | ScreenChangeKind::KeyboardToggled { .. }
        )
    })
}

fn verify_app_launch(
    requested: &str,
    host_result: &HostActionResult,
    curr: &ScreenState,
) -> VerificationOutcome {
    let payload_pkg = host_result
        .payload
        .get("package_name")
        .and_then(|v| v.as_str())
        .filter(|s| !s.trim().is_empty());

    if let Some(pkg) = payload_pkg {
        if curr.foreground_app.eq_ignore_ascii_case(pkg) {
            return VerificationOutcome::Verified {
                evidence: format!("Expected package '{pkg}' is in the foreground"),
            };
        }
        return VerificationOutcome::Failed {
            reason: format!(
                "Expected package '{pkg}' is not in the foreground (current '{}')",
                curr.foreground_app
            ),
        };
    }

    let target = requested.trim().to_ascii_lowercase();
    let current = curr.foreground_app.to_ascii_lowercase();
    if !target.is_empty() && (current == target || current.contains(&target)) {
        VerificationOutcome::Verified {
            evidence: format!("Foreground app is now '{}'", curr.foreground_app),
        }
    } else {
        VerificationOutcome::Failed {
            reason: format!(
                "App '{}' is not in the foreground (current '{}')",
                requested, curr.foreground_app
            ),
        }
    }
}

fn find_text_target<'a>(
    element_id: Option<&str>,
    prev: &'a ScreenState,
    curr: &'a ScreenState,
) -> Option<&'a UiElement> {
    if let Some(id) = element_id {
        if let Some(el) = curr.find_by_id(id) {
            return Some(el);
        }
    }
    // Fall back to the previously focused editable element, matched by id or bounds.
    let prev_target = prev
        .focused_ui_element()
        .filter(|e| e.editable)
        .or_else(|| prev.visible_elements.iter().find(|e| e.editable));
    let prev_target = prev_target?;
    curr.find_by_id(&prev_target.id)
        .or_else(|| {
            curr.visible_elements
                .iter()
                .find(|e| e.editable && e.bounds == prev_target.bounds)
        })
        .or_else(|| {
            curr.visible_elements
                .iter()
                .find(|e| e.focused && e.editable)
        })
}

fn verify_text_entry(
    text: &str,
    element_id: Option<&str>,
    clear_existing: bool,
    prev: &ScreenState,
    curr: &ScreenState,
    host_result: &HostActionResult,
) -> VerificationOutcome {
    let typed = text.trim();
    let Some(target) = find_text_target(element_id, prev, curr) else {
        return VerificationOutcome::Failed {
            reason: "Target text field was not found after typing; unrelated screen changes are not accepted as evidence".into(),
        };
    };
    if !target.editable {
        return VerificationOutcome::Failed {
            reason: "Target element is not an editable text field".into(),
        };
    }
    if target.password || target_is_sensitive_name(target) {
        return VerificationOutcome::Failed {
            reason: "Refusing to verify text entry into a sensitive credential field".into(),
        };
    }
    let actual = target.text.as_deref().unwrap_or("");
    let content_ok = if typed.is_empty() {
        actual.trim().is_empty()
    } else if clear_existing {
        actual.trim() == typed
    } else {
        actual.contains(typed)
    };
    if !content_ok {
        // Some custom-rendered fields report an empty text in accessibility but the host
        // confirms the text was set. In that case only accept if the target itself is the
        // editable field and the host reports the final text; never accept unrelated UI changes.
        let host_typed = host_result
            .payload
            .get("text")
            .and_then(|v| v.as_str())
            .is_some_and(|t| t.trim() == typed);
        let target_empty_before = prev
            .find_by_id(&target.id)
            .and_then(|e| e.text.as_deref())
            .map(str::trim)
            .unwrap_or("")
            .is_empty();
        if host_typed && actual.trim().is_empty() && target.focused && target_empty_before {
            return VerificationOutcome::Indeterminate {
                reason:
                    "Host reported text set but the accessible field still reports empty content"
                        .into(),
            };
        }
        return VerificationOutcome::Failed {
            reason: format!(
                "Typed text mismatch in target field '{}' (expected '{}', observed '{}')",
                target.id, typed, actual
            ),
        };
    }
    VerificationOutcome::Verified {
        evidence: format!("Text verified in target field '{}'", target.id),
    }
}

fn target_is_sensitive_name(el: &UiElement) -> bool {
    let sources = [el.resource_id.as_deref(), el.hint_text.as_deref()];
    for s in sources.into_iter().flatten() {
        let l = s.to_ascii_lowercase();
        if l.contains("password")
            || l.contains("otp")
            || l.contains("verification")
            || l.contains("cvv")
        {
            return true;
        }
    }
    false
}

fn verify_scroll(
    diff: &crate::screen_model::ScreenDiff,
    _curr: &ScreenState,
) -> VerificationOutcome {
    if diff.changes.iter().any(|c| {
        matches!(
            c,
            ScreenChangeKind::ScrollChanged
                | ScreenChangeKind::HierarchyChanged
                | ScreenChangeKind::TextChanged
        )
    }) {
        VerificationOutcome::Verified {
            evidence: format!("Scroll/swipe moved content ({})", diff.summary),
        }
    } else {
        VerificationOutcome::Failed {
            reason: "Scroll/swipe reached boundary or produced no visible content shift".into(),
        }
    }
}

fn submission_evidence(
    prev: &ScreenState,
    curr: &ScreenState,
    host_result: &HostActionResult,
) -> Option<String> {
    if host_result
        .payload
        .get("submitted")
        .and_then(|v| v.as_bool())
        == Some(true)
    {
        return Some("Message submission confirmed by host (delivery not verified)".into());
    }
    let draft_before = prev
        .visible_elements
        .iter()
        .filter(|e| e.editable)
        .filter_map(|e| e.text.as_deref())
        .map(str::trim)
        .find(|t| !t.is_empty());
    let draft_after = curr
        .visible_elements
        .iter()
        .filter(|e| e.editable)
        .filter_map(|e| e.text.as_deref())
        .map(str::trim)
        .find(|t| !t.is_empty());
    if draft_before.is_some() && draft_after.is_none() {
        return Some(
            "Message draft cleared after submission (submission observed; delivery not verified)"
                .into(),
        );
    }
    if let Some(draft) = draft_before {
        // The sent text may now appear as a rendered (non-editable) message bubble.
        if curr
            .visible_elements
            .iter()
            .any(|e| !e.editable && e.primary_label().is_some_and(|l| l.contains(draft)))
        {
            return Some("Sent message appeared in conversation view (submission observed; delivery not verified)".into());
        }
    }
    None
}

fn verify_tap(
    element_id: Option<&str>,
    label: Option<&str>,
    prev: &ScreenState,
    curr: &ScreenState,
    host_result: &HostActionResult,
    diff: &crate::screen_model::ScreenDiff,
) -> VerificationOutcome {
    let target_label = label.unwrap_or("").to_ascii_lowercase();
    let target_element = element_id
        .and_then(|id| prev.find_by_id(id))
        .or_else(|| prev.focused_ui_element());
    let target_res = target_element
        .and_then(|e| e.resource_id.as_deref())
        .unwrap_or("")
        .to_ascii_lowercase();
    let is_send_action = target_label == "send"
        || target_label.starts_with("send ")
        || target_res.ends_with("send")
        || target_res.contains("send_btn")
        || target_res.contains("send_button");

    if is_send_action || host_result.payload.get("submitted").is_some() {
        if let Some(evidence) = submission_evidence(prev, curr, host_result) {
            return VerificationOutcome::Verified { evidence };
        }
        // Composition vs sending: if the screen changed but submission is not evidenced,
        // report indeterminate — never claim delivery or success.
        return VerificationOutcome::Indeterminate {
            reason: "Messaging submission could not be confirmed from fresh screen evidence; the message may only be composed".into(),
        };
    }

    // Checkbox / switch / selection state change on the target is reliable evidence.
    if let Some(target) = target_element {
        let changed_target_state = curr.find_by_id(&target.id).is_some_and(|after_el| {
            after_el.checked != target.checked || after_el.selected != target.selected
        });
        if changed_target_state {
            return VerificationOutcome::Verified {
                evidence: format!("Target element state changed for '{}'", target.id),
            };
        }
    }

    if has_meaningful_transition(diff) {
        // Require evidence tied to the target or a clear state transition.
        let target_touched = target_element.is_some_and(|t| {
            diff.added_elements.iter().any(|e| e.id == t.id)
                || diff.removed_element_ids.iter().any(|id| id == &t.id)
                || diff.modified_elements.iter().any(|m| m.id == t.id)
        });
        if target_touched
            || !diff.added_elements.is_empty()
            || !diff.removed_element_ids.is_empty()
            || diff.changes.iter().any(|c| {
                matches!(
                    c,
                    ScreenChangeKind::AppTransition { .. }
                        | ScreenChangeKind::ActivityChanged { .. }
                        | ScreenChangeKind::DialogAppeared { .. }
                        | ScreenChangeKind::DialogDismissed
                        | ScreenChangeKind::SelectionChanged
                )
            })
        {
            return VerificationOutcome::Verified {
                evidence: format!(
                    "Tap produced a target-specific state transition ({})",
                    diff.summary
                ),
            };
        }
        return VerificationOutcome::Indeterminate {
            reason: format!(
                "Screen changed after tap but the change is not clearly tied to the requested target ({})",
                diff.summary
            ),
        };
    }

    VerificationOutcome::Failed {
        reason: "Dispatched tap produced no observable state transition".into(),
    }
}
