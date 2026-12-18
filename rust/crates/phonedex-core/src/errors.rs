use thiserror::Error;

/// Unified error type across the PhoneDex Rust core.
#[derive(Debug, Error)]
pub enum PhoneDexError {
    #[error("Action denied by safety policy ({rule_id}): {reason}")]
    PolicyDenied { rule_id: String, reason: String },

    #[error("Action requires explicit user confirmation: {summary}")]
    ConfirmationRequired { request_id: String, summary: String },

    #[error("Screen state is stale (expected v{expected}, current v{current})")]
    StaleScreenState { expected: u64, current: u64 },

    #[error("Target UI element not found: {query}")]
    ElementNotFound { query: String },

    #[error("UI element '{element_id}' is not actionable: {reason}")]
    ElementNotActionable { element_id: String, reason: String },

    #[error("Action execution failed: {0}")]
    ActionExecutionFailed(String),

    #[error("Action verification failed: {0}")]
    VerificationFailed(String),

    #[error("Session interrupted by user barge-in")]
    SessionInterrupted,

    #[error("Session is paused")]
    SessionPaused,

    #[error("Invalid tool call '{tool}': {reason}")]
    InvalidToolCall { tool: String, reason: String },

    #[error("Invalid session state transition from {from} to {to}")]
    InvalidStateTransition { from: String, to: String },

    #[error("Serialization error: {0}")]
    Serialization(#[from] serde_json::Error),

    #[error("Host bridge error: {0}")]
    BridgeError(String),

    #[error("Operation cancelled")]
    Cancelled,
}

pub type Result<T> = std::result::Result<T, PhoneDexError>;
