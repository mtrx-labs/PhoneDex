package com.phonedex.agent.accessibility

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.phonedex.agent.core.AccessibilityNodeInputDto
import com.phonedex.agent.core.RawScreenSnapshotDto
import com.phonedex.agent.core.RectBoundsDto
import com.phonedex.agent.core.ScreenDimensionsDto
import com.phonedex.agent.core.ScreenshotRefDto

/**
 * Extracts a structured, bounded UI tree snapshot from Android Accessibility windows/nodes.
 */
object AccessibilityTreeExtractor {

    private const val MAX_DEPTH = 18
    private const val MAX_NODES = 240

    fun extract(
        rootNode: AccessibilityNodeInfo?,
        windows: List<AccessibilityWindowInfo>,
        dimensions: ScreenDimensionsDto,
        foregroundPackageFallback: String,
        foregroundActivity: String?,
        screenshotRef: ScreenshotRefDto?,
        timestampMs: Long = System.currentTimeMillis()
    ): RawScreenSnapshotDto {
        val keyboardVisible = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.isActive }
        val activeAppWindow = windows.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive
        } ?: windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }

        val targetRoot = rootNode ?: activeAppWindow?.let { runCatching { it.root }.getOrNull() }
        val windowTitle = activeAppWindow?.title?.toString()
        val pkgName = targetRoot?.packageName?.toString()?.takeIf { it.isNotBlank() }
            ?: foregroundPackageFallback

        val collected = mutableListOf<AccessibilityNodeInputDto>()
        if (targetRoot != null) {
            traverse(
                node = targetRoot,
                parentKey = null,
                depth = 0,
                keyCounter = intArrayOf(0),
                out = collected,
                recycleNode = false
            )
        }

        // Also capture system dialog window nodes if a dialog/permission overlay is active.
        // Cache each root once: window.root can become null between calls while a window closes.
        val dialogEntry = windows.asSequence()
            .filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
            .mapNotNull { win ->
                val winRoot = runCatching { win.root }.getOrNull() ?: return@mapNotNull null
                val ownerPkg = runCatching { winRoot.packageName?.toString() }.getOrNull()
                win to Pair(winRoot, ownerPkg)
            }
            .firstOrNull { (_, rootAndPkg) -> rootAndPkg.second != "com.phonedex.agent" }
        val dialogWindow = dialogEntry?.first
        val dialogRoot = dialogEntry?.second?.first
        val dialogPkg = dialogEntry?.second?.second
        val effectiveTitle = dialogWindow?.title?.toString() ?: windowTitle
        val effectivePkg = if (dialogPkg?.contains("permission") == true && dialogPkg.isNotBlank()) {
            dialogPkg
        } else {
            pkgName
        }
        if (dialogRoot != null && dialogRoot != targetRoot && collected.size < MAX_NODES) {
            traverse(
                node = dialogRoot,
                parentKey = null,
                depth = 0,
                keyCounter = intArrayOf(10000),
                out = collected,
                recycleNode = false
            )
        }

        return RawScreenSnapshotDto(
            foregroundApp = effectivePkg,
            foregroundActivity = foregroundActivity,
            windowTitle = effectiveTitle,
            screenDimensions = dimensions,
            keyboardVisible = keyboardVisible,
            nodes = collected,
            screenshotReference = screenshotRef,
            timestampMs = timestampMs
        )
    }

    private fun traverse(
        node: AccessibilityNodeInfo,
        parentKey: String?,
        depth: Int,
        keyCounter: IntArray,
        out: MutableList<AccessibilityNodeInputDto>,
        recycleNode: Boolean
    ) {
        if (depth > MAX_DEPTH || out.size >= MAX_NODES) return

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val visible = node.isVisibleToUser && rect.width() > 0 && rect.height() > 0

        val key = "n${keyCounter[0]++}"
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()
        } else {
            null
        }
        val checkedState = if (node.isCheckable) node.isChecked else null

        if (visible) {
            out.add(
                AccessibilityNodeInputDto(
                    nodeKey = key,
                    parentKey = parentKey,
                    resourceId = node.viewIdResourceName,
                    text = node.text?.toString(),
                    contentDescription = node.contentDescription?.toString(),
                    hintText = hint,
                    className = node.className?.toString() ?: "android.view.View",
                    packageName = node.packageName?.toString(),
                    bounds = RectBoundsDto(rect.left, rect.top, rect.right, rect.bottom),
                    clickable = node.isClickable,
                    longClickable = node.isLongClickable,
                    editable = node.isEditable,
                    scrollable = node.isScrollable,
                    checkable = node.isCheckable,
                    checked = checkedState,
                    enabled = node.isEnabled,
                    selected = node.isSelected,
                    focused = node.isFocused,
                    password = node.isPassword,
                    visibleToUser = true,
                    depth = depth
                )
            )
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= MAX_NODES) break
            val child = node.getChild(i) ?: continue
            traverse(
                node = child,
                parentKey = if (visible) key else parentKey,
                depth = depth + 1,
                keyCounter = keyCounter,
                out = out,
                recycleNode = true
            )
        }

        if (recycleNode && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }
}
