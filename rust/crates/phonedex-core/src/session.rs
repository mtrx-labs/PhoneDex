use serde::{Deserialize, Serialize};
use tokio_util::sync::CancellationToken;
use uuid::Uuid;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AgentSessionState {
    Idle,
    WakeListening,
    Listening,
    Thinking,
    Executing,
    AwaitingApproval,
    Paused,
    Completed,
    Error,
    Stopped,
}

impl std::fmt::Display for AgentSessionState {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let s = match self {
            Self::Idle => "idle",
            Self::WakeListening => "wake_listening",
            Self::Listening => "listening",
            Self::Thinking => "thinking",
            Self::Executing => "executing",
            Self::AwaitingApproval => "awaiting_approval",
            Self::Paused => "paused",
            Self::Completed => "completed",
            Self::Error => "error",
            Self::Stopped => "stopped",
        };
        f.write_str(s)
    }
}

/// Manages session lifecycle, active cancellation token for barge-in, and pause/resume.
#[derive(Debug)]
pub struct SessionManager {
    pub session_id: String,
    state: AgentSessionState,
    previous_active_state: AgentSessionState,
    active_task_token: CancellationToken,
    pub turn_counter: u64,
    pub current_instruction: Option<String>,
    pub current_action_label: Option<String>,
    pub last_error: Option<String>,
}

impl Default for SessionManager {
    fn default() -> Self {
        Self::new()
    }
}

impl SessionManager {
    pub fn new() -> Self {
        Self {
            session_id: format!("sess-{}", Uuid::new_v4().simple()),
            state: AgentSessionState::Idle,
            previous_active_state: AgentSessionState::Idle,
            active_task_token: CancellationToken::new(),
            turn_counter: 0,
            current_instruction: None,
            current_action_label: None,
            last_error: None,
        }
    }

    pub fn state(&self) -> AgentSessionState {
        self.state
    }

    pub fn transition(&mut self, next: AgentSessionState) {
        if self.state != AgentSessionState::Paused {
            self.previous_active_state = self.state;
        }
        self.state = next;
        if next != AgentSessionState::Error {
            self.last_error = None;
        }
    }

    /// Cancels any in-flight task turn (barge-in / interruption) and allocates a fresh token.
    pub fn interrupt_and_rotate_token(&mut self) -> CancellationToken {
        self.active_task_token.cancel();
        self.active_task_token = CancellationToken::new();
        self.turn_counter += 1;
        self.current_action_label = None;
        self.active_task_token.clone()
    }

    pub fn current_token(&self) -> CancellationToken {
        self.active_task_token.clone()
    }

    pub fn pause(&mut self) {
        if !matches!(
            self.state,
            AgentSessionState::Idle | AgentSessionState::Stopped | AgentSessionState::Paused
        ) {
            self.previous_active_state = self.state;
            self.state = AgentSessionState::Paused;
        }
    }

    pub fn resume(&mut self) -> AgentSessionState {
        if self.state == AgentSessionState::Paused {
            self.state = if matches!(
                self.previous_active_state,
                AgentSessionState::Idle | AgentSessionState::Stopped
            ) {
                AgentSessionState::Listening
            } else {
                self.previous_active_state
            };
        }
        self.state
    }

    pub fn stop(&mut self) {
        self.active_task_token.cancel();
        self.active_task_token = CancellationToken::new();
        self.current_instruction = None;
        self.current_action_label = None;
        self.state = AgentSessionState::Stopped;
    }

    pub fn set_error(&mut self, msg: impl Into<String>) {
        self.last_error = Some(msg.into());
        self.state = AgentSessionState::Error;
    }
}
