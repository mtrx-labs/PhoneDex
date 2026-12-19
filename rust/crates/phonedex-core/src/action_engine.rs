use crate::errors::{PhoneDexError, Result};
use crate::perception::{ElementQuery, PerceptionEngine};
use crate::screen_model::{RectBounds, ScreenDimensions, ScreenState, UiElement};
use crate::tool_registry::{DeviceKey, ScrollDirection, ToolCall};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

/// Visual annotation sent to the Android overlay before/during action execution.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum VisualAnnotation {
    TargetElement {
        id: String,
        bounds: RectBounds,
        label: String,
    },
    TapPoint {
        id: String,
        x: i32,
        y: i32,
        label: String,
    },
    ActiveInput {
        id: String,
        bounds: RectBounds,
        label: String,
    },
    ScrollIndicator {
        id: String,
        direction: ScrollDirection,
        bounds: Option<RectBounds>,
        label: String,
    },
    CompletedHighlight {
        id: String,
        bounds: Option<RectBounds>,
        label: String,
    },
}

/// Concrete low-level action command dispatched to the Kotlin Android platform host.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum HostCommand {
    ObserveScreen {
        include_screenshot: bool,
        reason: String,
    },
    SemanticTap {
        element_id: String,
        resource_id: Option<String>,
        fallback_x: i32,
        fallback_y: i32,
        bounds: RectBounds,
    },
    CoordinateTap {
        x: i32,
        y: i32,
    },
    SemanticLongPress {
        element_id: String,
        resource_id: Option<String>,
        fallback_x: i32,
        fallback_y: i32,
        duration_ms: u64,
    },
    CoordinateLongPress {
        x: i32,
        y: i32,
        duration_ms: u64,
    },
    Swipe {
        start_x: i32,
        start_y: i32,
        end_x: i32,
        end_y: i32,
        duration_ms: u64,
    },
    Scroll {
        direction: ScrollDirection,
        element_id: Option<String>,
        resource_id: Option<String>,
        bounds: Option<RectBounds>,
        distance_ratio: f32,
    },
    TypeText {
        element_id: Option<String>,
        resource_id: Option<String>,
        fallback_bounds: Option<RectBounds>,
        text: String,
        clear_existing: bool,
        submit: bool,
    },
    PressKey {
        key: DeviceKey,
    },
    PressBack,
    PressHome,
    LaunchApp {
        app_name_or_package: String,
    },
    SwitchApp {
        app_name_or_package: String,
    },
    SearchContacts {
        query: String,
    },
    GetDeviceInfo,
    SetDnd {
        enabled: bool,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PreparedAction {
    pub action_id: String,
    pub screen_version_at_prepare: u64,
    pub command: HostCommand,
    pub annotations: Vec<VisualAnnotation>,
    pub target_element: Option<UiElement>,
}

/// Outcome returned by Kotlin host after attempting a `HostCommand`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HostActionResult {
    pub action_id: String,
    pub dispatched: bool,
    pub method_used: String,
    pub error: Option<String>,
    pub payload: serde_json::Value,
}

/// Validates staleness, resolves target elements/bounds, and builds platform commands.
#[derive(Debug, Default)]
pub struct ActionEngine;

impl ActionEngine {
    pub fn new() -> Self {
        Self
    }

    pub fn resolve_target<'a>(
        &self,
        tool: &ToolCall,
        perception: &'a PerceptionEngine,
    ) -> Option<&'a UiElement> {
        match tool {
            ToolCall::UiTap {
                element_id, label, ..
            }
            | ToolCall::UiLongPress {
                element_id, label, ..
            } => perception
                .find_element(&ElementQuery {
                    element_id: element_id.clone(),
                    text: label.clone(),
                    interactive_only: true,
                    ..Default::default()
                })
                .or_else(|| {
                    perception.find_element(&ElementQuery {
                        element_id: element_id.clone(),
                        text: label.clone(),
                        interactive_only: false,
                        ..Default::default()
                    })
                }),
            ToolCall::UiTypeText { element_id, .. } => {
                if let Some(id) = element_id {
                    perception.find_element(&ElementQuery {
                        element_id: Some(id.clone()),
                        ..Default::default()
                    })
                } else {
                    // Only the explicitly focused element is an acceptable target.
                    // Never silently fall back to the first editable field on screen.
                    perception
                        .current_state()
                        .and_then(|s| s.focused_ui_element())
                        .filter(|e| e.editable && e.enabled)
                }
            }
            ToolCall::UiScroll { element_id, .. } => {
                if let Some(id) = element_id {
                    perception.find_element(&ElementQuery {
                        element_id: Some(id.clone()),
                        ..Default::default()
                    })
                } else {
                    perception
                        .current_state()
                        .and_then(|s| s.visible_elements.iter().find(|e| e.scrollable))
                }
            }
            _ => None,
        }
    }

    pub fn prepare_action(
        &self,
        tool: &ToolCall,
        perception: &PerceptionEngine,
    ) -> Result<PreparedAction> {
        let state = perception.current_state();
        let current_version = state.map(|s| s.screen_version).unwrap_or(0);
        let dims = state
            .map(|s| s.screen_dimensions.clone())
            .unwrap_or_default();

        // Check screen staleness on UI-bound calls.
        if let Some(expected) = expected_screen_version(tool) {
            if current_version == 0 {
                return Err(PhoneDexError::StaleScreenState {
                    expected,
                    current: 0,
                });
            }
            if expected != current_version {
                return Err(PhoneDexError::StaleScreenState {
                    expected,
                    current: current_version,
                });
            }
        }

        let target = self.resolve_target(tool, perception).cloned();
        let action_id = format!("act-{}", Uuid::new_v4().simple());
        let mut annotations = Vec::new();

        let command = match tool {
            ToolCall::ScreenObserve {
                include_screenshot,
                reason,
            } => HostCommand::ObserveScreen {
                include_screenshot: *include_screenshot,
                reason: reason.clone(),
            },

            ToolCall::UiTap {
                element_id,
                label,
                x,
                y,
                rationale,
                ..
            } => {
                if let Some(el) = target.as_ref() {
                    if !el.enabled {
                        return Err(PhoneDexError::ElementNotActionable {
                            element_id: el.id.clone(),
                            reason: "element is disabled".into(),
                        });
                    }
                    let (cx, cy) = el.bounds.center();
                    let tag = el
                        .primary_label()
                        .map(str::to_string)
                        .unwrap_or_else(|| rationale.clone());
                    annotations.push(VisualAnnotation::TargetElement {
                        id: action_id.clone(),
                        bounds: el.bounds,
                        label: tag.clone(),
                    });
                    annotations.push(VisualAnnotation::TapPoint {
                        id: format!("{action_id}-pt"),
                        x: cx,
                        y: cy,
                        label: tag,
                    });
                    HostCommand::SemanticTap {
                        element_id: el.id.clone(),
                        resource_id: el.resource_id.clone(),
                        fallback_x: cx,
                        fallback_y: cy,
                        bounds: el.bounds,
                    }
                } else if let (Some(px), Some(py)) = (x, y) {
                    let (cx, cy) = clamp_coordinates(*px, *py, &dims);
                    annotations.push(VisualAnnotation::TapPoint {
                        id: action_id.clone(),
                        x: cx,
                        y: cy,
                        label: rationale.clone(),
                    });
                    HostCommand::CoordinateTap { x: cx, y: cy }
                } else {
                    return Err(PhoneDexError::ElementNotFound {
                        query: element_id
                            .clone()
                            .or_else(|| label.clone())
                            .unwrap_or_else(|| "unspecified tap target".into()),
                    });
                }
            }

            ToolCall::UiLongPress {
                element_id,
                label,
                x,
                y,
                duration_ms,
                rationale,
                ..
            } => {
                let dur = duration_ms.unwrap_or(650).clamp(400, 3000);
                if let Some(el) = target.as_ref() {
                    let (cx, cy) = el.bounds.center();
                    annotations.push(VisualAnnotation::TargetElement {
                        id: action_id.clone(),
                        bounds: el.bounds,
                        label: rationale.clone(),
                    });
                    HostCommand::SemanticLongPress {
                        element_id: el.id.clone(),
                        resource_id: el.resource_id.clone(),
                        fallback_x: cx,
                        fallback_y: cy,
                        duration_ms: dur,
                    }
                } else if let (Some(px), Some(py)) = (x, y) {
                    let (cx, cy) = clamp_coordinates(*px, *py, &dims);
                    annotations.push(VisualAnnotation::TapPoint {
                        id: action_id.clone(),
                        x: cx,
                        y: cy,
                        label: rationale.clone(),
                    });
                    HostCommand::CoordinateLongPress {
                        x: cx,
                        y: cy,
                        duration_ms: dur,
                    }
                } else {
                    return Err(PhoneDexError::ElementNotFound {
                        query: element_id
                            .clone()
                            .or_else(|| label.clone())
                            .unwrap_or_else(|| "unspecified long press target".into()),
                    });
                }
            }

            ToolCall::UiSwipe {
                start_x,
                start_y,
                end_x,
                end_y,
                duration_ms,
                rationale,
                ..
            } => {
                let (sx, sy) = clamp_coordinates(*start_x, *start_y, &dims);
                let (ex, ey) = clamp_coordinates(*end_x, *end_y, &dims);
                annotations.push(VisualAnnotation::TapPoint {
                    id: action_id.clone(),
                    x: sx,
                    y: sy,
                    label: rationale.clone(),
                });
                HostCommand::Swipe {
                    start_x: sx,
                    start_y: sy,
                    end_x: ex,
                    end_y: ey,
                    duration_ms: duration_ms.unwrap_or(320).clamp(100, 2000),
                }
            }

            ToolCall::UiScroll {
                direction,
                distance_ratio,
                rationale,
                ..
            } => {
                let bounds = target.as_ref().map(|e| e.bounds);
                annotations.push(VisualAnnotation::ScrollIndicator {
                    id: action_id.clone(),
                    direction: *direction,
                    bounds,
                    label: rationale.clone(),
                });
                HostCommand::Scroll {
                    direction: *direction,
                    element_id: target.as_ref().map(|e| e.id.clone()),
                    resource_id: target.as_ref().and_then(|e| e.resource_id.clone()),
                    bounds,
                    distance_ratio: distance_ratio.unwrap_or(0.65).clamp(0.15, 0.95),
                }
            }

            ToolCall::UiTypeText {
                text,
                clear_existing,
                submit,
                rationale,
                ..
            } => {
                let Some(el) = target.as_ref() else {
                    return Err(PhoneDexError::ElementNotFound {
                        query: "verified editable text target".into(),
                    });
                };
                if !el.editable || !el.enabled {
                    return Err(PhoneDexError::ElementNotActionable {
                        element_id: el.id.clone(),
                        reason: "target is not an enabled editable text field".into(),
                    });
                }
                if el.password || crate::policy::is_sensitive_field(el) {
                    return Err(PhoneDexError::PolicyDenied {
                        rule_id: "FORBID_SENSITIVE_ENTRY".into(),
                        reason: "refusing to type into a password/OTP/sensitive credential field"
                            .into(),
                    });
                }
                annotations.push(VisualAnnotation::ActiveInput {
                    id: action_id.clone(),
                    bounds: el.bounds,
                    label: rationale.clone(),
                });
                HostCommand::TypeText {
                    element_id: Some(el.id.clone()),
                    resource_id: el.resource_id.clone(),
                    fallback_bounds: Some(el.bounds),
                    text: text.clone(),
                    clear_existing: *clear_existing,
                    submit: *submit,
                }
            }

            ToolCall::UiPressKey { key, .. } => HostCommand::PressKey { key: *key },
            ToolCall::DevicePressBack { .. } => HostCommand::PressBack,
            ToolCall::DevicePressHome { .. } => HostCommand::PressHome,
            ToolCall::AppsLaunch {
                app_name_or_package,
                ..
            } => HostCommand::LaunchApp {
                app_name_or_package: app_name_or_package.clone(),
            },
            ToolCall::AppsSwitch {
                app_name_or_package,
                ..
            } => HostCommand::SwitchApp {
                app_name_or_package: app_name_or_package.clone(),
            },
            ToolCall::ContactsSearch { query } => HostCommand::SearchContacts {
                query: query.clone(),
            },
            ToolCall::DeviceGetInfo => HostCommand::GetDeviceInfo,
            ToolCall::DeviceSetDnd { enabled, .. } => HostCommand::SetDnd { enabled: *enabled },

            ToolCall::ScreenGetChanges { .. }
            | ToolCall::ScreenGetElement { .. }
            | ToolCall::AgentRequestClarification { .. }
            | ToolCall::AgentCompleteTask { .. } => {
                return Err(PhoneDexError::InvalidToolCall {
                    tool: tool.name().into(),
                    reason: "Internal tool is handled directly by Rust core".into(),
                });
            }
        };

        Ok(PreparedAction {
            action_id,
            screen_version_at_prepare: current_version,
            command,
            annotations,
            target_element: target,
        })
    }
}

fn expected_screen_version(tool: &ToolCall) -> Option<u64> {
    match tool {
        ToolCall::UiTap {
            expected_screen_version,
            ..
        }
        | ToolCall::UiLongPress {
            expected_screen_version,
            ..
        }
        | ToolCall::UiSwipe {
            expected_screen_version,
            ..
        }
        | ToolCall::UiScroll {
            expected_screen_version,
            ..
        }
        | ToolCall::UiTypeText {
            expected_screen_version,
            ..
        } => *expected_screen_version,
        _ => None,
    }
}

/// Converts normalized (0.0..=1.0) OR raw pixel coordinates to clamped screen pixels.
pub fn clamp_coordinates(x: f32, y: f32, dims: &ScreenDimensions) -> (i32, i32) {
    let w = dims.width_px.max(1) as f32;
    let h = dims.height_px.max(1) as f32;
    let px = if (0.0..=1.0).contains(&x) && x <= 1.0 && dims.width_px > 10 {
        x * w
    } else {
        x
    };
    let py = if (0.0..=1.0).contains(&y) && y <= 1.0 && dims.height_px > 10 {
        y * h
    } else {
        y
    };
    (
        (px.round() as i32).clamp(1, dims.width_px as i32 - 1),
        (py.round() as i32).clamp(1, dims.height_px as i32 - 1),
    )
}

/// Ensures screen state hasn't drifted between preparation and dispatch.
pub fn verify_not_stale(
    prepared: &PreparedAction,
    current_state: Option<&ScreenState>,
) -> Result<()> {
    let current_ver = current_state.map(|s| s.screen_version).unwrap_or(0);
    if prepared.screen_version_at_prepare > 0
        && current_ver != prepared.screen_version_at_prepare
        && !matches!(
            prepared.command,
            HostCommand::LaunchApp { .. }
                | HostCommand::SwitchApp { .. }
                | HostCommand::PressBack
                | HostCommand::PressHome
                | HostCommand::ObserveScreen { .. }
                | HostCommand::GetDeviceInfo
                | HostCommand::SearchContacts { .. }
                | HostCommand::SetDnd { .. }
        )
    {
        return Err(PhoneDexError::StaleScreenState {
            expected: prepared.screen_version_at_prepare,
            current: current_ver,
        });
    }
    Ok(())
}
