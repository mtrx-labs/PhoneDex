use crate::verification::VerificationOutcome;
use serde::{Deserialize, Serialize};
use uuid::Uuid;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum StepStatus {
    Pending,
    InProgress,
    Completed,
    Failed,
    Skipped,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PlanStep {
    pub id: String,
    pub description: String,
    pub status: StepStatus,
    pub attempts: u32,
    pub notes: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TaskPlan {
    pub task_id: String,
    pub goal: String,
    pub steps: Vec<PlanStep>,
    pub active_step_index: Option<usize>,
    pub replan_count: u32,
    pub consecutive_failures: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RecoveryStrategy {
    WaitForLoading,
    InspectUnexpectedDialog,
    ScrollAndRetry,
    RefreshPerceptionAndReplan,
    AbortAndAskUser,
}

/// Manages active task plans, progress updates, and deterministic failure recovery hints.
#[derive(Debug, Default)]
pub struct Planner {
    current_plan: Option<TaskPlan>,
}

impl Planner {
    pub fn new() -> Self {
        Self { current_plan: None }
    }

    pub fn start_new_task(&mut self, goal: impl Into<String>) -> &TaskPlan {
        let goal_str = goal.into();
        let plan = TaskPlan {
            task_id: format!("task-{}", Uuid::new_v4().simple()),
            goal: goal_str.clone(),
            steps: vec![PlanStep {
                id: "step-1".into(),
                description: format!("Understand and execute: {goal_str}"),
                status: StepStatus::InProgress,
                attempts: 0,
                notes: None,
            }],
            active_step_index: Some(0),
            replan_count: 0,
            consecutive_failures: 0,
        };
        self.current_plan = Some(plan);
        self.current_plan.as_ref().unwrap()
    }

    pub fn current_plan(&self) -> Option<&TaskPlan> {
        self.current_plan.as_ref()
    }

    pub fn record_step_action(&mut self, action_desc: impl Into<String>) {
        if let Some(plan) = &mut self.current_plan {
            let desc = action_desc.into();
            if let Some(idx) = plan.active_step_index {
                if let Some(step) = plan.steps.get_mut(idx) {
                    step.attempts += 1;
                    step.notes = Some(desc);
                }
            }
        }
    }

    pub fn record_outcome(&mut self, outcome: &VerificationOutcome) -> Option<RecoveryStrategy> {
        let plan = self.current_plan.as_mut()?;
        match outcome {
            VerificationOutcome::Verified { evidence } => {
                plan.consecutive_failures = 0;
                if let Some(idx) = plan.active_step_index {
                    if let Some(step) = plan.steps.get_mut(idx) {
                        step.notes = Some(evidence.clone());
                    }
                }
                None
            }
            VerificationOutcome::Observed { .. } => None,
            VerificationOutcome::Dispatched { .. } => None,
            VerificationOutcome::Indeterminate { reason } => {
                let lower = reason.to_ascii_lowercase();
                if lower.contains("loading") {
                    Some(RecoveryStrategy::WaitForLoading)
                } else if lower.contains("dialog") {
                    plan.replan_count += 1;
                    Some(RecoveryStrategy::InspectUnexpectedDialog)
                } else {
                    plan.consecutive_failures += 1;
                    plan.replan_count += 1;
                    if plan.consecutive_failures >= 4 {
                        Some(RecoveryStrategy::AbortAndAskUser)
                    } else {
                        Some(RecoveryStrategy::RefreshPerceptionAndReplan)
                    }
                }
            }
            VerificationOutcome::Failed { reason } => {
                let lower = reason.to_ascii_lowercase();
                if lower.contains("unexpected dialog") {
                    plan.replan_count += 1;
                    return Some(RecoveryStrategy::InspectUnexpectedDialog);
                }
                plan.consecutive_failures += 1;
                plan.replan_count += 1;
                if plan.consecutive_failures >= 4 {
                    Some(RecoveryStrategy::AbortAndAskUser)
                } else if plan.consecutive_failures == 2 {
                    Some(RecoveryStrategy::ScrollAndRetry)
                } else {
                    Some(RecoveryStrategy::RefreshPerceptionAndReplan)
                }
            }
        }
    }

    pub fn complete_current_task(&mut self, summary: &str) {
        if let Some(plan) = &mut self.current_plan {
            for step in &mut plan.steps {
                if matches!(step.status, StepStatus::Pending | StepStatus::InProgress) {
                    step.status = StepStatus::Completed;
                }
            }
            plan.steps.push(PlanStep {
                id: format!("step-{}", plan.steps.len() + 1),
                description: summary.to_string(),
                status: StepStatus::Completed,
                attempts: 1,
                notes: None,
            });
            plan.active_step_index = None;
        }
    }

    pub fn cancel_current_task(&mut self, reason: &str) {
        if let Some(plan) = &mut self.current_plan {
            if let Some(idx) = plan.active_step_index {
                if let Some(step) = plan.steps.get_mut(idx) {
                    step.status = StepStatus::Failed;
                    step.notes = Some(reason.to_string());
                }
            }
            plan.active_step_index = None;
        }
    }
}
