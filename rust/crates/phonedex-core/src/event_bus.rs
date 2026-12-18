use crate::action_engine::VisualAnnotation;
use crate::audit::AuditEntry;
use crate::planner::TaskPlan;
use crate::policy::ConfirmationRequest;
use crate::session::AgentSessionState;
use serde::{Deserialize, Serialize};
use tokio::sync::broadcast;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "event_type", rename_all = "snake_case")]
pub enum AgentEvent {
    StateChanged {
        session_id: String,
        state: AgentSessionState,
        instruction: Option<String>,
        current_action: Option<String>,
        error: Option<String>,
    },
    PlanUpdated {
        plan: TaskPlan,
    },
    ScreenUpdated {
        screen_version: u64,
        foreground_app: String,
        element_count: usize,
        diff_summary: Option<String>,
    },
    AnnotationUpdate {
        annotations: Vec<VisualAnnotation>,
    },
    ClearAnnotations,
    ApprovalRequired {
        request: ConfirmationRequest,
    },
    ClarificationRequired {
        question: String,
        options: Vec<String>,
    },
    ToolExecuted {
        tool_name: String,
        success: bool,
        summary: String,
    },
    TranscriptUpdate {
        source: String,
        text: String,
        is_final: bool,
    },
    TaskCompleted {
        summary: String,
        spoken_response: String,
    },
    Interrupted {
        reason: String,
    },
    AuditLogged {
        entry: AuditEntry,
    },
}

#[derive(Debug)]
pub struct EventBus {
    sender: broadcast::Sender<AgentEvent>,
}

impl Default for EventBus {
    fn default() -> Self {
        Self::new(256)
    }
}

impl EventBus {
    pub fn new(capacity: usize) -> Self {
        let (sender, _) = broadcast::channel(capacity);
        Self { sender }
    }

    pub fn publish(&self, event: AgentEvent) {
        let _ = self.sender.send(event);
    }

    pub fn subscribe(&self) -> broadcast::Receiver<AgentEvent> {
        self.sender.subscribe()
    }
}
