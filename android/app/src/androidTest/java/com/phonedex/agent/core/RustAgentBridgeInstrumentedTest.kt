package com.phonedex.agent.core

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device integration tests for the Rust core loaded through the real JNI bridge
 * (`libphonedex_jni.so`) and its serde contracts with the Android DTOs.
 */
@RunWith(AndroidJUnit4::class)
class RustAgentBridgeInstrumentedTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private lateinit var bridge: RustAgentBridge

    @Before
    fun setUp() {
        bridge = RustAgentBridge(json)
        bridge.ensureInitialized()
    }

    @After
    fun tearDown() {
        bridge.destroy()
    }

    @Test
    fun geminiToolsJsonExposesAllCoreTools() {
        val raw = bridge.getGeminiToolsJson()
        val tools = json.parseToJsonElement(raw).jsonArray
        val names = tools.map { it.jsonObject["name"]!!.jsonPrimitive.content }

        val expected = listOf(
            "screen.observe",
            "screen.get_changes",
            "screen.get_element",
            "ui.tap",
            "ui.long_press",
            "ui.swipe",
            "ui.scroll",
            "ui.type_text",
            "ui.press_key",
            "device.press_back",
            "device.press_home",
            "apps.launch",
            "apps.switch",
            "contacts.search",
            "device.get_info",
            "device.set_dnd",
            "agent.request_clarification",
            "agent.complete_task"
        )
        for (tool in expected) {
            assertTrue("Missing Gemini tool declaration: $tool", names.contains(tool))
        }
        assertEquals(expected.size, names.size)
        tools.forEach { tool ->
            val obj = tool.jsonObject
            assertTrue(obj["description"]!!.jsonPrimitive.content.isNotBlank())
            assertNotNull("Tool missing parameters schema: ${obj["name"]}", obj["parameters"])
        }
    }

    @Test
    fun snapshotPerceptionDeduplicatesAndReportsDiffs() {
        val first = bridge.pushScreenSnapshot(snapshot(draft = "hello", timestampMs = 1_000L))
        assertNotNull(first)
        first!!
        assertEquals(1L, first.screenVersion)
        assertEquals("com.whatsapp", first.foregroundApp)
        assertEquals("Conversation", first.foregroundActivity)
        assertTrue(first.keyboardVisible)
        assertTrue(first.elements.any { it.label == "Send" })
        assertTrue(first.elements.any { it.label == "hello" })
        assertEquals("res:entry", first.focusedElementId)

        // Identical snapshot must not create a new screen version.
        val duplicate = bridge.pushScreenSnapshot(snapshot(draft = "hello", timestampMs = 2_000L))
        assertNotNull(duplicate)
        assertEquals(1L, duplicate!!.screenVersion)

        // Text change creates a new version with a human-readable diff summary.
        val changed = bridge.pushScreenSnapshot(snapshot(draft = "hello there", timestampMs = 3_000L))
        assertNotNull(changed)
        assertEquals(2L, changed!!.screenVersion)
        assertNotNull(changed.recentDiffSummary)
        assertTrue(changed.elements.any { it.label == "hello there" })
        assertFalse(changed.elements.any { it.label == "hello" })
    }

    @Test
    fun toolCallRoundTripReturnsStructuredResultWithoutBlockingCaller() = runBlocking {
        bridge.pushScreenSnapshot(snapshot(draft = "hello", timestampMs = 1_000L))

        val changes = withTimeout(15_000L) {
            bridge.executeToolCall(
                callId = "call-changes",
                toolName = "screen.get_changes",
                argsJson = """{"since_version":0}"""
            )
        }
        assertEquals("call-changes", changes.callId)
        assertEquals("screen.get_changes", changes.toolName)
        assertFalse(changes.isError)
        val result = changes.result.jsonObject
        assertEquals("0", result["since_version"]!!.jsonPrimitive.content)
        val currentScreen = result["current_screen"]!!.jsonObject
        assertEquals("1", currentScreen["screen_version"]!!.jsonPrimitive.content)
        assertEquals("com.whatsapp", currentScreen["foreground_app"]!!.jsonPrimitive.content)

        val element = withTimeout(15_000L) {
            bridge.executeToolCall(
                callId = "call-element",
                toolName = "screen_get_element", // snake_case alias must normalize
                argsJson = """{"query":"Send"}"""
            )
        }
        assertEquals("screen.get_element", element.toolName)
        assertFalse(element.isError)
        val elementResult = element.result.jsonObject
        assertEquals("true", elementResult["found"]!!.jsonPrimitive.content)
        val found = elementResult["element"]!!.jsonObject
        assertEquals("res:send", found["id"]!!.jsonPrimitive.content)
        assertEquals("Send", found["text"]!!.jsonPrimitive.content)
        assertEquals("android.widget.ImageButton", found["class_name"]!!.jsonPrimitive.content)
        assertEquals("true", found["clickable"]!!.jsonPrimitive.content)

        val unknown = withTimeout(15_000L) {
            bridge.executeToolCall("call-unknown", "totally.unknown", "{}")
        }
        assertTrue(unknown.isError)
        assertEquals("totally.unknown", unknown.toolName)
        val error = unknown.result.jsonObject["error"]!!.jsonPrimitive.content
        assertTrue(error, error.contains("Invalid tool arguments"))
        assertTrue(error, error.contains("totally.unknown"))
    }

    @Test
    fun clarificationEmitsAgentEventAndAuditEntry() = runBlocking {
        val eventDeferred = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(15_000L) {
                bridge.agentEvents.first { ev ->
                    ev["event_type"]?.jsonPrimitive?.content == "clarification_required"
                }
            }
        }

        val response = withTimeout(15_000L) {
            bridge.executeToolCall(
                callId = "call-clarify",
                toolName = "agent.request_clarification",
                argsJson = """{"question":"Which Rahul?","options":["Rahul Sharma","Rahul Verma"]}"""
            )
        }
        assertFalse(response.isError)
        assertEquals("awaiting_user_clarification", response.result.jsonObject["status"]!!.jsonPrimitive.content)
        assertEquals("Which Rahul?", response.result.jsonObject["question"]!!.jsonPrimitive.content)

        val event: JsonObject = eventDeferred.await()
        assertEquals("Which Rahul?", event["question"]!!.jsonPrimitive.content)
        val options = event["options"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("Rahul Sharma", "Rahul Verma"), options)

        val audits = bridge.getAuditLog()
        assertTrue(audits.any { it.title == "Clarification requested" && it.details == "Which Rahul?" })

        // Approval responses for unknown request IDs are reported as not handled.
        assertFalse(bridge.respondApproval("missing-request", true))
        assertFalse(bridge.respondApproval("missing-request", false))
    }

    @Test
    fun sessionLifecycleMethodsAreSafeAcrossStates() {
        bridge.setSessionState("wake_listening")
        bridge.setSessionState("listening")
        bridge.recordTranscript("user", "hey phone", false)
        bridge.recordTranscript("user", "hey phone", true)
        bridge.pause()
        bridge.resume()
        bridge.setSessionState("thinking")
        bridge.interrupt("user barge-in")
        bridge.setSessionState("paused")
        bridge.resume()
        bridge.setSessionState("idle")
        bridge.stop()

        val audits = bridge.getAuditLog()
        assertNotNull(audits)
        assertTrue(
            audits.any { it.category == "interruption" && it.details.contains("user barge-in") }
        )

        // Bridge remains usable after stop/interrupt and can be destroyed explicitly.
        bridge.destroy()
        assertTrue(bridge.getAuditLog().isEmpty())
    }

    private fun snapshot(draft: String, timestampMs: Long): RawScreenSnapshotDto {
        return RawScreenSnapshotDto(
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
                    nodeKey = "title",
                    resourceId = "com.whatsapp:id/conversation_contact_name",
                    text = "Rahul",
                    className = "android.widget.TextView",
                    packageName = "com.whatsapp",
                    bounds = RectBoundsDto(140, 80, 500, 160),
                    clickable = false,
                    longClickable = false,
                    editable = false,
                    scrollable = false,
                    checkable = false,
                    enabled = true,
                    selected = false,
                    focused = false,
                    password = false,
                    visibleToUser = true,
                    depth = 1
                ),
                AccessibilityNodeInputDto(
                    nodeKey = "input",
                    resourceId = "com.whatsapp:id/entry",
                    text = draft,
                    hintText = "Message",
                    className = "android.widget.EditText",
                    packageName = "com.whatsapp",
                    bounds = RectBoundsDto(120, 1800, 860, 1920),
                    clickable = true,
                    longClickable = true,
                    editable = true,
                    scrollable = false,
                    checkable = false,
                    enabled = true,
                    selected = false,
                    focused = true,
                    password = false,
                    visibleToUser = true,
                    depth = 1
                ),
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
                    depth = 1
                )
            ),
            screenshotReference = null,
            timestampMs = timestampMs
        )
    }
}
