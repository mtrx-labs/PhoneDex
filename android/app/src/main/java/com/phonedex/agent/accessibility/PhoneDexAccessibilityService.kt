package com.phonedex.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.phonedex.agent.core.RawScreenSnapshotDto
import com.phonedex.agent.core.ScreenDimensionsDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * Primary structured UI perception & semantic action service.
 */
class PhoneDexAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var debounceJob: Job? = null

    @Volatile
    private var currentPackage: String = "unknown"

    @Volatile
    private var currentActivity: String? = null

    lateinit var actionExecutor: AccessibilityActionExecutor
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        actionExecutor = AccessibilityActionExecutor(this)
        instance = this
        _serviceConnected.value = true
        scheduleSnapshotCapture(immediate = true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        if (!pkg.isNullOrBlank() && pkg != packageName) {
            currentPackage = pkg
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val cls = event.className?.toString()
            if (!cls.isNullOrBlank() && !cls.startsWith("android.widget.") && !cls.startsWith("android.view.")) {
                currentActivity = cls
            }
        }
        scheduleSnapshotCapture(immediate = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    }

    override fun onInterrupt() {
        // Required override; handled gracefully
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
        _serviceConnected.value = false
        serviceScope.cancel()
    }

    fun captureSnapshotNow(): RawScreenSnapshotDto {
        val dims = runCatching { readScreenDimensions() }.getOrElse {
            ScreenDimensionsDto(
                widthPx = resources.displayMetrics.widthPixels.coerceAtLeast(1),
                heightPx = resources.displayMetrics.heightPixels.coerceAtLeast(1),
                densityDpi = resources.displayMetrics.densityDpi,
                rotationDegrees = 0
            )
        }
        val root = runCatching { rootInActiveWindow }.getOrNull()
        val winList = runCatching { windows ?: emptyList() }.getOrElse { emptyList() }
        return AccessibilityTreeExtractor.extract(
            rootNode = root,
            windows = winList,
            dimensions = dims,
            foregroundPackageFallback = currentPackage,
            foregroundActivity = currentActivity,
            screenshotRef = null
        )
    }

    fun readScreenDimensions(): ScreenDimensionsDto {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        val displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val rotation = when (displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return ScreenDimensionsDto(
            widthPx = dm.widthPixels.coerceAtLeast(1),
            heightPx = dm.heightPixels.coerceAtLeast(1),
            densityDpi = dm.densityDpi,
            rotationDegrees = rotation
        )
    }

    /**
     * Captures a scaled compressed JPEG via Android 11+ AccessibilityService.takeScreenshot
     * when MediaProjection isn't active.
     */
    suspend fun captureCompressedScreenshot(): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val bytes = runCatching {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer,
                                screenshot.colorSpace
                            )
                            screenshot.hardwareBuffer.close()
                            if (hwBitmap == null) return@runCatching null
                            val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap.recycle()
                            val scaled = downscaleBitmap(swBitmap, 720)
                            if (scaled !== swBitmap) swBitmap.recycle()
                            val baos = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 62, baos)
                            scaled.recycle()
                            baos.toByteArray()
                        }.getOrNull()
                        if (cont.isActive) cont.resume(bytes)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        }
    }

    private fun scheduleSnapshotCapture(immediate: Boolean) {
        debounceJob?.cancel()
        debounceJob = serviceScope.launch {
            if (!immediate) {
                delay(85L)
            }
            val snapshot = runCatching { captureSnapshotNow() }.getOrNull() ?: return@launch
            _snapshots.tryEmit(snapshot)
        }
    }

    private fun downscaleBitmap(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val maxSide = maxOf(w, h)
        if (maxSide <= maxDim) return bitmap
        val scale = maxDim.toFloat() / maxSide.toFloat()
        return Bitmap.createScaledBitmap(
            bitmap,
            (w * scale).toInt().coerceAtLeast(1),
            (h * scale).toInt().coerceAtLeast(1),
            true
        )
    }

    companion object {
        @Volatile
        var instance: PhoneDexAccessibilityService? = null
            private set

        private val _serviceConnected = MutableStateFlow(false)
        val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

        private val _snapshots = MutableSharedFlow<RawScreenSnapshotDto>(
            replay = 1,
            extraBufferCapacity = 15
        )
        val snapshots: SharedFlow<RawScreenSnapshotDto> = _snapshots.asSharedFlow()
    }
}
