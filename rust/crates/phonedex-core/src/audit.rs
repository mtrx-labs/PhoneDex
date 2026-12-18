use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;
use uuid::Uuid;

const MAX_AUDIT_ENTRIES: usize = 500;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AuditCategory {
    Session,
    Perception,
    Policy,
    Action,
    Verification,
    Interruption,
    Error,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AuditEntry {
    pub id: String,
    pub timestamp: DateTime<Utc>,
    pub session_id: String,
    pub category: AuditCategory,
    pub title: String,
    pub details: String,
    pub screen_version: Option<u64>,
    pub foreground_app: Option<String>,
    pub policy_decision: Option<String>,
    pub success: Option<bool>,
}

/// Append-only auditable history of agent decisions, policy gates, and UI executions.
#[derive(Debug, Default)]
pub struct AuditLog {
    entries: VecDeque<AuditEntry>,
}

impl AuditLog {
    pub fn new() -> Self {
        Self {
            entries: VecDeque::with_capacity(MAX_AUDIT_ENTRIES),
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn record(
        &mut self,
        session_id: &str,
        category: AuditCategory,
        title: impl Into<String>,
        details: impl Into<String>,
        screen_version: Option<u64>,
        foreground_app: Option<String>,
        policy_decision: Option<String>,
        success: Option<bool>,
    ) -> AuditEntry {
        let entry = AuditEntry {
            id: format!("aud-{}", Uuid::new_v4().simple()),
            timestamp: Utc::now(),
            session_id: session_id.to_string(),
            category,
            title: title.into(),
            details: details.into(),
            screen_version,
            foreground_app,
            policy_decision,
            success,
        };
        if self.entries.len() == MAX_AUDIT_ENTRIES {
            self.entries.pop_front();
        }
        self.entries.push_back(entry.clone());
        entry
    }

    pub fn entries(&self) -> Vec<AuditEntry> {
        self.entries.iter().cloned().collect()
    }

    pub fn clear(&mut self) {
        self.entries.clear();
    }
}
