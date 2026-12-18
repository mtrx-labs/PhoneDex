use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ScrollDirection {
    Up,
    Down,
    Left,
    Right,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DeviceKey {
    Enter,
    Search,
    Backspace,
    Tab,
    Escape,
    VolumeUp,
    VolumeDown,
}

/// Typed tool invocation parsed from Gemini Live function calls.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "tool", content = "args")]
pub enum ToolCall {
    #[serde(rename = "screen.observe")]
    ScreenObserve {
        #[serde(default)]
        include_screenshot: bool,
        #[serde(default)]
        reason: String,
    },
    #[serde(rename = "screen.get_changes")]
    ScreenGetChanges {
        since_version: Option<u64>,
    },
    #[serde(rename = "screen.get_element")]
    ScreenGetElement {
        element_id: Option<String>,
        query: Option<String>,
    },
    #[serde(rename = "ui.tap")]
    UiTap {
        element_id: Option<String>,
        label: Option<String>,
        x: Option<f32>,
        y: Option<f32>,
        expected_screen_version: Option<u64>,
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "ui.long_press")]
    UiLongPress {
        element_id: Option<String>,
        label: Option<String>,
        x: Option<f32>,
        y: Option<f32>,
        duration_ms: Option<u64>,
        expected_screen_version: Option<u64>,
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "ui.swipe")]
    UiSwipe {
        start_x: f32,
        start_y: f32,
        end_x: f32,
        end_y: f32,
        duration_ms: Option<u64>,
        expected_screen_version: Option<u64>,
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "ui.scroll")]
    UiScroll {
        direction: ScrollDirection,
        element_id: Option<String>,
        distance_ratio: Option<f32>,
        expected_screen_version: Option<u64>,
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "ui.type_text")]
    UiTypeText {
        text: String,
        element_id: Option<String>,
        #[serde(default)]
        clear_existing: bool,
        #[serde(default)]
        submit: bool,
        expected_screen_version: Option<u64>,
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "ui.press_key")]
    UiPressKey {
        key: DeviceKey,
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "device.press_back")]
    DevicePressBack {
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "device.press_home")]
    DevicePressHome {
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "apps.launch")]
    AppsLaunch {
        app_name_or_package: String,
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "apps.switch")]
    AppsSwitch {
        app_name_or_package: String,
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "contacts.search")]
    ContactsSearch {
        query: String,
    },
    #[serde(rename = "device.get_info")]
    DeviceGetInfo,
    #[serde(rename = "device.set_dnd")]
    DeviceSetDnd {
        enabled: bool,
        #[serde(default)]
        rationale: String,
    },
    #[serde(rename = "agent.request_clarification")]
    AgentRequestClarification {
        question: String,
        #[serde(default)]
        options: Vec<String>,
    },
    #[serde(rename = "agent.complete_task")]
    AgentCompleteTask {
        summary: String,
        spoken_response: String,
    },
}

impl ToolCall {
    pub fn name(&self) -> &'static str {
        match self {
            Self::ScreenObserve { .. } => "screen.observe",
            Self::ScreenGetChanges { .. } => "screen.get_changes",
            Self::ScreenGetElement { .. } => "screen.get_element",
            Self::UiTap { .. } => "ui.tap",
            Self::UiLongPress { .. } => "ui.long_press",
            Self::UiSwipe { .. } => "ui.swipe",
            Self::UiScroll { .. } => "ui.scroll",
            Self::UiTypeText { .. } => "ui.type_text",
            Self::UiPressKey { .. } => "ui.press_key",
            Self::DevicePressBack { .. } => "device.press_back",
            Self::DevicePressHome { .. } => "device.press_home",
            Self::AppsLaunch { .. } => "apps.launch",
            Self::AppsSwitch { .. } => "apps.switch",
            Self::ContactsSearch { .. } => "contacts.search",
            Self::DeviceGetInfo => "device.get_info",
            Self::DeviceSetDnd { .. } => "device.set_dnd",
            Self::AgentRequestClarification { .. } => "agent.request_clarification",
            Self::AgentCompleteTask { .. } => "agent.complete_task",
        }
    }

    pub fn is_mutating_ui(&self) -> bool {
        matches!(
            self,
            Self::UiTap { .. }
                | Self::UiLongPress { .. }
                | Self::UiSwipe { .. }
                | Self::UiScroll { .. }
                | Self::UiTypeText { .. }
                | Self::UiPressKey { .. }
                | Self::DevicePressBack { .. }
                | Self::DevicePressHome { .. }
                | Self::AppsLaunch { .. }
                | Self::AppsSwitch { .. }
                | Self::DeviceSetDnd { .. }
        )
    }

    /// Parses a Gemini function call `(name, arguments_json)` into a strongly typed `ToolCall`.
    /// Supports both dotted names (`ui.tap`) and underscore names (`ui_tap`).
    pub fn from_gemini_call(name: &str, args: Value) -> Result<Self, serde_json::Error> {
        let normalized = normalize_tool_name(name);
        let wrapper = json!({
            "tool": normalized,
            "args": if args.is_null() { json!({}) } else { args },
        });
        serde_json::from_value(wrapper)
    }
}

pub fn normalize_tool_name(name: &str) -> String {
    match name {
        "screen_observe" => "screen.observe".into(),
        "screen_get_changes" => "screen.get_changes".into(),
        "screen_get_element" => "screen.get_element".into(),
        "ui_tap" => "ui.tap".into(),
        "ui_long_press" => "ui.long_press".into(),
        "ui_swipe" => "ui.swipe".into(),
        "ui_scroll" => "ui.scroll".into(),
        "ui_type_text" => "ui.type_text".into(),
        "ui_press_key" => "ui.press_key".into(),
        "device_press_back" => "device.press_back".into(),
        "device_press_home" => "device.press_home".into(),
        "apps_launch" => "apps.launch".into(),
        "apps_switch" => "apps.switch".into(),
        "contacts_search" => "contacts.search".into(),
        "device_get_info" => "device.get_info".into(),
        "device_set_dnd" => "device.set_dnd".into(),
        "agent_request_clarification" => "agent.request_clarification".into(),
        "agent_complete_task" => "agent.complete_task".into(),
        other => other.to_string(),
    }
}

/// Returns Gemini `functionDeclarations` JSON array for `BidiGenerateContent` / `Live Interactions`.
pub fn gemini_function_declarations() -> Vec<Value> {
    vec![
        json!({
            "name": "screen.observe",
            "description": "Observe the current Android screen state, active app, visible interactive elements, and optionally capture a compressed visual screenshot when accessibility nodes are sparse or custom-rendered.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "include_screenshot": { "type": "BOOLEAN", "description": "Set true when accessibility labels are incomplete or visual layout inspection is needed." },
                    "reason": { "type": "STRING" }
                }
            }
        }),
        json!({
            "name": "screen.get_changes",
            "description": "Get incremental UI changes since a previous screen_version.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "since_version": { "type": "INTEGER" }
                }
            }
        }),
        json!({
            "name": "screen.get_element",
            "description": "Find detailed properties and bounds for an element by id or text query.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "element_id": { "type": "STRING" },
                    "query": { "type": "STRING" }
                }
            }
        }),
        json!({
            "name": "ui.tap",
            "description": "Tap a UI element semantically by element_id or label, or fall back to coordinates (x, y) only when semantic nodes are unavailable.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "element_id": { "type": "STRING" },
                    "label": { "type": "STRING" },
                    "x": { "type": "NUMBER" },
                    "y": { "type": "NUMBER" },
                    "expected_screen_version": { "type": "INTEGER" },
                    "rationale": { "type": "STRING" }
                },
                "required": ["expected_screen_version", "rationale"]
            }
        }),
        json!({
            "name": "ui.long_press",
            "description": "Long press an element or coordinate.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "element_id": { "type": "STRING" },
                    "label": { "type": "STRING" },
                    "x": { "type": "NUMBER" },
                    "y": { "type": "NUMBER" },
                    "duration_ms": { "type": "INTEGER" },
                    "expected_screen_version": { "type": "INTEGER" },
                    "rationale": { "type": "STRING" }
                },
                "required": ["expected_screen_version", "rationale"]
            }
        }),
        json!({
            "name": "ui.swipe",
            "description": "Perform a swipe gesture in screen pixel coordinates.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "start_x": { "type": "NUMBER" },
                    "start_y": { "type": "NUMBER" },
                    "end_x": { "type": "NUMBER" },
                    "end_y": { "type": "NUMBER" },
                    "duration_ms": { "type": "INTEGER" },
                    "expected_screen_version": { "type": "INTEGER" },
                    "rationale": { "type": "STRING" }
                },
                "required": ["start_x", "start_y", "end_x", "end_y", "expected_screen_version", "rationale"]
            }
        }),
        json!({
            "name": "ui.scroll",
            "description": "Scroll a scrollable container or the screen in a direction (up, down, left, right).",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "direction": { "type": "STRING", "enum": ["up", "down", "left", "right"] },
                    "element_id": { "type": "STRING" },
                    "distance_ratio": { "type": "NUMBER" },
                    "expected_screen_version": { "type": "INTEGER" },
                    "rationale": { "type": "STRING" }
                },
                "required": ["direction", "expected_screen_version", "rationale"]
            }
        }),
        json!({
            "name": "ui.type_text",
            "description": "Enter text into a focused or targeted text field.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "text": { "type": "STRING" },
                    "element_id": { "type": "STRING" },
                    "clear_existing": { "type": "BOOLEAN" },
                    "submit": { "type": "BOOLEAN" },
                    "expected_screen_version": { "type": "INTEGER" },
                    "rationale": { "type": "STRING" }
                },
                "required": ["text", "expected_screen_version", "rationale"]
            }
        }),
        json!({
            "name": "ui.press_key",
            "description": "Send a soft/hardware key action (enter, search, backspace, tab, escape, volume_up, volume_down).",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "key": { "type": "STRING", "enum": ["enter", "search", "backspace", "tab", "escape", "volume_up", "volume_down"] },
                    "rationale": { "type": "STRING" }
                },
                "required": ["key", "rationale"]
            }
        }),
        json!({
            "name": "device.press_back",
            "description": "Navigate back using Android global Back action.",
            "parameters": {
                "type": "OBJECT",
                "properties": { "rationale": { "type": "STRING" } },
                "required": ["rationale"]
            }
        }),
        json!({
            "name": "device.press_home",
            "description": "Return to Android home screen.",
            "parameters": {
                "type": "OBJECT",
                "properties": { "rationale": { "type": "STRING" } },
                "required": ["rationale"]
            }
        }),
        json!({
            "name": "apps.launch",
            "description": "Launch an installed Android application by human-readable name or package name.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "app_name_or_package": { "type": "STRING" },
                    "rationale": { "type": "STRING" }
                },
                "required": ["app_name_or_package", "rationale"]
            }
        }),
        json!({
            "name": "apps.switch",
            "description": "Switch to a running or installed Android application.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "app_name_or_package": { "type": "STRING" },
                    "rationale": { "type": "STRING" }
                },
                "required": ["app_name_or_package", "rationale"]
            }
        }),
        json!({
            "name": "contacts.search",
            "description": "Search the user's Android contacts when permission is granted.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "query": { "type": "STRING" }
                },
                "required": ["query"]
            }
        }),
        json!({
            "name": "device.get_info",
            "description": "Get device capabilities, permissions status, DND status, screen metrics, and foreground app.",
            "parameters": {
                "type": "OBJECT",
                "properties": {}
            }
        }),
        json!({
            "name": "device.set_dnd",
            "description": "Enable or disable Do Not Disturb mode when Notification Policy Access is granted.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "enabled": { "type": "BOOLEAN" },
                    "rationale": { "type": "STRING" }
                },
                "required": ["enabled", "rationale"]
            }
        }),
        json!({
            "name": "agent.request_clarification",
            "description": "Ask the user to clarify an ambiguity (for example, multiple matching contacts) before continuing.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "question": { "type": "STRING" },
                    "options": { "type": "ARRAY", "items": { "type": "STRING" } }
                },
                "required": ["question"]
            }
        }),
        json!({
            "name": "agent.complete_task",
            "description": "Mark the current user task as completed and provide a concise spoken summary.",
            "parameters": {
                "type": "OBJECT",
                "properties": {
                    "summary": { "type": "STRING" },
                    "spoken_response": { "type": "STRING" }
                },
                "required": ["summary", "spoken_response"]
            }
        }),
    ]
}
