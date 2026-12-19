use serde::{Deserialize, Serialize};
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};

/// Physical and logical screen dimensions reported by Android.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ScreenDimensions {
    pub width_px: u32,
    pub height_px: u32,
    pub density_dpi: u32,
    /// Rotation in degrees: 0, 90, 180, 270.
    pub rotation_degrees: u16,
}

impl Default for ScreenDimensions {
    fn default() -> Self {
        Self {
            width_px: 1080,
            height_px: 2340,
            density_dpi: 450,
            rotation_degrees: 0,
        }
    }
}

/// Screen-space bounding rectangle in pixels.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct RectBounds {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

impl RectBounds {
    pub fn new(left: i32, top: i32, right: i32, bottom: i32) -> Self {
        Self {
            left,
            top,
            right,
            bottom,
        }
    }

    pub fn width(&self) -> i32 {
        (self.right - self.left).max(0)
    }

    pub fn height(&self) -> i32 {
        (self.bottom - self.top).max(0)
    }

    pub fn is_valid(&self) -> bool {
        self.width() > 0 && self.height() > 0
    }

    pub fn center(&self) -> (i32, i32) {
        (self.left + self.width() / 2, self.top + self.height() / 2)
    }

    pub fn contains(&self, x: i32, y: i32) -> bool {
        x >= self.left && x <= self.right && y >= self.top && y <= self.bottom
    }

    pub fn intersects_screen(&self, dims: &ScreenDimensions) -> bool {
        self.is_valid()
            && self.right > 0
            && self.bottom > 0
            && self.left < dims.width_px as i32
            && self.top < dims.height_px as i32
    }
}

/// Semantic UI role derived from Android class names and accessibility flags.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ElementRole {
    Button,
    TextField,
    Text,
    Image,
    Icon,
    List,
    ListItem,
    Switch,
    Checkbox,
    Radio,
    Tab,
    Dialog,
    WebView,
    ScrollContainer,
    Toolbar,
    ProgressIndicator,
    Unknown,
}

impl ElementRole {
    pub fn infer(
        class_name: &str,
        clickable: bool,
        editable: bool,
        scrollable: bool,
        checkable: bool,
    ) -> Self {
        let lower = class_name.to_ascii_lowercase();
        if editable || lower.contains("edittext") || lower.contains("textfield") {
            return Self::TextField;
        }
        if lower.contains("progressbar") || lower.contains("progressindicator") {
            return Self::ProgressIndicator;
        }
        if lower.contains("switch") || lower.contains("toggle") {
            return Self::Switch;
        }
        if lower.contains("checkbox") {
            return Self::Checkbox;
        }
        if lower.contains("radiobutton") {
            return Self::Radio;
        }
        if lower.contains("webview") {
            return Self::WebView;
        }
        if lower.contains("recyclerview") || lower.contains("listview") {
            return Self::List;
        }
        if lower.contains("scrollview") {
            return Self::ScrollContainer;
        }
        if lower.contains("toolbar") || lower.contains("actionbar") {
            return Self::Toolbar;
        }
        if lower.contains("tab") {
            return Self::Tab;
        }
        if lower.contains("dialog") || lower.contains("alert") {
            return Self::Dialog;
        }
        if lower.contains("imagebutton") {
            return Self::Icon;
        }
        if lower.contains("button") || (clickable && !lower.contains("textview")) {
            return Self::Button;
        }
        if lower.contains("imageview") {
            return if clickable { Self::Icon } else { Self::Image };
        }
        if lower.contains("textview") {
            return if clickable { Self::Button } else { Self::Text };
        }
        if scrollable {
            return Self::ScrollContainer;
        }
        if checkable {
            return Self::Checkbox;
        }
        Self::Unknown
    }
}

/// Raw accessibility node emitted by Android AccessibilityService.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AccessibilityNodeInput {
    pub node_key: String,
    pub parent_key: Option<String>,
    pub resource_id: Option<String>,
    pub text: Option<String>,
    pub content_description: Option<String>,
    pub hint_text: Option<String>,
    pub class_name: String,
    pub package_name: Option<String>,
    pub bounds: RectBounds,
    pub clickable: bool,
    pub long_clickable: bool,
    pub editable: bool,
    pub scrollable: bool,
    pub checkable: bool,
    pub checked: Option<bool>,
    pub enabled: bool,
    pub selected: bool,
    pub focused: bool,
    pub password: bool,
    pub visible_to_user: bool,
    pub depth: u16,
}

/// Reference to an optional compressed screenshot captured via MediaProjection or Accessibility.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ScreenshotRef {
    pub id: String,
    pub width: u32,
    pub height: u32,
    pub captured_at_ms: i64,
    pub format: String,
    pub byte_size: usize,
}

/// Raw snapshot pushed from Android platform layer into Rust perception.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RawScreenSnapshot {
    pub foreground_app: String,
    pub foreground_activity: Option<String>,
    pub window_title: Option<String>,
    pub screen_dimensions: ScreenDimensions,
    pub keyboard_visible: bool,
    pub nodes: Vec<AccessibilityNodeInput>,
    pub screenshot_reference: Option<ScreenshotRef>,
    pub timestamp_ms: i64,
}

/// Normalized, stable UI element inside PhoneDex's unified ScreenState.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct UiElement {
    pub id: String,
    pub index: usize,
    pub resource_id: Option<String>,
    pub text: Option<String>,
    pub content_description: Option<String>,
    pub hint_text: Option<String>,
    pub class_name: String,
    pub role: ElementRole,
    pub bounds: RectBounds,
    pub clickable: bool,
    pub long_clickable: bool,
    pub editable: bool,
    pub scrollable: bool,
    pub enabled: bool,
    pub selected: bool,
    pub focused: bool,
    pub checked: Option<bool>,
    pub password: bool,
    pub visible_to_user: bool,
    pub depth: u16,
    pub parent_id: Option<String>,
    pub children_ids: Vec<String>,
}

impl UiElement {
    /// Human-readable primary label for prompting and matching.
    pub fn primary_label(&self) -> Option<&str> {
        self.text
            .as_deref()
            .filter(|s| !s.trim().is_empty())
            .or_else(|| {
                self.content_description
                    .as_deref()
                    .filter(|s| !s.trim().is_empty())
            })
            .or_else(|| self.hint_text.as_deref().filter(|s| !s.trim().is_empty()))
    }

    pub fn is_interactive(&self) -> bool {
        self.enabled
            && self.visible_to_user
            && (self.clickable || self.long_clickable || self.editable || self.scrollable)
    }

    pub fn semantic_fingerprint(&self) -> u64 {
        let mut h = DefaultHasher::new();
        self.id.hash(&mut h);
        self.text.hash(&mut h);
        self.content_description.hash(&mut h);
        self.role.hash(&mut h);
        self.bounds.left.hash(&mut h);
        self.bounds.top.hash(&mut h);
        self.bounds.right.hash(&mut h);
        self.bounds.bottom.hash(&mut h);
        self.enabled.hash(&mut h);
        self.selected.hash(&mut h);
        self.focused.hash(&mut h);
        self.checked.hash(&mut h);
        h.finish()
    }
}

/// Compact tree outline node for hierarchy context without raw ViewGroup bloat.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TreeNodeSummary {
    pub id: String,
    pub role: ElementRole,
    pub label: Option<String>,
    pub depth: u16,
    pub child_count: usize,
}

/// Unified screen representation owned by the Rust core.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ScreenState {
    pub foreground_app: String,
    pub foreground_activity: Option<String>,
    pub window_title: Option<String>,
    pub screen_dimensions: ScreenDimensions,
    pub visible_elements: Vec<UiElement>,
    pub accessibility_tree: Vec<TreeNodeSummary>,
    pub screenshot_reference: Option<ScreenshotRef>,
    pub focused_element: Option<String>,
    pub keyboard_visible: bool,
    pub dialog_present: bool,
    pub is_loading: bool,
    pub timestamp: i64,
    pub screen_version: u64,
    pub state_hash: u64,
}

impl ScreenState {
    pub fn find_by_id(&self, id: &str) -> Option<&UiElement> {
        self.visible_elements.iter().find(|e| e.id == id)
    }

    pub fn focused_ui_element(&self) -> Option<&UiElement> {
        self.focused_element
            .as_deref()
            .and_then(|id| self.find_by_id(id))
    }

    pub fn has_sparse_accessibility(&self) -> bool {
        let meaningful_count = self
            .visible_elements
            .iter()
            .filter(|e| e.primary_label().is_some() || e.is_interactive())
            .count();
        let has_webview_or_canvas = self
            .visible_elements
            .iter()
            .any(|e| matches!(e.role, ElementRole::WebView));
        meaningful_count < 3 || has_webview_or_canvas
    }
}

/// Categories of incremental screen change detected between two ScreenState versions.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ScreenChangeKind {
    AppTransition {
        from: String,
        to: String,
    },
    ActivityChanged {
        from: Option<String>,
        to: Option<String>,
    },
    DialogAppeared {
        title: Option<String>,
    },
    DialogDismissed,
    KeyboardToggled {
        visible: bool,
    },
    LoadingStateChanged {
        loading: bool,
    },
    HierarchyChanged,
    TextChanged,
    ScrollChanged,
    FocusChanged,
    SelectionChanged,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ElementChange {
    pub id: String,
    pub label_before: Option<String>,
    pub label_after: Option<String>,
    pub bounds_changed: bool,
    pub state_changed: bool,
}

/// Incremental diff between consecutive screen versions.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ScreenDiff {
    pub from_version: u64,
    pub to_version: u64,
    pub changes: Vec<ScreenChangeKind>,
    pub added_elements: Vec<UiElement>,
    pub removed_element_ids: Vec<String>,
    pub modified_elements: Vec<ElementChange>,
    pub is_meaningful: bool,
    pub summary: String,
}
