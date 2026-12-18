package com.phonedex.agent.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class ScreenDimensionsDto(
    @SerialName("width_px") val widthPx: Int,
    @SerialName("height_px") val heightPx: Int,
    @SerialName("density_dpi") val densityDpi: Int,
    @SerialName("rotation_degrees") val rotationDegrees: Int
)

@Serializable
data class RectBoundsDto(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

@Serializable
data class AccessibilityNodeInputDto(
    @SerialName("node_key") val nodeKey: String,
    @SerialName("parent_key") val parentKey: String? = null,
    @SerialName("resource_id") val resourceId: String? = null,
    val text: String? = null,
    @SerialName("content_description") val contentDescription: String? = null,
    @SerialName("hint_text") val hintText: String? = null,
    @SerialName("class_name") val className: String,
    @SerialName("package_name") val packageName: String? = null,
    val bounds: RectBoundsDto,
    val clickable: Boolean,
    @SerialName("long_clickable") val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean? = null,
    val enabled: Boolean,
    val selected: Boolean,
    val focused: Boolean,
    val password: Boolean,
    @SerialName("visible_to_user") val visibleToUser: Boolean,
    val depth: Int
)

@Serializable
data class ScreenshotRefDto(
    val id: String,
    val width: Int,
    val height: Int,
    @SerialName("captured_at_ms") val capturedAtMs: Long,
    val format: String,
    @SerialName("byte_size") val byteSize: Int
)

@Serializable
data class RawScreenSnapshotDto(
    @SerialName("foreground_app") val foregroundApp: String,
    @SerialName("foreground_activity") val foregroundActivity: String? = null,
    @SerialName("window_title") val windowTitle: String? = null,
    @SerialName("screen_dimensions") val screenDimensions: ScreenDimensionsDto,
    @SerialName("keyboard_visible") val keyboardVisible: Boolean,
    val nodes: List<AccessibilityNodeInputDto>,
    @SerialName("screenshot_reference") val screenshotReference: ScreenshotRefDto? = null,
    @SerialName("timestamp_ms") val timestampMs: Long
)

@Serializable
data class CompactElementDto(
    val id: String,
    val role: String,
    val label: String,
    val bounds: List<Int>,
    val flags: String
)

@Serializable
data class ScreenContextSummaryDto(
    @SerialName("screen_version") val screenVersion: Long,
    @SerialName("foreground_app") val foregroundApp: String,
    @SerialName("foreground_activity") val foregroundActivity: String? = null,
    @SerialName("window_title") val windowTitle: String? = null,
    val dimensions: String,
    @SerialName("keyboard_visible") val keyboardVisible: Boolean,
    @SerialName("dialog_present") val dialogPresent: Boolean,
    @SerialName("is_loading") val isLoading: Boolean,
    @SerialName("sparse_accessibility_tree") val sparseAccessibilityTree: Boolean,
    @SerialName("recommend_screenshot") val recommendScreenshot: Boolean,
    @SerialName("focused_element_id") val focusedElementId: String? = null,
    val elements: List<CompactElementDto> = emptyList(),
    @SerialName("recent_diff_summary") val recentDiffSummary: String? = null
)

@Serializable
data class HostActionResultDto(
    @SerialName("action_id") val actionId: String,
    val dispatched: Boolean,
    @SerialName("method_used") val methodUsed: String,
    val error: String? = null,
    val payload: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class ConfirmationRequestDto(
    @SerialName("request_id") val requestId: String,
    @SerialName("action_name") val actionName: String,
    @SerialName("action_summary") val actionSummary: String,
    @SerialName("risk_level") val riskLevel: String,
    @SerialName("target_app") val targetApp: String? = null,
    val recipient: String? = null,
    @SerialName("message_preview") val messagePreview: String? = null,
    val details: String
)

@Serializable
data class PlanStepDto(
    val id: String,
    val description: String,
    val status: String,
    val attempts: Int = 0,
    val notes: String? = null
)

@Serializable
data class TaskPlanDto(
    @SerialName("task_id") val taskId: String,
    val goal: String,
    val steps: List<PlanStepDto> = emptyList(),
    @SerialName("active_step_index") val activeStepIndex: Int? = null,
    @SerialName("replan_count") val replanCount: Int = 0,
    @SerialName("consecutive_failures") val consecutiveFailures: Int = 0
)

@Serializable
data class VisualAnnotationDto(
    val kind: String,
    val id: String,
    val bounds: RectBoundsDto? = null,
    val x: Int? = null,
    val y: Int? = null,
    val direction: String? = null,
    val label: String = ""
)

@Serializable
data class AuditEntryDto(
    val id: String,
    val timestamp: String,
    @SerialName("session_id") val sessionId: String,
    val category: String,
    val title: String,
    val details: String,
    @SerialName("screen_version") val screenVersion: Long? = null,
    @SerialName("foreground_app") val foregroundApp: String? = null,
    @SerialName("policy_decision") val policyDecision: String? = null,
    val success: Boolean? = null
)

@Serializable
data class SecurityPolicyConfigDto(
    @SerialName("require_confirm_messages") val requireConfirmMessages: Boolean = true,
    @SerialName("require_confirm_deletes") val requireConfirmDeletes: Boolean = true,
    @SerialName("require_confirm_sharing") val requireConfirmSharing: Boolean = true,
    @SerialName("require_confirm_calls") val requireConfirmCalls: Boolean = true,
    @SerialName("allow_dnd_without_confirm") val allowDndWithoutConfirm: Boolean = true,
    @SerialName("enforce_immutable_safety_bans") val enforceImmutableSafetyBans: Boolean = true
)

@Serializable
data class ToolExecutionResponseDto(
    @SerialName("call_id") val callId: String,
    @SerialName("tool_name") val toolName: String,
    @SerialName("is_error") val isError: Boolean,
    val result: kotlinx.serialization.json.JsonElement
)
