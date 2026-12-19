use crate::audit::{AuditCategory, AuditEntry};
use crate::conversation::{ConversationTurn, SpeakerRole};
use crate::event_bus::{AgentEvent, EventBus};
use crate::perception::ScreenContextSummary;
use crate::policy::SecurityPolicyConfig;
use crate::screen_model::RawScreenSnapshot;
use crate::session::AgentSessionState;
use crate::task_engine::{AgentCoreState, HostBridge, TaskEngine, ToolExecutionResponse};
use parking_lot::Mutex;
use serde_json::Value;
use std::sync::Arc;
use tokio_util::sync::CancellationToken;

/// Top-level orchestrator for PhoneDex's portable Rust core.
pub struct PhoneDexAgent {
    state: Arc<Mutex<AgentCoreState>>,
    events: Arc<EventBus>,
    task_engine: TaskEngine,
}

impl PhoneDexAgent {
    pub fn new(host: Arc<dyn HostBridge>) -> Self {
        let state = Arc::new(Mutex::new(AgentCoreState::default()));
        let events = Arc::new(EventBus::default());
        let task_engine = TaskEngine::new(state.clone(), events.clone(), host);
        Self {
            state,
            events,
            task_engine,
        }
    }

    pub fn with_verify_delay(mut self, delay: std::time::Duration) -> Self {
        self.task_engine.verify_settle_delay = delay;
        self
    }

    pub fn with_action_timeout(mut self, timeout: std::time::Duration) -> Self {
        self.task_engine.action_timeout = timeout;
        self
    }

    pub fn set_approval_ttl(&self, ttl: std::time::Duration) {
        self.state.lock().policy.set_approval_ttl(ttl);
    }

    pub fn subscribe_events(&self) -> tokio::sync::broadcast::Receiver<AgentEvent> {
        self.events.subscribe()
    }

    pub fn session_state(&self) -> AgentSessionState {
        self.state.lock().session.state()
    }

    pub fn update_policy_config(&self, config: SecurityPolicyConfig) {
        self.state.lock().policy.update_config(config);
    }

    /// Pushes a raw Android accessibility/screen snapshot into the perception pipeline.
    pub fn ingest_screen_snapshot(
        &self,
        snapshot: RawScreenSnapshot,
    ) -> Option<ScreenContextSummary> {
        let (changed, state, diff_summary, summary) = {
            let mut guard = self.state.lock();
            let res = guard.perception.ingest_snapshot(snapshot);
            let diff_sum = res.diff.as_ref().map(|d| d.summary.clone());
            let ctx = guard.perception.build_context_summary(45);
            (res.changed, res.state, diff_sum, ctx)
        };

        if changed {
            self.events.publish(AgentEvent::ScreenUpdated {
                screen_version: state.screen_version,
                foreground_app: state.foreground_app,
                element_count: state.visible_elements.len(),
                diff_summary,
            });
        }
        summary
    }

    pub fn current_screen_summary(&self) -> Option<ScreenContextSummary> {
        self.state.lock().perception.build_context_summary(45)
    }

    /// Starts or replaces the active user instruction (supports mid-execution barge-in).
    pub fn submit_user_instruction(&self, instruction: impl Into<String>) -> CancellationToken {
        let text = instruction.into();
        let token = {
            let mut guard = self.state.lock();
            let prev_state = guard.session.state();
            let token = guard.session.interrupt_and_rotate_token();
            if matches!(
                prev_state,
                AgentSessionState::Thinking
                    | AgentSessionState::Executing
                    | AgentSessionState::AwaitingApproval
            ) {
                let entry = guard.record_audit(
                    AuditCategory::Interruption,
                    "User barge-in",
                    format!("Interrupted previous task with: {text}"),
                    None,
                    Some(true),
                );
                self.events.publish(AgentEvent::AuditLogged { entry });
                self.events.publish(AgentEvent::Interrupted {
                    reason: "New user instruction received".into(),
                });
            }

            // Cancel any lingering pending approvals and invalidate approved tokens
            // belonging to the previous task.
            for (_, tx) in guard.pending_approvals.drain() {
                let _ = tx.send(false);
            }
            guard.policy.clear_approvals();

            guard.session.current_instruction = Some(text.clone());
            guard.session.transition(AgentSessionState::Thinking);
            guard.planner.start_new_task(text.clone());
            guard
                .conversation
                .push_turn(SpeakerRole::User, text.clone(), true, None);
            if let Some(plan) = guard.planner.current_plan() {
                self.events
                    .publish(AgentEvent::PlanUpdated { plan: plan.clone() });
            }
            let entry = guard.record_audit(
                AuditCategory::Session,
                "Instruction started",
                text,
                None,
                Some(true),
            );
            self.events.publish(AgentEvent::AuditLogged { entry });
            token
        };
        self.events.publish(AgentEvent::ClearAnnotations);
        self.task_engine.publish_state_event();
        token
    }

    /// Executes a single Gemini Live function call through the local policy, action, and verification engine.
    pub async fn handle_tool_call(
        &self,
        call_id: String,
        tool_name: String,
        args: Value,
    ) -> ToolExecutionResponse {
        let token = self.state.lock().session.current_token();
        self.task_engine
            .execute_tool_call(call_id, tool_name, args, token)
            .await
    }

    /// Interrupts the current action sequence immediately (e.g. voice barge-in or Stop button).
    pub fn interrupt(&self, reason: impl Into<String>) {
        let reason_str = reason.into();
        {
            let mut guard = self.state.lock();
            guard.session.interrupt_and_rotate_token();
            for (_, tx) in guard.pending_approvals.drain() {
                let _ = tx.send(false);
            }
            guard.policy.clear_approvals();
            guard.planner.cancel_current_task(&reason_str);
            guard.session.transition(AgentSessionState::Listening);
            let entry = guard.record_audit(
                AuditCategory::Interruption,
                "Agent interrupted",
                reason_str.clone(),
                None,
                Some(true),
            );
            self.events.publish(AgentEvent::AuditLogged { entry });
        }
        self.events.publish(AgentEvent::ClearAnnotations);
        self.events
            .publish(AgentEvent::Interrupted { reason: reason_str });
        self.task_engine.publish_state_event();
    }

    pub fn respond_to_approval(&self, request_id: &str, approved: bool) -> bool {
        let mut guard = self.state.lock();
        guard.policy.record_approval(request_id, approved);
        if let Some(tx) = guard.pending_approvals.remove(request_id) {
            let _ = tx.send(approved);
            true
        } else {
            false
        }
    }

    pub fn set_session_state(&self, next: AgentSessionState) {
        self.state.lock().session.transition(next);
        self.task_engine.publish_state_event();
    }

    pub fn pause(&self) {
        self.state.lock().session.pause();
        self.task_engine.publish_state_event();
    }

    pub fn resume(&self) {
        self.state.lock().session.resume();
        self.task_engine.publish_state_event();
    }

    pub fn stop(&self) {
        {
            let mut guard = self.state.lock();
            for (_, tx) in guard.pending_approvals.drain() {
                let _ = tx.send(false);
            }
            guard.policy.clear_approvals();
            guard.session.stop();
        }
        self.events.publish(AgentEvent::ClearAnnotations);
        self.task_engine.publish_state_event();
    }

    pub fn record_transcript(&self, source: &str, text: &str, is_final: bool) {
        let role = if source == "user" {
            SpeakerRole::User
        } else {
            SpeakerRole::Agent
        };
        self.state
            .lock()
            .conversation
            .push_turn(role, text, is_final, None);
        self.events.publish(AgentEvent::TranscriptUpdate {
            source: source.to_string(),
            text: text.to_string(),
            is_final,
        });
    }

    pub fn current_task_goal(&self) -> Option<String> {
        self.state
            .lock()
            .planner
            .current_plan()
            .map(|p| p.goal.clone())
    }

    pub fn audit_entries(&self) -> Vec<AuditEntry> {
        self.state.lock().audit.entries()
    }

    pub fn conversation_turns(&self) -> Vec<ConversationTurn> {
        self.state.lock().conversation.turns()
    }
}
