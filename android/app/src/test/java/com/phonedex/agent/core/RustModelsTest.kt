package com.phonedex.agent.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RustModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val screenshot = ScreenshotRefDto(
        id = "shot-1",
        width = 1080,
        height = 2340,
        capturedAtMs = 1_700_000_000_000L,
        format = "image/jpeg",
        byteSize = 2048
    )

    private fun sampleSnapshot() = RawScreenSnapshotDto(
        foregroundApp = "com.whatsapp",
        foregroundActivity = "Conversation",
        windowTitle = "Rahul",
        screenDimensions = ScreenDimensionsDto(
            widthPx = 1080,
            heightPx = 2340,
            densityDpi = 450,
            rotationDegrees = 0
        ),
        keyboardVisible = true,
        nodes = listOf(
            AccessibilityNodeInputDto(
                nodeKey = "send",
                resourceId = "com.whatsapp:id/send",
                text = "Send",
                className = "android.widget.ImageButton",
                packageName = "com.whatsapp",
                bounds = RectBoundsDto(900, 1800, 1040, 1920),
                clickable = true,
                longClickable = false,
                editable = false,
                scrollable = false,
                checkable = false,
                enabled = true,
                selected = false,
                focused = false,
                password = false,
                visibleToUser = true,
                depth = 2
            )
        ),
        screenshotReference = screenshot,
        timestampMs = 1_700_000_000_123L
    )

    @Test
    fun `snapshot encodes Rust snake_case contract and round-trips`() {
        val encoded = json.encodeToString(sampleSnapshot())
        val raw = json.parseToJsonElement(encoded).jsonObject

        assertEquals("com.whatsapp", raw["foreground_app"]?.jsonPrimitive?.content)
        assertEquals("Conversation", raw["foreground_activity"]?.jsonPrimitive?.content)
        assertEquals(true, raw["keyboard_visible"]?.jsonPrimitive?.content?.toBoolean())
        val dims = raw["screen_dimensions"]?.jsonObject
        assertNotNull(dims)
        assertEquals("1080", dims!!["width_px"]?.jsonPrimitive?.content)
        val node = raw["nodes"]!!.jsonArray.single().jsonObject
        assertEquals("send", node["node_key"]!!.jsonPrimitive.content)
        assertEquals("com.whatsapp:id/send", node["resource_id"]!!.jsonPrimitive.content)
        assertEquals(true, node["visible_to_user"]!!.jsonPrimitive.content.toBoolean())

        val decoded = json.decodeFromString(RawScreenSnapshotDto.serializer(), encoded)
        assertEquals(sampleSnapshot(), decoded)
        assertEquals("shot-1", decoded.screenshotReference?.id)
        assertEquals(2048, decoded.screenshotReference?.byteSize)
    }

    @Test
    fun `snapshot decodes optional fields omitted by Android host`() {
        val minimal = """
            {
              "foreground_app": "com.android.launcher3",
              "screen_dimensions": {"width_px": 1080, "height_px": 2340, "density_dpi": 450, "rotation_degrees": 90},
              "keyboard_visible": false,
              "nodes": [],
              "timestamp_ms": 42
            }
        """.trimIndent()

        val decoded = json.decodeFromString(RawScreenSnapshotDto.serializer(), minimal)
        assertEquals("com.android.launcher3", decoded.foregroundApp)
        assertNull(decoded.foregroundActivity)
        assertNull(decoded.windowTitle)
        assertNull(decoded.screenshotReference)
        assertTrue(decoded.nodes.isEmpty())
        assertEquals(90, decoded.screenDimensions.rotationDegrees)
    }

    @Test
    fun `context summary decodes Rust output and tolerates extra fields`() {
        val raw = """
            {
              "screen_version": 7,
              "foreground_app": "com.whatsapp",
              "foreground_activity": "Conversation",
              "window_title": "Rahul",
              "dimensions": "1080x2340@450dpi",
              "keyboard_visible": true,
              "dialog_present": false,
              "is_loading": false,
              "sparse_accessibility_tree": false,
              "recommend_screenshot": false,
              "focused_element_id": "entry",
              "elements": [
                {"id": "el-1", "role": "button", "label": "Send", "bounds": [900, 1800, 1040, 1920], "flags": "clickable,enabled"}
              ],
              "recent_diff_summary": "draft changed",
              "future_field": {"nested": true}
            }
        """.trimIndent()

        val summary = json.decodeFromString(ScreenContextSummaryDto.serializer(), raw)
        assertEquals(7L, summary.screenVersion)
        assertEquals("com.whatsapp", summary.foregroundApp)
        assertTrue(summary.keyboardVisible)
        assertEquals("entry", summary.focusedElementId)
        assertEquals(1, summary.elements.size)
        assertEquals("Send", summary.elements.first().label)
        assertEquals(listOf(900, 1800, 1040, 1920), summary.elements.first().bounds)
        assertEquals("draft changed", summary.recentDiffSummary)
    }

    @Test
    fun `security policy defaults enable confirmations and immutable bans`() {
        val defaults = SecurityPolicyConfigDto()
        assertTrue(defaults.requireConfirmMessages)
        assertTrue(defaults.requireConfirmDeletes)
        assertTrue(defaults.requireConfirmSharing)
        assertTrue(defaults.requireConfirmCalls)
        assertTrue(defaults.allowDndWithoutConfirm)
        assertTrue(defaults.enforceImmutableSafetyBans)

        val decoded = json.decodeFromString(
            SecurityPolicyConfigDto.serializer(),
            """{"require_confirm_messages":false,"enforce_immutable_safety_bans":false}"""
        )
        assertFalse(decoded.requireConfirmMessages)
        assertTrue(decoded.requireConfirmSharing)
        assertFalse(decoded.enforceImmutableSafetyBans)
    }

    @Test
    fun `tool execution response decodes structured result and primitive result`() {
        val withObject = """
            {
              "call_id": "call-1",
              "tool_name": "screen.observe",
              "is_error": false,
              "result": {"current_screen": {"screen_version": 3}},
              "unexpected": "ignored"
            }
        """.trimIndent()
        val response = json.decodeFromString(ToolExecutionResponseDto.serializer(), withObject)
        assertEquals("call-1", response.callId)
        assertEquals("screen.observe", response.toolName)
        assertFalse(response.isError)
        val current = response.result.jsonObject["current_screen"]?.jsonObject
        assertEquals("3", current?.get("screen_version")?.jsonPrimitive?.content)

        val encodedPrimitive = json.encodeToString(
            ToolExecutionResponseDto(
                callId = "call-2",
                toolName = "device.get_info",
                isError = true,
                result = JsonPrimitive("forbidden")
            )
        )
        val decoded = json.decodeFromString(ToolExecutionResponseDto.serializer(), encodedPrimitive)
        assertTrue(decoded.isError)
        assertEquals(JsonPrimitive("forbidden"), decoded.result)
        assertEquals(JsonObject(emptyMap()), HostActionResultDto("a", true, "x").payload)
    }

    @Test
    fun `task plan and confirmation DTOs round-trip`() {
        val plan = TaskPlanDto(
            taskId = "task-1",
            goal = "Send Rahul the address",
            steps = listOf(
                PlanStepDto(id = "s1", description = "Open WhatsApp", status = "completed", attempts = 1),
                PlanStepDto(id = "s2", description = "Type message", status = "active", attempts = 0, notes = "queued")
            ),
            activeStepIndex = 1,
            replanCount = 0,
            consecutiveFailures = 0
        )
        val planRoundTrip = json.decodeFromString(TaskPlanDto.serializer(), json.encodeToString(plan))
        assertEquals(plan, planRoundTrip)

        val confirmation = ConfirmationRequestDto(
            requestId = "req-1",
            actionName = "send_message",
            actionSummary = "Send WhatsApp message to Rahul",
            riskLevel = "high",
            targetApp = "com.whatsapp",
            recipient = "Rahul",
            messagePreview = "I'll be there at 6",
            details = "Confirm before sending"
        )
        val confirmRoundTrip = json.decodeFromString(
            ConfirmationRequestDto.serializer(),
            json.encodeToString(confirmation)
        )
        assertEquals(confirmation, confirmRoundTrip)
    }
}
