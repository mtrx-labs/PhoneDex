use crate::action_engine::{
    verify_not_stale, ActionEngine, HostActionResult, HostCommand, VisualAnnotation,
};
use crate::audit::{AuditCategory, AuditEntry, AuditLog};
use crate::conversation::{ConversationStore, SpeakerRole};
use crate::errors::{PhoneDexError, Result};
use crate::event_bus::{AgentEvent, EventBus};
use crate::perception::{ElementQuery, PerceptionEngine};
use crate::planner::Planner;
use crate::policy::{PolicyDecision, PolicyEngine};
use crate::screen_model::ScreenState;
use crate::session::{AgentSessionState, SessionManager};
use crate::tool_registry::ToolCall;
use crate::verification::{VerificationEngine, VerificationOutcome};
use async_trait::async_trait;
use parking_lot::Mutex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::oneshot;
use tokio_util::sync::CancellationToken;

/// Platform bridge implemented by Android (via JNI) or mock harnesses in Rust tests.
#[async_trait]
pub trait HostBridge: Send + Sync {
    async fn execute_host_command(
        &self,
        action_id: &str,
        command: HostCommand,
    ) -> Result<HostActionResult>;
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ToolExecutionResponse {
    pub call_id: String,
    pub tool_name: String,
    pub is_error: bool,
    pub result: Value,
}

/// Shared mutable state protected by fine-grained sync locks (never held across `.await`).
pub struct AgentCoreState {
    pub perception: PerceptionEngine,
    pub policy: PolicyEngine,
    pub action_engine: ActionEngine,
    pub verification: VerificationEngine,
    pub planner: Planner,
    pub session: SessionManager,
    pub conversation: ConversationStore,
    pub audit: AuditLog,
    pub pending_approvals: HashMap<String, oneshot::Sender<bool>>,
    pub active_call_ids: HashSet<String>,
    pub completed_call_ids: HashSet<String>,
}

impl AgentCoreState {
    pub fn record_audit(
        &mut self,
        category: AuditCategory,
        title: impl Into<String>,
        details: impl Into<String>,
        policy_decision: Option<String>,
        success: Option<bool>,
    ) -> AuditEntry {
        let sid = self.session.session_id.clone();
        let ver = self.perception.current_state().map(|s| s.screen_version);
        let app = self
            .perception
            .current_state()
            .map(|s| s.foreground_app.clone());
        self.audit.record(
            &sid,
            category,
            title,
            details,
            ver,
            app,
            policy_decision,
            success,
        )
    }
}

impl Default for AgentCoreState {
    fn default() -> Self {
        Self {
            perception: PerceptionEngine::new(),
            policy: PolicyEngine::default(),
            action_engine: ActionEngine::new(),
            verification: VerificationEngine::new(),
            planner: Planner::new(),
            session: SessionManager::new(),
            conversation: ConversationStore::new(),
            audit: AuditLog::new(),
            pending_approvals: HashMap::new(),
            active_call_ids: HashSet::new(),
            completed_call_ids: HashSet::new(),
        }
    }
}

/// Executes the OBSERVE -> UNDERSTAND -> PLAN -> ACT -> VERIFY -> REPLAN loop per tool call.
/// UI-mutating actions are serialized through a single async gate; read-only observations
/// may run concurrently when safe.
pub struct TaskEngine {
    pub state: Arc<Mutex<AgentCoreState>>,
    pub events: Arc<EventBus>,
    pub host: Arc<dyn HostBridge>,
    pub verify_settle_delay: Duration,
    pub action_timeout: Duration,
    mutation_gate: tokio::sync::Mutex<()>,
}

impl TaskEngine {
    pub fn new(
        state: Arc<Mutex<AgentCoreState>>,
        events: Arc<EventBus>,
        host: Arc<dyn HostBridge>,
    ) -> Self {
        Self {
            state,
            events,
            host,
            verify_settle_delay: Duration::from_millis(240),
            action_timeout: Duration::from_secs(25),
            mutation_gate: tokio::sync::Mutex::new(()),
        }
    }

    pub async fn execute_tool_call(
        &self,
        call_id: String,
        tool_name: String,
        args: Value,
        turn_token: CancellationToken,
    ) -> ToolExecutionResponse {
        let parsed = ToolCall::from_gemini_call(&tool_name, args.clone());
        let is_mutating = parsed.as_ref().map(|t| t.is_mutating_ui()).unwrap_or(false);

        // Duplicate-call protection: reject an id that is currently executing or already done.
        {
            let mut guard = self.state.lock();
            if guard.completed_call_ids.contains(&call_id)
                || guard.active_call_ids.contains(&call_id)
            {
                return error_response(
                    call_id,
                    tool_name,
                    "Duplicate tool call id rejected: a call with this id already exists",
                );
            }
            guard.active_call_ids.insert(call_id.clone());
        }

        // Serialize UI mutations; read-only tools do not take this gate.
        let _gate = if is_mutating {
            Some(self.mutation_gate.lock().await)
        } else {
            None
        };

        let response = self
            .execute_tool_call_inner(call_id.clone(), tool_name, args, turn_token)
            .await;

        let mut guard = self.state.lock();
        guard.active_call_ids.remove(&call_id);
        guard.completed_call_ids.insert(call_id);
        // Bound the completed set (keep memory bounded over a long session).
        if guard.completed_call_ids.len() > 2048 {
            let excess = guard.completed_call_ids.len() - 1024;
            let to_remove: Vec<String> = guard
                .completed_call_ids
                .iter()
                .take(excess)
                .cloned()
                .collect();
            for id in to_remove {
                guard.completed_call_ids.remove(&id);
            }
        }
        response
    }

    async fn execute_tool_call_inner(
        &self,
        call_id: String,
        tool_name: String,
        args: Value,
        turn_token: CancellationToken,
    ) -> ToolExecutionResponse {
        if turn_token.is_cancelled() {
            return error_response(call_id, tool_name, "Task was interrupted or cancelled");
        }

        let tool = match ToolCall::from_gemini_call(&tool_name, args) {
            Ok(t) => t,
            Err(err) => {
                return error_response(
                    call_id,
                    tool_name,
                    &format!("Invalid tool arguments: {err}"),
                );
            }
        };
        let canonical_name = tool.name().to_string();

        // Capture session/task ownership at the start of the call. Results from a stale
        // task must never be applied to a newer task/session.
        let (session_id_owned, task_id_owned) = {
            let guard = self.state.lock();
            (
                guard.session.session_id.clone(),
                guard
                    .planner
                    .current_plan()
                    .map(|p| p.task_id.clone())
                    .unwrap_or_default(),
            )
        };

        // Handle purely internal/inspection tools without mutating device state.
        match &tool {
            ToolCall::ScreenGetChanges { since_version } => {
                let payload = {
                    let guard = self.state.lock();
                    let diff = guard.perception.last_diff().cloned();
                    let current = guard.perception.build_context_summary(40);
                    json!({
                        "since_version": since_version,
                        "diff": diff,
                        "current_screen": current,
                    })
                };
                return ToolExecutionResponse {
                    call_id,
                    tool_name: canonical_name,
                    is_error: false,
                    result: payload,
                };
            }
            ToolCall::ScreenGetElement { element_id, query } => {
                let payload = {
                    let guard = self.state.lock();
                    let found = guard
                        .perception
                        .find_element(&ElementQuery {
                            element_id: element_id.clone(),
                            text: query.clone(),
                            ..Default::default()
                        })
                        .cloned();
                    json!({
                        "found": found.is_some(),
                        "element": found,
                        "screen_version": guard.perception.current_state().map(|s| s.screen_version),
                    })
                };
                return ToolExecutionResponse {
                    call_id,
                    tool_name: canonical_name,
                    is_error: false,
                    result: payload,
                };
            }
            ToolCall::AgentRequestClarification { question, options } => {
                if !self.still_owns_task(&turn_token, &session_id_owned, &task_id_owned) {
                    return error_response(
                        call_id,
                        canonical_name,
                        "Stale task result discarded after interruption",
                    );
                }
                {
                    let mut guard = self.state.lock();
                    guard.session.transition(AgentSessionState::Listening);
                    guard.session.current_action_label = Some("Waiting for clarification".into());
                    guard
                        .conversation
                        .push_turn(SpeakerRole::Agent, question.clone(), true, None);
                    let entry = guard.record_audit(
                        AuditCategory::Session,
                        "Clarification requested",
                        question.clone(),
                        None,
                        Some(true),
                    );
                    self.events.publish(AgentEvent::AuditLogged { entry });
                }
                self.events.publish(AgentEvent::ClarificationRequired {
                    question: question.clone(),
                    options: options.clone(),
                });
                self.publish_state_event();
                return ToolExecutionResponse {
                    call_id,
                    tool_name: canonical_name,
                    is_error: false,
                    result: json!({ "status": "awaiting_user_clarification", "question": question }),
                };
            }
            ToolCall::AgentCompleteTask {
                summary,
                spoken_response,
            } => {
                if !self.still_owns_task(&turn_token, &session_id_owned, &task_id_owned) {
                    return error_response(
                        call_id,
                        canonical_name,
                        "Stale task result discarded after interruption",
                    );
                }
                {
                    let mut guard = self.state.lock();
                    guard.planner.complete_current_task(summary);
                    guard.session.transition(AgentSessionState::Completed);
                    guard.session.current_action_label = None;
                    guard.conversation.push_turn(
                        SpeakerRole::Agent,
                        spoken_response.clone(),
                        true,
                        None,
                    );
                    let entry = guard.record_audit(
                        AuditCategory::Session,
                        "Task completed",
                        summary.clone(),
                        None,
                        Some(true),
                    );
                    self.events.publish(AgentEvent::AuditLogged { entry });
                    if let Some(plan) = guard.planner.current_plan() {
                        self.events
                            .publish(AgentEvent::PlanUpdated { plan: plan.clone() });
                    }
                }
                self.events.publish(AgentEvent::ClearAnnotations);
                self.events.publish(AgentEvent::TaskCompleted {
                    summary: summary.clone(),
                    spoken_response: spoken_response.clone(),
                });
                self.publish_state_event();
                return ToolExecutionResponse {
                    call_id,
                    tool_name: canonical_name,
                    is_error: false,
                    result: json!({ "status": "completed", "summary": summary }),
                };
            }
            _ => {}
        }

        // Wait if paused (still cancellable via turn_token).
        if let Err(err) = self.wait_if_paused(&turn_token).await {
            return error_response(call_id, canonical_name, &err.to_string());
        }
        if !self.still_owns_task(&turn_token, &session_id_owned, &task_id_owned) {
            return error_response(
                call_id,
                canonical_name,
                "Stale task result discarded after interruption",
            );
        }

        // Refresh ownership after pause wait (a new instruction may have arrived).
        let (session_id_owned, task_id_owned) = {
            let guard = self.state.lock();
            (
                guard.session.session_id.clone(),
                guard
                    .planner
                    .current_plan()
                    .map(|p| p.task_id.clone())
                    .unwrap_or_default(),
            )
        };

        // STEP 1 & 2: OBSERVE + PREPARE ACTION + EVALUATE SAFETY POLICY
        enum PrepStep {
            Ready(
                crate::action_engine::PreparedAction,
                Option<ScreenState>,
                u64,
            ),
            NeedApproval(
                Box<crate::policy::ConfirmationRequest>,
                crate::action_engine::PreparedAction,
                Option<ScreenState>,
                u64,
            ),
            Denied(String),
        }

        let prep = {
            let mut guard = self.state.lock();
            let before_state = guard.perception.current_state().cloned();
            let obs_before = guard.perception.observation_generation();
            let prepared = match guard.action_engine.prepare_action(&tool, &guard.perception) {
                Ok(p) => p,
                Err(e) => {
                    let screen_summary = guard.perception.build_context_summary(40);
                    let entry = guard.record_audit(
                        AuditCategory::Action,
                        format!("Action rejected before dispatch: {canonical_name}"),
                        e.to_string(),
                        None,
                        Some(false),
                    );
                    self.events.publish(AgentEvent::AuditLogged { entry });
                    return ToolExecutionResponse {
                        call_id,
                        tool_name: canonical_name,
                        is_error: true,
                        result: json!({
                            "error": e.to_string(),
                            "current_screen": screen_summary,
                        }),
                    };
                }
            };

            let decision = guard.policy.evaluate_with_context(
                &tool,
                before_state.as_ref(),
                prepared.target_element.as_ref(),
                &session_id_owned,
                &task_id_owned,
            );
            let sid = guard.session.session_id.clone();
            let ver = before_state.as_ref().map(|s| s.screen_version);
            let app = before_state.as_ref().map(|s| s.foreground_app.clone());

            match decision {
                PolicyDecision::Allow => {
                    let entry = guard.audit.record(
                        &sid,
                        AuditCategory::Policy,
                        format!("Policy allowed: {canonical_name}"),
                        "Allowed without confirmation",
                        ver,
                        app,
                        Some("allow".into()),
                        Some(true),
                    );
                    self.events.publish(AgentEvent::AuditLogged { entry });
                    PrepStep::Ready(prepared, before_state, obs_before)
                }
                PolicyDecision::Deny(violation) => {
                    let entry = guard.audit.record(
                        &sid,
                        AuditCategory::Policy,
                        format!("Policy DENIED: {}", violation.rule_id),
                        violation.reason.clone(),
                        ver,
                        app,
                        Some("deny".into()),
                        Some(false),
                    );
                    self.events.publish(AgentEvent::AuditLogged { entry });
                    PrepStep::Denied(format!(
                        "FORBIDDEN by local safety policy ({}): {}",
                        violation.rule_id, violation.reason
                    ))
                }
                PolicyDecision::RequireConfirmation(req) => {
                    let entry = guard.audit.record(
                        &sid,
                        AuditCategory::Policy,
                        format!("Confirmation required: {}", req.action_summary),
                        req.details.clone(),
                        ver,
                        app,
                        Some("require_confirmation".into()),
                        None,
                    );
                    self.events.publish(AgentEvent::AuditLogged { entry });
                    PrepStep::NeedApproval(req, prepared, before_state, obs_before)
                }
            }
        };

        let (prepared, before_state, obs_before) = match prep {
            PrepStep::Denied(reason) => {
                return error_response(call_id, canonical_name, &reason);
            }
            PrepStep::Ready(p, b, obs) => (p, b, obs),
            PrepStep::NeedApproval(req, p, b, obs) => {
                let (tx, rx) = oneshot::channel::<bool>();
                {
                    let mut guard = self.state.lock();
                    guard.pending_approvals.insert(req.request_id.clone(), tx);
                    guard
                        .session
                        .transition(AgentSessionState::AwaitingApproval);
                    guard.session.current_action_label = Some(req.action_summary.clone());
                }
                self.events.publish(AgentEvent::ApprovalRequired {
                    request: (*req).clone(),
                });
                self.publish_state_event();

                let approved = tokio::select! {
                    _ = turn_token.cancelled() => {
                        let mut guard = self.state.lock();
                        guard.pending_approvals.remove(&req.request_id);
                        guard.policy.clear_approvals();
                        return error_response(call_id, canonical_name, "Approval cancelled by interruption");
                    }
                    res = rx => res.unwrap_or(false),
                };

                // If the task/session changed while awaiting approval, the approval is stale.
                if !self.still_owns_task(&turn_token, &session_id_owned, &task_id_owned) {
                    let mut guard = self.state.lock();
                    guard.pending_approvals.remove(&req.request_id);
                    guard.policy.clear_approvals();
                    return error_response(
                        call_id,
                        canonical_name,
                        "Approval invalidated because the task or screen context changed",
                    );
                }

                {
                    let mut guard = self.state.lock();
                    let sid = guard.session.session_id.clone();
                    let entry = guard.audit.record(
                        &sid,
                        AuditCategory::Policy,
                        if approved {
                            format!("User APPROVED: {}", req.action_summary)
                        } else {
                            format!("User REJECTED: {}", req.action_summary)
                        },
                        req.details.clone(),
                        b.as_ref().map(|s| s.screen_version),
                        b.as_ref().map(|s| s.foreground_app.clone()),
                        Some(if approved { "approved" } else { "rejected" }.into()),
                        Some(approved),
                    );
                    self.events.publish(AgentEvent::AuditLogged { entry });
                }

                if !approved {
                    if self.still_owns_task(&turn_token, &session_id_owned, &task_id_owned) {
                        self.state
                            .lock()
                            .session
                            .transition(AgentSessionState::Thinking);
                        self.publish_state_event();
                    }
                    return error_response(
                        call_id,
                        canonical_name,
                        "User explicitly rejected this action. Ask the user how they want to proceed.",
                    );
                }

                // Validate full approval binding: exact tool call, args, target, content,
                // task, session, and unchanged screen; then check staleness.
                let validation_err = {
                    let mut guard = self.state.lock();
                    let current_screen = guard.perception.current_state().cloned();
                    let task_now = guard
                        .planner
                        .current_plan()
                        .map(|p| p.task_id.clone())
                        .unwrap_or_default();
                    let sid_now = guard.session.session_id.clone();
                    match guard.policy.validate_approval(
                        &req.request_id,
                        &tool,
                        current_screen.as_ref(),
                        p.target_element.as_ref(),
                        &sid_now,
                        &task_now,
                    ) {
                        Err(e) => Some(e),
                        Ok(()) => verify_not_stale(&p, current_screen.as_ref())
                            .err()
                            .map(|e| e.to_string()),
                    }
                };
                if let Some(msg) = validation_err {
                    return error_response(call_id, canonical_name, &msg);
                }
                (p, b, obs)
            }
        };

        // Re-check ownership before mutating device state.
        if !self.still_owns_task(&turn_token, &session_id_owned, &task_id_owned) {
            return error_response(
                call_id,
                canonical_name,
                "Stale task result discarded before dispatch",
            );
        }

        // STEP 3: ACT (publish annotations + execute host command)
        {
            let mut guard = self.state.lock();
            guard.session.transition(AgentSessionState::Executing);
            guard.session.current_action_label = Some(canonical_name.clone());
            guard.planner.record_step_action(&canonical_name);
        }
        self.publish_state_event();

        if !prepared.annotations.is_empty() {
            self.events.publish(AgentEvent::AnnotationUpdate {
                annotations: prepared.annotations.clone(),
            });
        }

        let host_result = tokio::select! {
            _ = turn_token.cancelled() => {
                self.events.publish(AgentEvent::ClearAnnotations);
                return error_response(call_id, canonical_name, "Execution interrupted by user");
            }
            res = tokio::time::timeout(
                self.action_timeout,
                self.host.execute_host_command(&prepared.action_id, prepared.command.clone()),
            ) => {
                match res {
                    Err(_) => {
                        self.events.publish(AgentEvent::ClearAnnotations);
                        return error_response(call_id, canonical_name, "Host execution timed out");
                    }
                    Ok(Ok(r)) => r,
                    Ok(Err(e)) => {
                        self.events.publish(AgentEvent::ClearAnnotations);
                        return error_response(call_id, canonical_name, &format!("Host execution error: {e}"));
                    }
                }
            }
        };

        // Wait briefly for Android UI hierarchy / Accessibility events to settle after mutating action.
        if tool.is_mutating_ui() && !self.verify_settle_delay.is_zero() {
            tokio::select! {
                _ = turn_token.cancelled() => {
                    self.events.publish(AgentEvent::ClearAnnotations);
                    return error_response(call_id, canonical_name, "Verification interrupted by user");
                }
                _ = tokio::time::sleep(self.verify_settle_delay) => {}
            }
        }

        // Stale results must never mutate the new task/session.
        if !self.still_owns_task(&turn_token, &session_id_owned, &task_id_owned) {
            self.events.publish(AgentEvent::ClearAnnotations);
            return error_response(
                call_id,
                canonical_name,
                "Stale task result discarded after execution",
            );
        }

        // STEP 4 & 5: VERIFY + REPLAN
        let (outcome, recovery, screen_summary, diff_summary) = {
            let mut guard = self.state.lock();
            let after_state = guard.perception.current_state().cloned();
            let obs_after = guard.perception.observation_generation();
            // For read-only tools, an observation is not required to be newer than the
            // pre-state to report observed data; for mutations it is mandatory.
            let fresh_observation = if tool.is_mutating_ui() {
                obs_after > obs_before
            } else {
                true
            };
            let outcome = guard.verification.verify(
                &tool,
                &host_result,
                before_state.as_ref(),
                after_state.as_ref(),
                fresh_observation,
            );
            let recovery = guard.planner.record_outcome(&outcome);
            let summary_txt = match &outcome {
                VerificationOutcome::Verified { evidence } => {
                    format!("{canonical_name}: {evidence}")
                }
                VerificationOutcome::Observed { summary } => format!("{canonical_name}: {summary}"),
                VerificationOutcome::Dispatched { method_used } => {
                    format!("{canonical_name} (dispatched): {method_used}")
                }
                VerificationOutcome::Indeterminate { reason } => {
                    format!("{canonical_name} (indeterminate): {reason}")
                }
                VerificationOutcome::Failed { reason } => {
                    format!("{canonical_name} (failed): {reason}")
                }
            };
            guard.conversation.record_action_outcome(&summary_txt);

            let sid = guard.session.session_id.clone();
            let entry = guard.audit.record(
                &sid,
                AuditCategory::Verification,
                format!("Verified {canonical_name}"),
                summary_txt.clone(),
                after_state.as_ref().map(|s| s.screen_version),
                after_state.as_ref().map(|s| s.foreground_app.clone()),
                None,
                Some(outcome.is_success()),
            );
            self.events.publish(AgentEvent::AuditLogged { entry });
            self.events.publish(AgentEvent::ToolExecuted {
                tool_name: canonical_name.clone(),
                success: outcome.is_success(),
                summary: summary_txt,
            });
            if let Some(plan) = guard.planner.current_plan() {
                self.events
                    .publish(AgentEvent::PlanUpdated { plan: plan.clone() });
            }
            guard.session.transition(AgentSessionState::Thinking);
            guard.session.current_action_label = None;

            (
                outcome,
                recovery,
                guard.perception.build_context_summary(45),
                guard.perception.last_diff().map(|d| d.summary.clone()),
            )
        };

        // Show completed highlight briefly when verified, otherwise clear annotations.
        if outcome.is_success() {
            if let Some(el) = prepared.target_element {
                self.events.publish(AgentEvent::AnnotationUpdate {
                    annotations: vec![VisualAnnotation::CompletedHighlight {
                        id: prepared.action_id,
                        bounds: Some(el.bounds),
                        label: format!("Done: {canonical_name}"),
                    }],
                });
            } else {
                self.events.publish(AgentEvent::ClearAnnotations);
            }
        } else {
            self.events.publish(AgentEvent::ClearAnnotations);
        }
        self.publish_state_event();

        let is_error = matches!(outcome, VerificationOutcome::Failed { .. });
        ToolExecutionResponse {
            call_id,
            tool_name: canonical_name,
            is_error,
            result: json!({
                "verification": outcome,
                "recovery_hint": recovery,
                "method_used": host_result.method_used,
                "host_payload": host_result.payload,
                "diff_summary": diff_summary,
                "current_screen": screen_summary,
            }),
        }
    }

    /// True only when the turn token is still active and the call still belongs to the
    /// same session and task.
    fn still_owns_task(
        &self,
        turn_token: &CancellationToken,
        session_id: &str,
        task_id: &str,
    ) -> bool {
        if turn_token.is_cancelled() {
            return false;
        }
        let guard = self.state.lock();
        if guard.session.session_id != session_id {
            return false;
        }
        let current_task = guard
            .planner
            .current_plan()
            .map(|p| p.task_id.as_str())
            .unwrap_or("");
        current_task == task_id
    }

    async fn wait_if_paused(&self, turn_token: &CancellationToken) -> Result<()> {
        loop {
            if turn_token.is_cancelled() {
                return Err(PhoneDexError::SessionInterrupted);
            }
            let paused = self.state.lock().session.state() == AgentSessionState::Paused;
            if !paused {
                return Ok(());
            }
            tokio::select! {
                _ = turn_token.cancelled() => return Err(PhoneDexError::SessionInterrupted),
                _ = tokio::time::sleep(Duration::from_millis(80)) => {}
            }
        }
    }

    pub fn publish_state_event(&self) {
        let guard = self.state.lock();
        self.events.publish(AgentEvent::StateChanged {
            session_id: guard.session.session_id.clone(),
            state: guard.session.state(),
            instruction: guard.session.current_instruction.clone(),
            current_action: guard.session.current_action_label.clone(),
            error: guard.session.last_error.clone(),
        });
    }
}

fn error_response(call_id: String, tool_name: String, message: &str) -> ToolExecutionResponse {
    ToolExecutionResponse {
        call_id,
        tool_name,
        is_error: true,
        result: json!({ "error": message }),
    }
}
