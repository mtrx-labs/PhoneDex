use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;
use uuid::Uuid;

const MAX_TRANSCRIPT_TURNS: usize = 200;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SpeakerRole {
    User,
    Agent,
    System,
    Tool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ConversationTurn {
    pub id: String,
    pub role: SpeakerRole,
    pub text: String,
    pub is_final: bool,
    pub timestamp: DateTime<Utc>,
    pub metadata: Option<serde_json::Value>,
}

/// Manages conversation history, rolling transcripts, and recent action memory for context budgeting.
#[derive(Debug, Default)]
pub struct ConversationStore {
    turns: VecDeque<ConversationTurn>,
    recent_actions: VecDeque<String>,
}

impl ConversationStore {
    pub fn new() -> Self {
        Self {
            turns: VecDeque::with_capacity(MAX_TRANSCRIPT_TURNS),
            recent_actions: VecDeque::with_capacity(16),
        }
    }

    pub fn push_turn(
        &mut self,
        role: SpeakerRole,
        text: impl Into<String>,
        is_final: bool,
        metadata: Option<serde_json::Value>,
    ) -> ConversationTurn {
        let text_str = text.into();
        // If previous turn has same role and wasn't final, update it in place.
        if let Some(last) = self.turns.back_mut() {
            if last.role == role && !last.is_final {
                last.text = text_str;
                last.is_final = is_final;
                last.timestamp = Utc::now();
                last.metadata = metadata;
                return last.clone();
            }
        }

        let turn = ConversationTurn {
            id: format!("turn-{}", Uuid::new_v4().simple()),
            role,
            text: text_str,
            is_final,
            timestamp: Utc::now(),
            metadata,
        };
        if self.turns.len() == MAX_TRANSCRIPT_TURNS {
            self.turns.pop_front();
        }
        self.turns.push_back(turn.clone());
        turn
    }

    pub fn record_action_outcome(&mut self, summary: impl Into<String>) {
        if self.recent_actions.len() == 16 {
            self.recent_actions.pop_front();
        }
        self.recent_actions.push_back(summary.into());
    }

    pub fn recent_actions(&self) -> Vec<String> {
        self.recent_actions.iter().cloned().collect()
    }

    pub fn turns(&self) -> Vec<ConversationTurn> {
        self.turns.iter().cloned().collect()
    }

    pub fn clear(&mut self) {
        self.turns.clear();
        self.recent_actions.clear();
    }
}
