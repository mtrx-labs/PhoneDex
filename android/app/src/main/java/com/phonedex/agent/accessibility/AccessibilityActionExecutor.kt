package com.phonedex.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.phonedex.agent.core.HostActionResultDto
import com.phonedex.agent.core.RectBoundsDto
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.resume

/**
 * Executes UI actions via semantic AccessibilityNodeInfo actions first.
 * Target matching is strict and fail-closed: missing, ambiguous, disabled,
 * invisible, or sensitive targets are rejected instead of falling back to an
 * unrelated element. Nodes are always re-read from a fresh accessibility tree
 * before each action step so stale references are never reused.
 */
class AccessibilityActionExecutor(
    private val service: AccessibilityService
) {
    private data class TreeSnapshot(
        val candidates: List<ElementCandidate>,
        val nodesByKey: Map<String, AccessibilityNodeInfo>
    )

    private fun collectTree(): TreeSnapshot? {
        val root = service.rootInActiveWindow ?: return null
        val candidates = mutableListOf<ElementCandidate>()
        val nodes = HashMap<String, AccessibilityNodeInfo>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        while (queue.isNotEmpty() && candidates.size < 400) {
            val (cur, idx) = queue.removeFirst()
            val key = "n$idx"
            val r = Rect()
            cur.getBoundsInScreen(r)
            val bounds = RectBoundsDto(r.left, r.top, r.right, r.bottom)
            candidates.add(
                ElementCandidate(
                    nodeKey = key,
                    resourceId = cur.viewIdResourceName,
                    text = cur.text?.toString(),
                    hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) cur.hintText?.toString() else null,
                    contentDescription = cur.contentDescription?.toString(),
                    className = cur.className?.toString() ?: "",
                    bounds = bounds,
                    clickable = cur.isClickable,
                    longClickable = cur.isLongClickable,
                    editable = cur.isEditable,
                    scrollable = cur.isScrollable,
                    enabled = cur.isEnabled,
                    visibleToUser = cur.isVisibleToUser,
                    password = cur.isPassword
                )
            )
            nodes[key] = cur
            for (i in 0 until cur.childCount) {
                cur.getChild(i)?.let { queue.add(it to nodes.size) }
            }
        }
        return TreeSnapshot(candidates, nodes)
    }

    private fun error(actionId: String, method: String, message: String): HostActionResultDto =
        HostActionResultDto(actionId = actionId, dispatched = false, methodUsed = method, error = message)

    suspend fun tap(
        actionId: String,
        resourceId: String?,
        bounds: RectBoundsDto?,
        fallbackX: Int,
        fallbackY: Int
    ): HostActionResultDto {
        val tree = collectTree()
            ?: return error(actionId, "accessibility_semantic_click", "No active accessibility window")
        when (val match = AccessibilityTargetMatcher.match(tree.candidates, resourceId, bounds)) {
            TargetMatch.NotFound -> return error(
                actionId,
                "accessibility_semantic_click",
                "Target element not found in the fresh accessibility tree (stale or missing target)"
            )
            is TargetMatch.Ambiguous -> return error(
                actionId,
                "accessibility_semantic_click",
                "Ambiguous target: ${match.count} matching elements; refusing to guess"
            )
            is TargetMatch.Unique -> {
                val node = tree.nodesByKey[match.candidate.nodeKey]
                    ?: return error(actionId, "accessibility_semantic_click", "Target node unavailable")
                if (!node.isEnabled || !node.isVisibleToUser) {
                    return error(actionId, "accessibility_semantic_click", "Target element is disabled or invisible")
                }
                val targetNode = if (node.isClickable) {
                    node
                } else {
                    findClickableAncestor(node)
                }
                if (targetNode != null && targetNode.isEnabled &&
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                ) {
                    return HostActionResultDto(
                        actionId = actionId,
                        dispatched = true,
                        methodUsed = "accessibility_semantic_click"
                    )
                }
                // For a matched, verified node that exposes no click action (custom-rendered
                // views), dispatch a gesture only at the matched node's own bounds.
                val (cx, cy) = matchedCenter(match.candidate, bounds, fallbackX, fallbackY)
                val ok = dispatchTapGesture(cx.toFloat(), cy.toFloat(), 65L)
                return HostActionResultDto(
                    actionId = actionId,
                    dispatched = ok,
                    methodUsed = "accessibility_matched_gesture_tap",
                    error = if (ok) null else "Gesture tap cancelled or failed"
                )
            }
        }
    }

    suspend fun coordinateTap(actionId: String, x: Int, y: Int): HostActionResultDto {
        val ok = dispatchTapGesture(x.toFloat(), y.toFloat(), 65L)
        return HostActionResultDto(
            actionId = actionId,
            dispatched = ok,
            methodUsed = "accessibility_gesture_tap",
            error = if (ok) null else "Gesture tap cancelled or failed"
        )
    }

    suspend fun longPress(
        actionId: String,
        resourceId: String?,
        bounds: RectBoundsDto?,
        fallbackX: Int,
        fallbackY: Int,
        durationMs: Long
    ): HostActionResultDto {
        val tree = collectTree()
            ?: return error(actionId, "accessibility_semantic_long_click", "No active accessibility window")
        return when (val match = AccessibilityTargetMatcher.match(tree.candidates, resourceId, bounds)) {
            TargetMatch.NotFound -> error(
                actionId,
                "accessibility_semantic_long_click",
                "Target element not found in the fresh accessibility tree"
            )
            is TargetMatch.Ambiguous -> error(
                actionId,
                "accessibility_semantic_long_click",
                "Ambiguous long-press target: ${match.count} matching elements"
            )
            is TargetMatch.Unique -> {
                val node = tree.nodesByKey[match.candidate.nodeKey]
                    ?: return error(actionId, "accessibility_semantic_long_click", "Target node unavailable")
                if (!node.isEnabled || !node.isVisibleToUser) {
                    return error(actionId, "accessibility_semantic_long_click", "Target element is disabled or invisible")
                }
                if (node.isLongClickable &&
                    node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                ) {
                    return HostActionResultDto(
                        actionId = actionId,
                        dispatched = true,
                        methodUsed = "accessibility_semantic_long_click"
                    )
                }
                val (cx, cy) = matchedCenter(match.candidate, bounds, fallbackX, fallbackY)
                val ok = dispatchTapGesture(cx.toFloat(), cy.toFloat(), durationMs.coerceIn(450L, 2500L))
                HostActionResultDto(
                    actionId = actionId,
                    dispatched = ok,
                    methodUsed = "accessibility_matched_gesture_long_press",
                    error = if (ok) null else "Gesture long press failed"
                )
            }
        }
    }

    suspend fun coordinateLongPress(
        actionId: String,
        x: Int,
        y: Int,
        durationMs: Long
    ): HostActionResultDto {
        val ok = dispatchTapGesture(x.toFloat(), y.toFloat(), durationMs.coerceIn(450L, 2500L))
        return HostActionResultDto(
            actionId = actionId,
            dispatched = ok,
            methodUsed = "accessibility_gesture_long_press",
            error = if (ok) null else "Gesture long press failed"
        )
    }

    suspend fun typeText(
        actionId: String,
        resourceId: String?,
        bounds: RectBoundsDto?,
        text: String,
        clearExisting: Boolean,
        submit: Boolean
    ): HostActionResultDto {
        val firstTree = collectTree()
            ?: return error(actionId, "accessibility_set_text", "No active window root")
        val matched = when (val m = AccessibilityTargetMatcher.matchEditable(firstTree.candidates, resourceId, bounds)) {
            is TargetMatch.Unique -> m.candidate
            is TargetMatch.Ambiguous -> return error(
                actionId,
                "accessibility_set_text",
                "Ambiguous text field target: ${m.count} matching fields; refusing to type"
            )
            TargetMatch.NotFound -> return error(
                actionId,
                "accessibility_set_text",
                "Target text field not found, not editable, disabled, or sensitive; refusing to guess"
            )
        }
        if (AccessibilityTargetMatcher.isSensitiveField(matched)) {
            return error(actionId, "accessibility_set_text", "Refusing to type into a password/OTP field")
        }

        val initialNode = firstTree.nodesByKey[matched.nodeKey]
            ?: return error(actionId, "accessibility_set_text", "Target node unavailable")
        initialNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!initialNode.isFocused) {
            val cx = (matched.bounds.left + matched.bounds.right) / 2f
            val cy = (matched.bounds.top + matched.bounds.bottom) / 2f
            dispatchTapGesture(cx, cy, 50L)
        }

        // Re-read a fresh tree after focusing/gesture; never reuse the old node reference.
        val freshTree = collectTree()
            ?: return error(actionId, "accessibility_set_text", "No active window root after focus")
        val freshMatched = when (val m = AccessibilityTargetMatcher.matchEditable(freshTree.candidates, resourceId, bounds)) {
            is TargetMatch.Unique -> m.candidate
            is TargetMatch.Ambiguous -> return error(
                actionId, "accessibility_set_text", "Ambiguous text field after focus"
            )
            TargetMatch.NotFound -> return error(
                actionId, "accessibility_set_text", "Target text field disappeared after focus"
            )
        }
        var target = freshTree.nodesByKey[freshMatched.nodeKey]
            ?: return error(actionId, "accessibility_set_text", "Target node unavailable after focus")

        val existingText = target.text?.toString().orEmpty()
        if (clearExisting && existingText.isNotEmpty()) {
            // Actually clear existing content before inserting replacement text.
            val clearArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            val cleared = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
            if (!cleared) {
                return error(actionId, "accessibility_set_text", "Failed to clear existing text before insertion")
            }
            // Refresh the node after clearing.
            val afterClearTree = collectTree()
            val afterClearMatched = when (val m = AccessibilityTargetMatcher.matchEditable(afterClearTree?.candidates ?: emptyList(), resourceId, bounds)) {
                is TargetMatch.Unique -> m.candidate
                else -> return error(actionId, "accessibility_set_text", "Target disappeared after clearing text")
            }
            target = afterClearTree?.nodesByKey?.get(afterClearMatched.nodeKey)
                ?: return error(actionId, "accessibility_set_text", "Target node unavailable after clearing")
        }

        val finalText = if (clearExisting) text else existingText + text
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText)
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            return error(actionId, "accessibility_set_text", "ACTION_SET_TEXT returned false")
        }

        if (submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val submitTree = collectTree()
            val submitMatch = submitTree?.let {
                AccessibilityTargetMatcher.matchEditable(it.candidates, resourceId, bounds)
            }
            if (submitMatch is TargetMatch.Unique) {
                submitTree.nodesByKey[submitMatch.candidate.nodeKey]
                    ?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        }

        return HostActionResultDto(
            actionId = actionId,
            dispatched = true,
            methodUsed = "accessibility_set_text",
            payload = buildJsonObject {
                put("text", finalText)
                put("cleared_existing", clearExisting)
                matched.resourceId?.let { put("target_resource_id", it) }
                put("target_left", matched.bounds.left)
                put("target_top", matched.bounds.top)
                put("target_right", matched.bounds.right)
                put("target_bottom", matched.bounds.bottom)
            }
        )
    }

    suspend fun scroll(
        actionId: String,
        direction: String,
        resourceId: String?,
        bounds: RectBoundsDto?,
        distanceRatio: Float,
        screenWidth: Int,
        screenHeight: Int
    ): HostActionResultDto {
        val tree = collectTree()
        if (tree != null && (direction == "down" || direction == "up")) {
            when (val match = AccessibilityTargetMatcher.matchScrollable(tree.candidates, resourceId, bounds)) {
                is TargetMatch.Ambiguous -> return error(
                    actionId,
                    "accessibility_semantic_scroll",
                    "Ambiguous scroll container: ${match.count} scrollable elements"
                )
                is TargetMatch.Unique -> {
                    val scrollable = tree.nodesByKey[match.candidate.nodeKey]
                    if (scrollable != null && scrollable.isEnabled) {
                        val action = if (direction == "down") {
                            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        } else {
                            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        }
                        if (scrollable.performAction(action)) {
                            return HostActionResultDto(
                                actionId = actionId,
                                dispatched = true,
                                methodUsed = "accessibility_semantic_scroll"
                            )
                        }
                    }
                }
                TargetMatch.NotFound -> { /* fall through to screen gesture */ }
            }
        }

        val w = screenWidth.coerceAtLeast(480).toFloat()
        val h = screenHeight.coerceAtLeast(800).toFloat()
        val cx = bounds?.let { (it.left + it.right) / 2f } ?: (w / 2f)
        val cy = bounds?.let { (it.top + it.bottom) / 2f } ?: (h / 2f)
        val spanY = (h * 0.45f * distanceRatio).coerceIn(180f, h * 0.7f)
        val spanX = (w * 0.55f * distanceRatio).coerceIn(160f, w * 0.75f)

        val (sx, sy, ex, ey) = when (direction) {
            "down" -> listOf(cx, (cy + spanY / 2f).coerceAtMost(h * 0.85f), cx, (cy - spanY / 2f).coerceAtLeast(h * 0.15f))
            "up" -> listOf(cx, (cy - spanY / 2f).coerceAtLeast(h * 0.15f), cx, (cy + spanY / 2f).coerceAtMost(h * 0.85f))
            "right" -> listOf((cx + spanX / 2f).coerceAtMost(w * 0.9f), cy, (cx - spanX / 2f).coerceAtLeast(w * 0.1f), cy)
            else -> listOf((cx - spanX / 2f).coerceAtLeast(w * 0.1f), cy, (cx + spanX / 2f).coerceAtMost(w * 0.9f), cy)
        }
        val ok = dispatchSwipeGesture(sx, sy, ex, ey, 300L)
        return HostActionResultDto(
            actionId = actionId,
            dispatched = ok,
            methodUsed = "accessibility_gesture_scroll",
            error = if (ok) null else "Scroll gesture failed"
        )
    }

    suspend fun swipe(
        actionId: String,
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long
    ): HostActionResultDto {
        val ok = dispatchSwipeGesture(
            startX.toFloat(),
            startY.toFloat(),
            endX.toFloat(),
            endY.toFloat(),
            durationMs.coerceIn(100L, 2000L)
        )
        return HostActionResultDto(
            actionId = actionId,
            dispatched = ok,
            methodUsed = "accessibility_gesture_swipe",
            error = if (ok) null else "Swipe gesture failed"
        )
    }

    private fun matchedCenter(
        candidate: ElementCandidate,
        requestedBounds: RectBoundsDto?,
        fallbackX: Int,
        fallbackY: Int
    ): Pair<Int, Int> {
        if (requestedBounds == null || AccessibilityTargetMatcher.boundsClose(candidate.bounds, requestedBounds)) {
            val cx = (candidate.bounds.left + candidate.bounds.right) / 2
            val cy = (candidate.bounds.top + candidate.bounds.bottom) / 2
            if (cx > 0 && cy > 0) return cx to cy
        }
        return fallbackX to fallbackY
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatchSwipeGesture(
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        durationMs: Long
    ): Boolean {
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val ok = service.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!ok && cont.isActive) cont.resume(false)
        }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur = node.parent
        var hops = 0
        while (cur != null && hops < 4) {
            if (cur.isClickable && cur.isEnabled) return cur
            cur = cur.parent
            hops++
        }
        return null
    }
}
