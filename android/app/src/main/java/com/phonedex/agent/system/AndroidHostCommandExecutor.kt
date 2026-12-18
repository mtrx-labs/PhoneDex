package com.phonedex.agent.system

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import com.phonedex.agent.accessibility.PhoneDexAccessibilityService
import com.phonedex.agent.core.HostActionResultDto
import com.phonedex.agent.core.PermissionManager
import com.phonedex.agent.core.RectBoundsDto
import com.phonedex.agent.core.RustAgentBridge
import com.phonedex.agent.di.IoDispatcher
import com.phonedex.agent.gemini.GeminiLiveClient
import com.phonedex.agent.projection.ScreenCaptureService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Executes Rust-validated HostCommands on Android OS APIs.
 * Never allows Gemini to bypass Rust policy or staleness checks.
 */
@Singleton
class AndroidHostCommandExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val permissionManager: PermissionManager,
    private val rustBridge: RustAgentBridge,
    private val geminiClient: GeminiLiveClient,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    suspend fun execute(actionId: String, command: JsonObject): HostActionResultDto {
        val type = command["type"]?.jsonPrimitive?.content ?: return HostActionResultDto(
            actionId = actionId,
            dispatched = false,
            methodUsed = "unknown",
            error = "Missing command type"
        )

        return when (type) {
            "observe_screen" -> executeObserveScreen(
                actionId,
                includeScreenshot = command["include_screenshot"]?.jsonPrimitive?.boolean ?: false
            )
            "semantic_tap" -> {
                val svc = PhoneDexAccessibilityService.instance
                    ?: return noAccessibilityResult(actionId)
                val bounds = parseBounds(command["bounds"]?.jsonObject)
                svc.actionExecutor.tap(
                    actionId = actionId,
                    resourceId = command["resource_id"]?.jsonPrimitive?.content,
                    bounds = bounds,
                    fallbackX = command["fallback_x"]?.jsonPrimitive?.int ?: 0,
                    fallbackY = command["fallback_y"]?.jsonPrimitive?.int ?: 0
                )
            }
            "coordinate_tap" -> {
                val svc = PhoneDexAccessibilityService.instance
                    ?: return noAccessibilityResult(actionId)
                svc.actionExecutor.coordinateTap(
                    actionId = actionId,
                    x = command["x"]?.jsonPrimitive?.int ?: 0,
                    y = command["y"]?.jsonPrimitive?.int ?: 0
                )
            }
            "semantic_long_press" -> {
                val svc = PhoneDexAccessibilityService.instance
                    ?: return noAccessibilityResult(actionId)
                svc.actionExecutor.longPress(
                    actionId = actionId,
                    resourceId = command["resource_id"]?.jsonPrimitive?.content,
                    bounds = null,
                    fallbackX = command["fallback_x"]?.jsonPrimitive?.int ?: 0,
                    fallbackY = command["fallback_y"]?.jsonPrimitive?.int ?: 0,
                    durationMs = command["duration_ms"]?.jsonPrimitive?.long ?: 650L
                )
            }
            "coordinate_long_press" -> {
                val svc = PhoneDexAccessibilityService.instance
                    ?: return noAccessibilityResult(actionId)
                svc.actionExecutor.coordinateLongPress(
                    actionId = actionId,
                    x = command["x"]?.jsonPrimitive?.int ?: 0,
                    y = command["y"]?.jsonPrimitive?.int ?: 0,
                    durationMs = command["duration_ms"]?.jsonPrimitive?.long ?: 650L
                )
            }
            "swipe" -> {
                val svc = PhoneDexAccessibilityService.instance
                    ?: return noAccessibilityResult(actionId)
                svc.actionExecutor.swipe(
                    actionId = actionId,
                    startX = command["start_x"]?.jsonPrimitive?.int ?: 0,
                    startY = command["start_y"]?.jsonPrimitive?.int ?: 0,
                    endX = command["end_x"]?.jsonPrimitive?.int ?: 0,
                    endY = command["end_y"]?.jsonPrimitive?.int ?: 0,
                    durationMs = command["duration_ms"]?.jsonPrimitive?.long ?: 320L
                )
            }
            "scroll" -> {
                val svc = PhoneDexAccessibilityService.instance
                    ?: return noAccessibilityResult(actionId)
                val dims = svc.readScreenDimensions()
                svc.actionExecutor.scroll(
                    actionId = actionId,
                    direction = command["direction"]?.jsonPrimitive?.content ?: "down",
                    resourceId = command["resource_id"]?.jsonPrimitive?.content,
                    bounds = parseBounds(command["bounds"]?.jsonObject),
                    distanceRatio = command["distance_ratio"]?.jsonPrimitive?.float ?: 0.65f,
                    screenWidth = dims.widthPx,
                    screenHeight = dims.heightPx
                )
            }
            "type_text" -> {
                val svc = PhoneDexAccessibilityService.instance
                    ?: return noAccessibilityResult(actionId)
                svc.actionExecutor.typeText(
                    actionId = actionId,
                    resourceId = command["resource_id"]?.jsonPrimitive?.content,
                    bounds = parseBounds(command["fallback_bounds"]?.jsonObject),
                    text = command["text"]?.jsonPrimitive?.content ?: "",
                    clearExisting = command["clear_existing"]?.jsonPrimitive?.boolean ?: false,
                    submit = command["submit"]?.jsonPrimitive?.boolean ?: false
                )
            }
            "press_key" -> executeKey(actionId, command["key"]?.jsonPrimitive?.content ?: "enter")
            "press_back" -> executeGlobalAction(
                actionId,
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
                "global_action_back"
            )
            "press_home" -> executeGlobalAction(
                actionId,
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME,
                "global_action_home"
            )
            "launch_app", "switch_app" -> launchOrSwitchApp(
                actionId,
                command["app_name_or_package"]?.jsonPrimitive?.content ?: ""
            )
            "search_contacts" -> searchContacts(
                actionId,
                command["query"]?.jsonPrimitive?.content ?: ""
            )
            "get_device_info" -> getDeviceInfo(actionId)
            "set_dnd" -> setDnd(
                actionId,
                command["enabled"]?.jsonPrimitive?.boolean ?: true
            )
            else -> HostActionResultDto(actionId, false, type, "Unsupported host command: $type")
        }
    }

    private suspend fun executeObserveScreen(
        actionId: String,
        includeScreenshot: Boolean
    ): HostActionResultDto {
        val svc = PhoneDexAccessibilityService.instance ?: return noAccessibilityResult(actionId)
        val snap = svc.captureSnapshotNow()
        val summary = rustBridge.pushScreenSnapshot(snap)

        var screenshotSent = false
        var screenshotSize = 0
        if (includeScreenshot || summary?.recommendScreenshot == true) {
            val frame = ScreenCaptureService.latestFrame.get()?.jpegBytes
                ?: svc.captureCompressedScreenshot()
            if (frame != null && frame.isNotEmpty()) {
                geminiClient.sendVideoFrameJpeg(frame)
                screenshotSent = true
                screenshotSize = frame.size
            }
        }

        return HostActionResultDto(
            actionId = actionId,
            dispatched = true,
            methodUsed = if (screenshotSent) "accessibility_and_visual_frame" else "accessibility_tree",
            payload = JsonObject(
                mapOf(
                    "foreground_app" to JsonPrimitive(snap.foregroundApp),
                    "screen_version" to JsonPrimitive(summary?.screenVersion ?: 0L),
                    "screenshot_sent" to JsonPrimitive(screenshotSent),
                    "screenshot_bytes" to JsonPrimitive(screenshotSize)
                )
            )
        )
    }

    private suspend fun executeKey(actionId: String, key: String): HostActionResultDto {
        val svc = PhoneDexAccessibilityService.instance ?: return noAccessibilityResult(actionId)
        if (key == "escape") {
            return executeGlobalAction(
                actionId,
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK,
                "global_action_back"
            )
        }
        val focused = svc.rootInActiveWindow?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
        if (key == "enter" || key == "search") {
            if (focused != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val ok = focused.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                return HostActionResultDto(actionId, ok, "accessibility_ime_enter")
            }
        }
        return HostActionResultDto(actionId, false, "press_key", "Key '$key' requires active input focus or IME action")
    }

    private fun executeGlobalAction(actionId: String, globalAction: Int, method: String): HostActionResultDto {
        val svc = PhoneDexAccessibilityService.instance ?: return noAccessibilityResult(actionId)
        val ok = svc.performGlobalAction(globalAction)
        return HostActionResultDto(
            actionId = actionId,
            dispatched = ok,
            methodUsed = method,
            error = if (ok) null else "performGlobalAction failed"
        )
    }

    private suspend fun launchOrSwitchApp(actionId: String, query: String): HostActionResultDto =
        withContext(ioDispatcher) {
            val pm = context.packageManager
            val trimmed = query.trim()

            // 1. Direct package name check
            var targetPackage: String? = pm.getLaunchIntentForPackage(trimmed)?.component?.packageName

            // 2. Fuzzy match installed launcher apps by display label or package suffix
            if (targetPackage == null) {
                val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(launcherIntent, 0)
                }
                val needle = trimmed.lowercase()
                val matched = resolveInfos.firstOrNull { info ->
                    val label = info.loadLabel(pm).toString().lowercase()
                    label == needle
                } ?: resolveInfos.firstOrNull { info ->
                    val label = info.loadLabel(pm).toString().lowercase()
                    val pkg = info.activityInfo.packageName.lowercase()
                    label.contains(needle) || pkg.contains(needle)
                }
                targetPackage = matched?.activityInfo?.packageName
            }

            if (targetPackage == null) {
                return@withContext HostActionResultDto(
                    actionId = actionId,
                    dispatched = false,
                    methodUsed = "package_manager_launch",
                    error = "Application '$query' not found on device"
                )
            }

            val launchIntent = pm.getLaunchIntentForPackage(targetPackage)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            } ?: return@withContext HostActionResultDto(
                actionId = actionId,
                dispatched = false,
                methodUsed = "package_manager_launch",
                error = "No launchable intent for $targetPackage"
            )

            context.startActivity(launchIntent)
            HostActionResultDto(
                actionId = actionId,
                dispatched = true,
                methodUsed = "package_manager_launch",
                payload = JsonObject(mapOf("package_name" to JsonPrimitive(targetPackage)))
            )
        }

    private suspend fun searchContacts(actionId: String, query: String): HostActionResultDto =
        withContext(ioDispatcher) {
            val caps = permissionManager.snapshot()
            if (!caps.contactsGranted) {
                return@withContext HostActionResultDto(
                    actionId = actionId,
                    dispatched = false,
                    methodUsed = "contacts_provider",
                    error = "READ_CONTACTS permission is not granted"
                )
            }

            val matches = mutableListOf<JsonObject>()
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("%${query.trim()}%")

            context.contentResolver.query(uri, projection, selection, args, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val seen = HashSet<String>()
                while (cursor.moveToNext() && matches.size < 10) {
                    val name = cursor.getString(nameIdx) ?: continue
                    val number = cursor.getString(numIdx) ?: ""
                    if (seen.add("$name|$number")) {
                        matches.add(
                            JsonObject(
                                mapOf(
                                    "name" to JsonPrimitive(name),
                                    "phone" to JsonPrimitive(number)
                                )
                            )
                        )
                    }
                }
            }

            HostActionResultDto(
                actionId = actionId,
                dispatched = true,
                methodUsed = "contacts_provider",
                payload = JsonObject(
                    mapOf(
                        "query" to JsonPrimitive(query),
                        "count" to JsonPrimitive(matches.size),
                        "matches" to JsonArray(matches)
                    )
                )
            )
        }

    private fun getDeviceInfo(actionId: String): HostActionResultDto {
        val caps = permissionManager.snapshot()
        val nm = context.getSystemService(NotificationManager::class.java)
        val dndActive = nm?.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val svc = PhoneDexAccessibilityService.instance
        val dims = svc?.readScreenDimensions()
        return HostActionResultDto(
            actionId = actionId,
            dispatched = true,
            methodUsed = "android_system_info",
            payload = JsonObject(
                mapOf(
                    "manufacturer" to JsonPrimitive(Build.MANUFACTURER),
                    "model" to JsonPrimitive(Build.MODEL),
                    "sdk_int" to JsonPrimitive(Build.VERSION.SDK_INT),
                    "accessibility_enabled" to JsonPrimitive(caps.accessibilityEnabled),
                    "overlay_granted" to JsonPrimitive(caps.overlayGranted),
                    "dnd_policy_granted" to JsonPrimitive(caps.dndPolicyGranted),
                    "dnd_enabled" to JsonPrimitive(dndActive),
                    "media_projection_active" to JsonPrimitive(caps.mediaProjectionActive),
                    "screen_width" to JsonPrimitive(dims?.widthPx ?: 0),
                    "screen_height" to JsonPrimitive(dims?.heightPx ?: 0)
                )
            )
        )
    }

    private fun setDnd(actionId: String, enabled: Boolean): HostActionResultDto {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm == null || !nm.isNotificationPolicyAccessGranted) {
            return HostActionResultDto(
                actionId = actionId,
                dispatched = false,
                methodUsed = "notification_manager",
                error = "Notification Policy Access (Do Not Disturb permission) is not granted. Ask user to enable it in Permissions."
            )
        }
        val filter = if (enabled) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        } else {
            NotificationManager.INTERRUPTION_FILTER_ALL
        }
        nm.setInterruptionFilter(filter)
        val actualEnabled = nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        return HostActionResultDto(
            actionId = actionId,
            dispatched = true,
            methodUsed = "notification_manager",
            payload = JsonObject(mapOf("dnd_enabled" to JsonPrimitive(actualEnabled)))
        )
    }

    private fun parseBounds(obj: JsonObject?): RectBoundsDto? {
        if (obj == null) return null
        val l = obj["left"]?.jsonPrimitive?.int ?: return null
        val t = obj["top"]?.jsonPrimitive?.int ?: return null
        val r = obj["right"]?.jsonPrimitive?.int ?: return null
        val b = obj["bottom"]?.jsonPrimitive?.int ?: return null
        return RectBoundsDto(l, t, r, b)
    }

    private fun noAccessibilityResult(actionId: String) = HostActionResultDto(
        actionId = actionId,
        dispatched = false,
        methodUsed = "accessibility",
        error = "PhoneDex AccessibilityService is not enabled"
    )
}
