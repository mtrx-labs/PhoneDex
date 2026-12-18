use crate::screen_model::{
    AccessibilityNodeInput, ElementChange, ElementRole, RawScreenSnapshot, ScreenChangeKind,
    ScreenDiff, ScreenState, TreeNodeSummary, UiElement,
};
use serde::{Deserialize, Serialize};
use std::collections::hash_map::DefaultHasher;
use std::collections::{HashMap, VecDeque};
use std::hash::{Hash, Hasher};

const MAX_STATE_HISTORY: usize = 12;

/// Query used to locate a UI element semantically or structurally.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ElementQuery {
    pub element_id: Option<String>,
    pub resource_id: Option<String>,
    pub text: Option<String>,
    pub role: Option<ElementRole>,
    pub interactive_only: bool,
}

/// Token-budgeted summary of the current screen sent to Gemini Live.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ScreenContextSummary {
    pub screen_version: u64,
    pub foreground_app: String,
    pub foreground_activity: Option<String>,
    pub window_title: Option<String>,
    pub dimensions: String,
    pub keyboard_visible: bool,
    pub dialog_present: bool,
    pub is_loading: bool,
    pub sparse_accessibility_tree: bool,
    pub recommend_screenshot: bool,
    pub focused_element_id: Option<String>,
    pub elements: Vec<CompactElementView>,
    pub recent_diff_summary: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CompactElementView {
    pub id: String,
    pub role: ElementRole,
    pub label: String,
    pub bounds: [i32; 4],
    pub flags: String,
}

/// Result of ingesting a raw accessibility/screen snapshot.
#[derive(Debug, Clone)]
pub struct ScreenUpdateResult {
    pub state: ScreenState,
    pub diff: Option<ScreenDiff>,
    pub changed: bool,
}

/// Continuous screen perception pipeline with incremental diffing and context compression.
#[derive(Debug)]
pub struct PerceptionEngine {
    history: VecDeque<ScreenState>,
    last_diff: Option<ScreenDiff>,
    next_version: u64,
    observation_generation: u64,
}

impl Default for PerceptionEngine {
    fn default() -> Self {
        Self::new()
    }
}

impl PerceptionEngine {
    pub fn new() -> Self {
        Self {
            history: VecDeque::with_capacity(MAX_STATE_HISTORY),
            last_diff: None,
            next_version: 1,
            observation_generation: 0,
        }
    }

    /// Monotonic counter incremented on every accepted observation, even when the
    /// resulting screen state is identical to the previous one. Used to prove that a
    /// verification observation is newer than the pre-action state.
    pub fn observation_generation(&self) -> u64 {
        self.observation_generation
    }

    pub fn current_state(&self) -> Option<&ScreenState> {
        self.history.back()
    }

    pub fn last_diff(&self) -> Option<&ScreenDiff> {
        self.last_diff.as_ref()
    }

    pub fn state_by_version(&self, version: u64) -> Option<&ScreenState> {
        self.history.iter().find(|s| s.screen_version == version)
    }

    /// Ingests a raw snapshot, builds normalized `UiElement`s with stable IDs,
    /// computes `ScreenDiff` against the previous version, and avoids bumping
    /// screen_version if nothing meaningful changed (ignoring timestamp jitter).
    pub fn ingest_snapshot(&mut self, raw: RawScreenSnapshot) -> ScreenUpdateResult {
        self.observation_generation = self.observation_generation.wrapping_add(1);
        let mut elements = Vec::with_capacity(raw.nodes.len());
        let mut id_counts: HashMap<String, usize> = HashMap::new();
        let mut key_to_id: HashMap<String, String> = HashMap::with_capacity(raw.nodes.len());

        for node in &raw.nodes {
            if !node.visible_to_user || !node.bounds.intersects_screen(&raw.screen_dimensions) {
                continue;
            }
            let role = ElementRole::infer(
                &node.class_name,
                node.clickable,
                node.editable,
                node.scrollable,
                node.checkable,
            );
            let has_label = node
                .text
                .as_deref()
                .is_some_and(|s| !s.trim().is_empty())
                || node
                    .content_description
                    .as_deref()
                    .is_some_and(|s| !s.trim().is_empty())
                || node
                    .hint_text
                    .as_deref()
                    .is_some_and(|s| !s.trim().is_empty());

            let keep = has_label
                || node.clickable
                || node.long_clickable
                || node.editable
                || node.scrollable
                || node.focused
                || matches!(
                    role,
                    ElementRole::Dialog
                        | ElementRole::WebView
                        | ElementRole::ProgressIndicator
                        | ElementRole::TextField
                );
            if !keep {
                continue;
            }

            let base_id = derive_stable_id(node, role);
            let count = id_counts.entry(base_id.clone()).or_insert(0);
            let stable_id = if *count == 0 {
                base_id
            } else {
                format!("{base_id}#{}", *count)
            };
            *count += 1;
            key_to_id.insert(node.node_key.clone(), stable_id.clone());

            elements.push(UiElement {
                id: stable_id,
                index: elements.len(),
                resource_id: node.resource_id.clone(),
                text: node.text.clone(),
                content_description: node.content_description.clone(),
                hint_text: node.hint_text.clone(),
                class_name: node.class_name.clone(),
                role,
                bounds: node.bounds,
                clickable: node.clickable,
                long_clickable: node.long_clickable,
                editable: node.editable,
                scrollable: node.scrollable,
                enabled: node.enabled,
                selected: node.selected,
                focused: node.focused,
                checked: node.checked,
                password: node.password,
                visible_to_user: node.visible_to_user,
                depth: node.depth,
                parent_id: node
                    .parent_key
                    .as_ref()
                    .and_then(|pk| key_to_id.get(pk).cloned()),
                children_ids: Vec::new(),
            });
        }

        // Populate children_ids safely
        let mut child_map: HashMap<String, Vec<String>> = HashMap::new();
        for el in &elements {
            if let Some(pid) = &el.parent_id {
                child_map.entry(pid.clone()).or_default().push(el.id.clone());
            }
        }
        for el in &mut elements {
            if let Some(children) = child_map.remove(&el.id) {
                el.children_ids = children;
            }
        }

        let focused_element = elements
            .iter()
            .find(|e| e.focused)
            .map(|e| e.id.clone());

        let dialog_present = detect_dialog(&raw, &elements);
        let is_loading = detect_loading(&elements);

        let accessibility_tree: Vec<TreeNodeSummary> = elements
            .iter()
            .map(|e| TreeNodeSummary {
                id: e.id.clone(),
                role: e.role,
                label: e.primary_label().map(|s| truncate_str(s, 48)),
                depth: e.depth,
                child_count: e.children_ids.len(),
            })
            .collect();

        let state_hash = compute_state_hash(
            &raw.foreground_app,
            raw.foreground_activity.as_deref(),
            &raw.screen_dimensions,
            raw.keyboard_visible,
            dialog_present,
            is_loading,
            &elements,
        );

        // If identical to current state (and no new screenshot attached), skip version bump.
        if let Some(prev) = self.history.back() {
            if prev.state_hash == state_hash
                && raw.screenshot_reference == prev.screenshot_reference
            {
                return ScreenUpdateResult {
                    state: prev.clone(),
                    diff: None,
                    changed: false,
                };
            }
        }

        let version = self.next_version;
        self.next_version += 1;

        let new_state = ScreenState {
            foreground_app: raw.foreground_app,
            foreground_activity: raw.foreground_activity,
            window_title: raw.window_title,
            screen_dimensions: raw.screen_dimensions,
            visible_elements: elements,
            accessibility_tree,
            screenshot_reference: raw.screenshot_reference,
            focused_element,
            keyboard_visible: raw.keyboard_visible,
            dialog_present,
            is_loading,
            timestamp: raw.timestamp_ms,
            screen_version: version,
            state_hash,
        };

        let diff = self
            .history
            .back()
            .map(|prev| compute_diff(prev, &new_state));
        self.last_diff = diff.clone();

        if self.history.len() == MAX_STATE_HISTORY {
            self.history.pop_front();
        }
        self.history.push_back(new_state.clone());

        let meaningful = diff.as_ref().map(|d| d.is_meaningful).unwrap_or(true);

        ScreenUpdateResult {
            state: new_state,
            diff,
            changed: meaningful,
        }
    }

    /// Generates a compact, high-signal screen representation for Gemini context management.
    pub fn build_context_summary(&self, max_elements: usize) -> Option<ScreenContextSummary> {
        let state = self.current_state()?;

        // Prioritize focused, editable, clickable, dialog, and prominent text nodes.
        let mut prioritized: Vec<&UiElement> = state.visible_elements.iter().collect();
        prioritized.sort_by_key(|e| {
            let priority = if e.focused {
                0
            } else if e.editable {
                1
            } else if e.clickable || e.long_clickable {
                2
            } else if e.scrollable {
                3
            } else if e.primary_label().is_some() {
                4
            } else {
                5
            };
            (priority, e.index)
        });

        let elements = prioritized
            .into_iter()
            .take(max_elements)
            .map(|e| {
                let mut flags = String::new();
                if e.clickable {
                    flags.push('C');
                }
                if e.long_clickable {
                    flags.push('L');
                }
                if e.editable {
                    flags.push('E');
                }
                if e.scrollable {
                    flags.push('S');
                }
                if e.focused {
                    flags.push('F');
                }
                if e.selected {
                    flags.push('*');
                }
                if !e.enabled {
                    flags.push('!');
                }
                if e.password {
                    flags.push('P');
                }

                let raw_label = if e.password {
                    "[REDACTED_PASSWORD]".to_string()
                } else {
                    e.primary_label().unwrap_or("").to_string()
                };

                CompactElementView {
                    id: e.id.clone(),
                    role: e.role,
                    label: truncate_str(&raw_label, 80),
                    bounds: [
                        e.bounds.left,
                        e.bounds.top,
                        e.bounds.right,
                        e.bounds.bottom,
                    ],
                    flags,
                }
            })
            .collect();

        let sparse = state.has_sparse_accessibility();

        Some(ScreenContextSummary {
            screen_version: state.screen_version,
            foreground_app: state.foreground_app.clone(),
            foreground_activity: state.foreground_activity.clone(),
            window_title: state.window_title.clone(),
            dimensions: format!(
                "{}x{}@{}deg",
                state.screen_dimensions.width_px,
                state.screen_dimensions.height_px,
                state.screen_dimensions.rotation_degrees
            ),
            keyboard_visible: state.keyboard_visible,
            dialog_present: state.dialog_present,
            is_loading: state.is_loading,
            sparse_accessibility_tree: sparse,
            recommend_screenshot: sparse || state.screenshot_reference.is_none(),
            focused_element_id: state.focused_element.clone(),
            elements,
            recent_diff_summary: self.last_diff.as_ref().map(|d| d.summary.clone()),
        })
    }

    pub fn find_element<'a>(&'a self, query: &ElementQuery) -> Option<&'a UiElement> {
        let state = self.current_state()?;
        if let Some(id) = query.element_id.as_deref() {
            if let Some(el) = state.find_by_id(id) {
                return Some(el);
            }
        }
        if let Some(res_id) = query.resource_id.as_deref() {
            if let Some(el) = state
                .visible_elements
                .iter()
                .find(|e| e.resource_id.as_deref() == Some(res_id))
            {
                return Some(el);
            }
        }
        if let Some(text_q) = query.text.as_deref() {
            let needle = text_q.trim().to_ascii_lowercase();
            // Exact match first, then substring match, preferring interactive elements.
            let mut candidates: Vec<&UiElement> = state
                .visible_elements
                .iter()
                .filter(|e| {
                    if query.interactive_only && !e.is_interactive() {
                        return false;
                    }
                    if let Some(role) = query.role {
                        if e.role != role {
                            return false;
                        }
                    }
                    e.primary_label()
                        .map(|lbl| lbl.to_ascii_lowercase().contains(&needle))
                        .unwrap_or(false)
                })
                .collect();
            candidates.sort_by_key(|e| {
                let exact = e
                    .primary_label()
                    .map(|l| l.trim().eq_ignore_ascii_case(&needle))
                    .unwrap_or(false);
                (!exact, !e.is_interactive(), e.index)
            });
            if let Some(best) = candidates.first() {
                return Some(*best);
            }
        }
        None
    }
}

fn derive_stable_id(node: &AccessibilityNodeInput, role: ElementRole) -> String {
    if let Some(res) = node.resource_id.as_deref().filter(|s| !s.is_empty()) {
        let short_res = res.rsplit('/').next().unwrap_or(res);
        return format!("res:{short_res}");
    }
    if let Some(desc) = node
        .content_description
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && s.len() <= 32)
    {
        return format!("desc:{}", slugify(desc));
    }
    if let Some(txt) = node
        .text
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty() && s.len() <= 32)
    {
        return format!("txt:{}", slugify(txt));
    }
    let mut h = DefaultHasher::new();
    node.class_name.hash(&mut h);
    node.depth.hash(&mut h);
    (node.bounds.left / 16).hash(&mut h);
    (node.bounds.top / 16).hash(&mut h);
    format!("{:?}:{:06x}", role, h.finish() & 0xFFFFFF)
}

fn slugify(input: &str) -> String {
    input
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() {
                c.to_ascii_lowercase()
            } else {
                '_'
            }
        })
        .collect::<String>()
        .trim_matches('_')
        .to_string()
}

fn detect_dialog(raw: &RawScreenSnapshot, elements: &[UiElement]) -> bool {
    if raw.foreground_app.contains("permissioncontroller")
        || raw.foreground_app.contains("packageinstaller")
    {
        return true;
    }
    if let Some(title) = raw.window_title.as_deref() {
        let lower = title.to_ascii_lowercase();
        if lower.contains("dialog") || lower.contains("allow") || lower.contains("confirm") {
            return true;
        }
    }
    elements.iter().any(|e| {
        matches!(e.role, ElementRole::Dialog)
            || e.resource_id
                .as_deref()
                .is_some_and(|r| r.contains("alertTitle") || r.contains("permission_message"))
    })
}

fn detect_loading(elements: &[UiElement]) -> bool {
    elements.iter().any(|e| {
        matches!(e.role, ElementRole::ProgressIndicator)
            || e.primary_label()
                .is_some_and(|t| t.eq_ignore_ascii_case("loading") || t.contains("Loading..."))
    })
}

fn compute_state_hash(
    app: &str,
    activity: Option<&str>,
    dims: &crate::screen_model::ScreenDimensions,
    keyboard: bool,
    dialog: bool,
    loading: bool,
    elements: &[UiElement],
) -> u64 {
    let mut h = DefaultHasher::new();
    app.hash(&mut h);
    activity.hash(&mut h);
    dims.width_px.hash(&mut h);
    dims.height_px.hash(&mut h);
    dims.rotation_degrees.hash(&mut h);
    keyboard.hash(&mut h);
    dialog.hash(&mut h);
    loading.hash(&mut h);
    elements.len().hash(&mut h);
    for el in elements {
        el.semantic_fingerprint().hash(&mut h);
    }
    h.finish()
}

pub fn compute_diff(prev: &ScreenState, next: &ScreenState) -> ScreenDiff {
    let mut changes = Vec::new();

    if prev.foreground_app != next.foreground_app {
        changes.push(ScreenChangeKind::AppTransition {
            from: prev.foreground_app.clone(),
            to: next.foreground_app.clone(),
        });
    }
    if prev.foreground_activity != next.foreground_activity {
        changes.push(ScreenChangeKind::ActivityChanged {
            from: prev.foreground_activity.clone(),
            to: next.foreground_activity.clone(),
        });
    }
    if !prev.dialog_present && next.dialog_present {
        changes.push(ScreenChangeKind::DialogAppeared {
            title: next.window_title.clone(),
        });
    } else if prev.dialog_present && !next.dialog_present {
        changes.push(ScreenChangeKind::DialogDismissed);
    }
    if prev.keyboard_visible != next.keyboard_visible {
        changes.push(ScreenChangeKind::KeyboardToggled {
            visible: next.keyboard_visible,
        });
    }
    if prev.is_loading != next.is_loading {
        changes.push(ScreenChangeKind::LoadingStateChanged {
            loading: next.is_loading,
        });
    }
    if prev.focused_element != next.focused_element {
        changes.push(ScreenChangeKind::FocusChanged);
    }

    let prev_map: HashMap<&str, &UiElement> = prev
        .visible_elements
        .iter()
        .map(|e| (e.id.as_str(), e))
        .collect();
    let next_map: HashMap<&str, &UiElement> = next
        .visible_elements
        .iter()
        .map(|e| (e.id.as_str(), e))
        .collect();

    let mut added_elements = Vec::new();
    let mut removed_element_ids = Vec::new();
    let mut modified_elements = Vec::new();

    for el in &next.visible_elements {
        match prev_map.get(el.id.as_str()) {
            None => added_elements.push(el.clone()),
            Some(old) => {
                let label_before = old.primary_label().map(str::to_string);
                let label_after = el.primary_label().map(str::to_string);
                let bounds_changed = old.bounds != el.bounds;
                let state_changed = old.selected != el.selected
                    || old.checked != el.checked
                    || old.enabled != el.enabled;
                if label_before != label_after || bounds_changed || state_changed {
                    modified_elements.push(ElementChange {
                        id: el.id.clone(),
                        label_before,
                        label_after,
                        bounds_changed,
                        state_changed,
                    });
                }
            }
        }
    }

    for old in &prev.visible_elements {
        if !next_map.contains_key(old.id.as_str()) {
            removed_element_ids.push(old.id.clone());
        }
    }

    if !added_elements.is_empty() || !removed_element_ids.is_empty() {
        changes.push(ScreenChangeKind::HierarchyChanged);
    }
    if modified_elements
        .iter()
        .any(|m| m.label_before != m.label_after)
    {
        changes.push(ScreenChangeKind::TextChanged);
    }
    if !modified_elements.is_empty() && modified_elements.iter().all(|m| m.bounds_changed) {
        changes.push(ScreenChangeKind::ScrollChanged);
    }
    if modified_elements.iter().any(|m| m.state_changed) {
        changes.push(ScreenChangeKind::SelectionChanged);
    }

    let is_meaningful = !changes.is_empty();
    let summary = format!(
        "v{}->v{}: {} changes (+{} -{} ~{} elements) [app={}]",
        prev.screen_version,
        next.screen_version,
        changes.len(),
        added_elements.len(),
        removed_element_ids.len(),
        modified_elements.len(),
        next.foreground_app
    );

    ScreenDiff {
        from_version: prev.screen_version,
        to_version: next.screen_version,
        changes,
        added_elements,
        removed_element_ids,
        modified_elements,
        is_meaningful,
        summary,
    }
}

fn truncate_str(s: &str, max_chars: usize) -> String {
    let trimmed = s.trim();
    if trimmed.chars().count() <= max_chars {
        trimmed.to_string()
    } else {
        let mut out: String = trimmed.chars().take(max_chars.saturating_sub(1)).collect();
        out.push('…');
        out
    }
}
