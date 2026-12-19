package com.phonedex.agent.overlay

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.phonedex.agent.MainActivity
import com.phonedex.agent.core.ConfirmationRequestDto
import com.phonedex.agent.core.PlanStepDto
import com.phonedex.agent.core.VisualAnnotationDto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.min
import javax.inject.Inject
import javax.inject.Singleton

data class OverlayUiModel(
    val visible: Boolean = false,
    val usingSystemOverlay: Boolean = false,
    val state: String = "idle",
    val currentTask: String? = null,
    val currentAction: String? = null,
    val transcriptSnippet: String? = null,
    val isMuted: Boolean = false,
    val expanded: Boolean = false,
    val pendingApproval: ConfirmationRequestDto? = null,
    val annotations: List<VisualAnnotationDto> = emptyList(),
    val errorText: String? = null,
    val planSteps: List<PlanStepDto> = emptyList(),
    val activeStepIndex: Int? = null
)

/**
 * Manages the Dynamic Island-style floating activity capsule and non-touchable visual annotation
 * layer via Android WindowManager when SYSTEM_ALERT_WINDOW is granted, with automatic in-app
 * fallback. The capsule is driven exclusively by [OverlayUiModel] (no second source of truth).
 */
@Singleton
class FloatingOverlayController @Inject constructor(
    @ApplicationContext private val context: Context
) {
    interface ControlsListener {
        fun onPauseClicked()
        fun onResumeClicked()
        fun onStopClicked()
        fun onToggleMuteClicked()
        fun onApprovalDecision(requestId: String, approved: Boolean)
        fun onInterruptClicked() {}
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var annotationView: OverlayAnnotationView? = null
    private var capsuleView: LinearLayout? = null
    private var capsuleParams: WindowManager.LayoutParams? = null
    private var headerRow: LinearLayout? = null
    private var expandedSection: LinearLayout? = null
    private var stateDotView: View? = null
    private var actionTitleView: TextView? = null
    private var actionSubtitleView: TextView? = null
    private var chevronView: CapsuleChevronView? = null
    private var stateValueView: TextView? = null
    private var stepValueView: TextView? = null
    private var recentStepsContainer: LinearLayout? = null
    private var errorTextView: TextView? = null
    private var approvalPanel: LinearLayout? = null
    private var approvalSummaryView: TextView? = null
    private var approvalTargetView: TextView? = null
    private var approvalPreviewView: TextView? = null
    private var approvalWhyView: TextView? = null
    private var pauseResumeBtn: TextView? = null
    private var interruptBtn: TextView? = null
    private var muteBtn: TextView? = null
    private var stopBtn: TextView? = null
    private var approveBtn: TextView? = null
    private var rejectBtn: TextView? = null
    private var pulseAnimator: ObjectAnimator? = null
    private var controlsListener: ControlsListener? = null
    private var clearAnnotationsRunnable: Runnable? = null
    private var appInForeground = false

    // Drag state for the capsule header.
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
    private var dragStartX = 0
    private var dragStartY = 0
    private var dragging = false

    private val _uiModel = MutableStateFlow(OverlayUiModel())
    val uiModel: StateFlow<OverlayUiModel> = _uiModel.asStateFlow()

    private val configurationCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            mainHandler.post {
                if (!hasOverlayPermission()) {
                    handlePermissionLost()
                } else if (capsuleView != null) {
                    applyCapsuleBounds(persist = false)
                }
            }
        }

        override fun onLowMemory() = Unit
    }

    init {
        runCatching { context.applicationContext.registerComponentCallbacks(configurationCallbacks) }
    }

    fun setControlsListener(listener: ControlsListener) {
        controlsListener = listener
    }

    /**
     * Suppresses the system floating capsule while PhoneDex itself is in the foreground
     * so it does not cover the in-app text input bar or bottom navigation bar.
     */
    fun setAppInForeground(inForeground: Boolean) {
        mainHandler.post {
            if (appInForeground == inForeground) return@post
            appInForeground = inForeground
            if (inForeground) {
                detachCapsuleView()
                if (_uiModel.value.visible && hasOverlayPermission()) {
                    attachAnnotationViewOnly()
                }
            } else if (_uiModel.value.visible && hasOverlayPermission()) {
                attachWindowViews()
                renderCapsule(_uiModel.value)
            }
        }
    }

    fun showSessionOverlay() {
        mainHandler.post {
            val hasPerm = hasOverlayPermission()
            _uiModel.value = _uiModel.value.copy(
                visible = true,
                usingSystemOverlay = hasPerm
            )
            when {
                hasPerm && !appInForeground -> {
                    attachWindowViews()
                    renderCapsule(_uiModel.value)
                }
                hasPerm -> attachAnnotationViewOnly()
                else -> detachWindowViews()
            }
        }
    }

    fun hideSessionOverlay() {
        mainHandler.post {
            _uiModel.value = OverlayUiModel(visible = false)
            detachWindowViews()
        }
    }

    fun updateState(
        state: String,
        task: String?,
        action: String?,
        transcript: String?,
        isMuted: Boolean,
        pendingApproval: ConfirmationRequestDto?,
        errorText: String?,
        planSteps: List<PlanStepDto> = emptyList(),
        activeStepIndex: Int? = null
    ) {
        mainHandler.post {
            val hasPerm = hasOverlayPermission()
            val next = _uiModel.value.copy(
                usingSystemOverlay = hasPerm,
                state = state,
                currentTask = task,
                currentAction = action,
                transcriptSnippet = transcript,
                isMuted = isMuted,
                pendingApproval = pendingApproval,
                errorText = errorText,
                planSteps = planSteps,
                activeStepIndex = activeStepIndex
            )
            _uiModel.value = next
            when {
                !next.visible || !hasPerm -> detachWindowViews()
                appInForeground -> {
                    attachAnnotationViewOnly()
                    detachCapsuleView()
                }
                else -> {
                    attachWindowViews()
                    renderCapsule(next)
                }
            }
        }
    }

    fun showAnnotations(items: List<VisualAnnotationDto>, enabled: Boolean) {
        mainHandler.post {
            clearAnnotationsRunnable?.let { mainHandler.removeCallbacks(it) }
            val list = if (enabled) items else emptyList()
            val hasPerm = hasOverlayPermission()
            _uiModel.value = _uiModel.value.copy(
                annotations = list,
                usingSystemOverlay = _uiModel.value.usingSystemOverlay && hasPerm
            )
            if (!hasPerm) {
                detachWindowViews()
                return@post
            }
            annotationView?.updateAnnotations(list)
            if (list.any { it.kind == "completed_highlight" }) {
                val r = Runnable { clearAnnotations() }
                clearAnnotationsRunnable = r
                mainHandler.postDelayed(r, 900L)
            }
        }
    }

    fun clearAnnotations() {
        mainHandler.post {
            _uiModel.value = _uiModel.value.copy(annotations = emptyList())
            annotationView?.updateAnnotations(emptyList())
        }
    }

    private fun hasOverlayPermission(): Boolean =
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    private fun handlePermissionLost() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        detachWindowViews()
        if (_uiModel.value.usingSystemOverlay) {
            _uiModel.value = _uiModel.value.copy(usingSystemOverlay = false)
        }
    }

    private fun attachAnnotationViewOnly() {
        if (annotationView != null) return
        if (!hasOverlayPermission()) return
        val overlayType = overlayWindowType()
        val ann = OverlayAnnotationView(context)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        runCatching {
            windowManager.addView(ann, params)
            annotationView = ann
            ann.updateAnnotations(_uiModel.value.annotations)
        }.onFailure {
            runCatching { windowManager.removeView(ann) }
            annotationView = null
        }
    }

    private fun attachWindowViews() {
        if (!hasOverlayPermission()) {
            _uiModel.value = _uiModel.value.copy(usingSystemOverlay = false)
            detachWindowViews()
            return
        }

        attachAnnotationViewOnly()

        if (capsuleView == null) {
            val root = buildCapsuleView()
            val params = makeCapsuleParams(_uiModel.value.expanded)
            val attached = runCatching {
                windowManager.addView(root, params)
                true
            }.getOrDefault(false)
            if (attached) {
                capsuleView = root
                capsuleParams = params
                root.post {
                    if (capsuleView === root) {
                        applyCapsuleBounds(persist = false)
                        renderCapsule(_uiModel.value)
                    }
                }
            } else {
                clearCapsuleViewReferences()
            }
        }
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun makeCapsuleParams(expanded: Boolean): WindowManager.LayoutParams {
        val (sw, sh) = screenSizePx()
        val savedX = prefs.getInt(KEY_X, Int.MIN_VALUE)
        val savedY = prefs.getInt(KEY_Y, Int.MIN_VALUE)
        val startX = if (savedX != Int.MIN_VALUE) savedX else sw
        val startY = if (savedY != Int.MIN_VALUE) savedY else sh - dp(72)
        return WindowManager.LayoutParams(
            if (expanded) expandedCapsuleWidthPx() else WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }
    }

    private fun detachCapsuleView() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        capsuleView?.let { runCatching { windowManager.removeView(it) } }
        capsuleView = null
        capsuleParams = null
        clearCapsuleViewReferences()
    }

    private fun detachWindowViews() {
        annotationView?.let { runCatching { windowManager.removeView(it) } }
        annotationView = null
        detachCapsuleView()
    }

    private fun clearCapsuleViewReferences() {
        headerRow = null
        expandedSection = null
        stateDotView = null
        actionTitleView = null
        actionSubtitleView = null
        chevronView = null
        stateValueView = null
        stepValueView = null
        recentStepsContainer = null
        errorTextView = null
        approvalPanel = null
        approvalSummaryView = null
        approvalTargetView = null
        approvalPreviewView = null
        approvalWhyView = null
        pauseResumeBtn = null
        interruptBtn = null
        muteBtn = null
        stopBtn = null
        approveBtn = null
        rejectBtn = null
    }

    private fun buildCapsuleView(): LinearLayout {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            elevation = dp(12).toFloat()
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            isClickable = true
        }
        headerRow = header

        val dot = View(context).apply {
            background = circleDrawable(COLOR_ACCENT)
        }
        stateDotView = dot
        header.addView(dot, LinearLayout.LayoutParams(dp(9), dp(9)))

        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(4), 0)
        }

        val title = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(COLOR_PRIMARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        actionTitleView = title

        val subtitle = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(COLOR_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
        }
        actionSubtitleView = subtitle

        textColumn.addView(title, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        textColumn.addView(subtitle, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        header.addView(textColumn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val chevron = CapsuleChevronView(context)
        chevronView = chevron
        header.addView(chevron, LinearLayout.LayoutParams(dp(24), dp(24)))

        attachHeaderGestures(header)
        root.addView(header, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val expanded = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), 0, dp(14), dp(12))
        }
        expandedSection = expanded

        val divider = View(context).apply { setBackgroundColor(COLOR_BORDER) }
        expanded.addView(divider, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(1)
        ))

        fun addMetaRow(label: String): TextView {
            val labelView = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                letterSpacing = 0.09f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(COLOR_MUTED)
            }
            val valueView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(COLOR_PRIMARY)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            expanded.addView(labelView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(9) })
            expanded.addView(valueView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) })
            return valueView
        }

        stateValueView = addMetaRow("AGENT STATE")
        stepValueView = addMetaRow("CURRENT STEP")

        val recentLabel = TextView(context).apply {
            text = "RECENT COMPLETED STEPS"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            letterSpacing = 0.09f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(COLOR_MUTED)
        }
        expanded.addView(recentLabel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(9) })

        val recentContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        recentStepsContainer = recentContainer
        expanded.addView(recentContainer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })

        val errorView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(COLOR_ERROR)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        errorTextView = errorView
        expanded.addView(errorView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        // Approval card: unmistakable, shows what/where/why with approve/reject.
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = roundedBg(APPROVAL_BG, 8, 1, APPROVAL_BORDER)
        }
        val approvalTag = TextView(context).apply {
            text = "APPROVAL REQUIRED"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            letterSpacing = 0.09f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(COLOR_WARNING)
        }
        panel.addView(approvalTag)
        val approvalSummary = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(COLOR_PRIMARY)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        approvalSummaryView = approvalSummary
        panel.addView(approvalSummary, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        val approvalTarget = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(COLOR_SECONDARY)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        approvalTargetView = approvalTarget
        panel.addView(approvalTarget, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(3) })
        val approvalPreview = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(COLOR_PRIMARY)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = roundedBg(COLOR_INSET, 6, 1, COLOR_BORDER)
        }
        approvalPreviewView = approvalPreview
        panel.addView(approvalPreview, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        val approvalWhy = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(COLOR_SECONDARY)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        approvalWhyView = approvalWhy
        panel.addView(approvalWhy, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(5) })

        val approve = makeCapsuleButton("Approve") {
            _uiModel.value.pendingApproval?.let { req ->
                controlsListener?.onApprovalDecision(req.requestId, true)
            }
        }
        val reject = makeCapsuleButton("Reject") {
            _uiModel.value.pendingApproval?.let { req ->
                controlsListener?.onApprovalDecision(req.requestId, false)
            }
        }
        approveBtn = approve
        rejectBtn = reject
        val approveRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        approveRow.addView(approve, LinearLayout.LayoutParams(0, dp(40), 1f))
        approveRow.addView(reject, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
            leftMargin = dp(8)
        })
        panel.addView(approveRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        approvalPanel = panel
        expanded.addView(panel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        val pauseResume = makeCapsuleButton("Pause") {
            val model = _uiModel.value
            if (model.state == "paused") controlsListener?.onResumeClicked()
            else controlsListener?.onPauseClicked()
        }
        pauseResumeBtn = pauseResume
        val interrupt = makeCapsuleButton("Interrupt") {
            controlsListener?.onInterruptClicked()
        }
        interruptBtn = interrupt
        val mute = makeCapsuleButton("Mute") {
            controlsListener?.onToggleMuteClicked()
        }
        muteBtn = mute
        val stop = makeCapsuleButton("Stop") {
            controlsListener?.onStopClicked()
        }
        stopBtn = stop

        fun addControlRow(first: TextView, second: TextView) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(first, LinearLayout.LayoutParams(0, dp(42), 1f))
            row.addView(second, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                leftMargin = dp(8)
            })
            expanded.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }
        addControlRow(pauseResume, interrupt)
        addControlRow(mute, stop)

        root.addView(expanded, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        return root
    }

    private fun attachHeaderGestures(header: LinearLayout) {
        header.setOnTouchListener { _, event ->
            val root = capsuleView ?: return@setOnTouchListener false
            val params = capsuleParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragDownRawX = event.rawX
                    dragDownRawY = event.rawY
                    dragStartX = params.x
                    dragStartY = params.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - dragDownRawX
                    val dy = event.rawY - dragDownRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        params.x = dragStartX + dx.toInt()
                        params.y = dragStartY + dy.toInt()
                        runCatching { windowManager.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        applyCapsuleBounds(persist = true)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        toggleCapsuleExpanded()
                    }
                    dragging = false
                    true
                }
                else -> true
            }
        }
    }

    private fun toggleCapsuleExpanded() {
        val current = _uiModel.value
        val next = current.copy(expanded = !current.expanded)
        _uiModel.value = next
        renderCapsule(next)
        applyCapsuleBounds(persist = false)
    }

    private fun renderCapsule(model: OverlayUiModel) {
        val root = capsuleView ?: return
        applyExpandedLayoutWidth(model.expanded)

        val stateText = model.state.replace('_', ' ')
        val paused = model.state == "paused"
        val activeState = model.visible && model.state in setOf(
            "listening", "wake_listening", "thinking", "executing", "reconnecting", "awaiting_approval"
        ) && !paused
        val dotColor = when (model.state) {
            "awaiting_approval" -> COLOR_WARNING
            "error" -> COLOR_ERROR
            "completed" -> COLOR_SUCCESS
            "paused", "idle", "stopped" -> COLOR_MUTED
            else -> COLOR_ACCENT
        }

        stateDotView?.background = circleDrawable(dotColor)
        syncDotPulse(activeState)

        val (sw, _) = screenSizePx()
        val expandedWidth = expandedCapsuleWidthPx()
        val maxTextWidth = if (model.expanded) {
            (expandedWidth - dp(86)).coerceAtLeast(dp(120))
        } else {
            min(sw - dp(86), dp(280)).coerceAtLeast(dp(120))
        }

        val approval = model.pendingApproval
        val titleText = approval?.actionSummary
            ?: model.currentAction?.takeIf { it.isNotBlank() }
            ?: stateText.replaceFirstChar { it.uppercase() }
        val subtitleText = model.currentTask?.takeIf { it.isNotBlank() }
            ?: model.transcriptSnippet?.takeIf { it.isNotBlank() }
            ?: when (model.state) {
                "listening", "wake_listening" -> "Listening for your request"
                "thinking" -> "Understanding the request"
                "executing" -> "Performing action on screen"
                "awaiting_approval" -> "Waiting for your approval"
                "paused" -> "Session paused"
                "completed" -> "Task completed"
                "stopped" -> "Session stopped"
                "error" -> model.errorText ?: "Something went wrong"
                else -> "Live activity"
            }

        actionTitleView?.apply {
            text = titleText
            maxWidth = maxTextWidth
            setTextColor(if (approval != null) COLOR_WARNING else COLOR_PRIMARY)
        }
        actionSubtitleView?.apply {
            text = subtitleText
            maxWidth = maxTextWidth
            setTextColor(if (model.state == "error") COLOR_ERROR else COLOR_SECONDARY)
        }
        chevronView?.setPointsUp(model.expanded)

        val borderColor = when {
            approval != null -> APPROVAL_BORDER
            model.state == "error" -> ERROR_BORDER
            else -> COLOR_BORDER
        }
        root.background = roundedBg(
            color = CAPSULE_BG,
            radiusDp = if (model.expanded) 12 else 24,
            strokeWidthDp = 1,
            strokeColor = borderColor
        )

        // Header layout changes when expanded so wrapped text has room.
        headerRow?.layoutParams = LinearLayout.LayoutParams(
            if (model.expanded) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

        // Expanded section content.
        stateValueView?.apply {
            text = stateText.uppercase()
            setTextColor(dotColor)
        }
        stepValueView?.text = activeStepDescription(model)
            ?: model.currentAction?.takeIf { it.isNotBlank() }
            ?: model.transcriptSnippet?.takeIf { it.isNotBlank() }
            ?: "Waiting for the next step"

        recentStepsContainer?.let { container ->
            container.removeAllViews()
            val completed = model.planSteps
                .filter { it.status.equals("completed", ignoreCase = true) }
                .takeLast(2)
            if (completed.isEmpty()) {
                container.addView(TextView(context).apply {
                    text = "None yet"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTextColor(COLOR_MUTED)
                })
            } else {
                completed.forEachIndexed { index, step ->
                    container.addView(TextView(context).apply {
                        text = "· ${step.description}"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        setTextColor(COLOR_SECONDARY)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { if (index > 0) topMargin = dp(2) })
                }
            }
        }

        errorTextView?.apply {
            val err = model.errorText?.takeIf { it.isNotBlank() }
            visibility = if (err != null) View.VISIBLE else View.GONE
            text = err
        }

        if (approval != null) {
            approvalPanel?.visibility = View.VISIBLE
            approvalSummaryView?.text = approval.actionSummary
            approvalTargetView?.apply {
                val parts = listOfNotNull(
                    approval.recipient?.takeIf { it.isNotBlank() }?.let { "Recipient: $it" },
                    approval.targetApp?.takeIf { it.isNotBlank() }?.let { "App: $it" }
                )
                text = parts.joinToString("  ·  ")
                visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE
            }
            approvalPreviewView?.apply {
                val preview = approval.messagePreview?.takeIf { it.isNotBlank() }
                visibility = if (preview != null) View.VISIBLE else View.GONE
                text = preview?.let { "Preview: \"$it\"" }
            }
            approvalWhyView?.apply {
                text = "Why: ${approval.details.ifBlank { "Policy requires explicit confirmation before this action runs." }}"
                visibility = View.VISIBLE
            }
            styleCapsuleButton(approveBtn, "Approve", COLOR_ON_ACCENT, COLOR_ACCENT, COLOR_ACCENT)
            styleCapsuleButton(rejectBtn, "Reject", COLOR_ERROR, COLOR_ELEVATED, ERROR_BORDER)
        } else {
            approvalPanel?.visibility = View.GONE
        }

        styleCapsuleButton(
            pauseResumeBtn,
            if (paused) "Resume" else "Pause",
            COLOR_PRIMARY,
            COLOR_ELEVATED,
            COLOR_BORDER
        )
        styleCapsuleButton(
            interruptBtn,
            "Interrupt",
            COLOR_WARNING,
            COLOR_ELEVATED,
            APPROVAL_BORDER
        )
        styleCapsuleButton(
            muteBtn,
            if (model.isMuted) "Unmute" else "Mute",
            if (model.isMuted) COLOR_ERROR else COLOR_PRIMARY,
            COLOR_ELEVATED,
            if (model.isMuted) ERROR_BORDER else COLOR_BORDER
        )
        styleCapsuleButton(
            stopBtn,
            "Stop",
            COLOR_ERROR,
            COLOR_ELEVATED,
            ERROR_BORDER
        )

        applyExpandedVisibility(model.expanded)
    }

    private fun activeStepDescription(model: OverlayUiModel): String? {
        val idx = model.activeStepIndex
        if (idx != null && idx in model.planSteps.indices) return model.planSteps[idx].description
        return model.planSteps.firstOrNull { it.status == "in_progress" }?.description
    }

    private fun applyExpandedVisibility(expanded: Boolean) {
        val section = expandedSection ?: return
        val target = if (expanded) View.VISIBLE else View.GONE
        if (section.visibility == target) return
        val root = capsuleView
        if (root != null && root.isAttachedToWindow && animationsEnabled()) {
            runCatching {
                TransitionManager.beginDelayedTransition(root, AutoTransition().setDuration(160))
            }
        }
        section.visibility = target
    }

    private fun applyExpandedLayoutWidth(expanded: Boolean) {
        val root = capsuleView ?: return
        val params = capsuleParams ?: return
        val targetWidth = if (expanded) expandedCapsuleWidthPx() else WindowManager.LayoutParams.WRAP_CONTENT
        if (params.width != targetWidth) {
            params.width = targetWidth
            runCatching { windowManager.updateViewLayout(root, params) }
            root.post {
                if (capsuleView === root) applyCapsuleBounds(persist = false)
            }
        }
    }

    private fun applyCapsuleBounds(persist: Boolean) {
        val root = capsuleView ?: return
        val params = capsuleParams ?: return
        if (root.width <= 0 || root.height <= 0) return
        val (sw, sh) = screenSizePx()
        val marginX = dp(8)
        val minY = dp(28)
        val bottomReserve = dp(56)
        val maxX = (sw - root.width - marginX).coerceAtLeast(marginX)
        val maxY = (sh - root.height - bottomReserve).coerceAtLeast(minY)
        val clampedX = params.x.coerceIn(marginX, maxX)
        val clampedY = params.y.coerceIn(minY, maxY)
        if (clampedX != params.x || clampedY != params.y) {
            params.x = clampedX
            params.y = clampedY
            runCatching { windowManager.updateViewLayout(root, params) }
        }
        if (persist) {
            prefs.edit()
                .putInt(KEY_X, params.x)
                .putInt(KEY_Y, params.y)
                .apply()
        }
    }

    private fun syncDotPulse(active: Boolean) {
        val dot = stateDotView ?: return
        if (!active || !animationsEnabled()) {
            pulseAnimator?.cancel()
            pulseAnimator = null
            dot.alpha = 1f
            return
        }
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.35f, 1f).apply {
            duration = 1400L
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun animationsEnabled(): Boolean = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) > 0f
    }.getOrDefault(true)

    private fun screenSizePx(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun expandedCapsuleWidthPx(): Int {
        val (sw, _) = screenSizePx()
        return min(sw - dp(24), dp(360)).coerceAtLeast(dp(220))
    }

    private fun makeCapsuleButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isClickable = true
            isFocusable = false
            setOnClickListener { onClick() }
            styleCapsuleButton(this, label, COLOR_PRIMARY, COLOR_ELEVATED, COLOR_BORDER)
        }
    }

    private fun styleCapsuleButton(
        button: TextView?,
        label: String,
        textColor: Int,
        backgroundColor: Int,
        borderColor: Int
    ) {
        val view = button ?: return
        view.text = label
        view.setTextColor(textColor)
        view.background = roundedBg(backgroundColor, 6, 1, borderColor)
        view.setPadding(dp(8), dp(8), dp(8), dp(8))
        view.contentDescription = label
    }

    private fun roundedBg(
        color: Int,
        radiusDp: Int,
        strokeWidthDp: Int = 0,
        strokeColor: Int = 0
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeWidthDp > 0) setStroke(dp(strokeWidthDp), strokeColor)
    }

    private fun circleDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private class CapsuleChevronView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_SECONDARY
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private var pointsUp = false
        private val density = resources.displayMetrics.density

        fun setPointsUp(up: Boolean) {
            if (pointsUp != up) {
                pointsUp = up
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.strokeWidth = 1.6f * density
            val cx = width / 2f
            val cy = height / 2f
            val halfW = 4f * density
            val halfH = 2.5f * density
            if (pointsUp) {
                canvas.drawLine(cx - halfW, cy + halfH, cx, cy - halfH, paint)
                canvas.drawLine(cx, cy - halfH, cx + halfW, cy + halfH, paint)
            } else {
                canvas.drawLine(cx - halfW, cy - halfH, cx, cy + halfH, paint)
                canvas.drawLine(cx, cy + halfH, cx + halfW, cy - halfH, paint)
            }
        }
    }

    private companion object {
        const val PREFS_NAME = "phonedex_overlay_prefs"
        const val KEY_X = "capsule_x"
        const val KEY_Y = "capsule_y"

        val CAPSULE_BG = 0xF5191B17.toInt()
        val COLOR_ELEVATED = 0xFF22241F.toInt()
        val COLOR_INSET = 0xFF141612.toInt()
        val COLOR_BORDER = 0xFF35382F.toInt()
        val COLOR_PRIMARY = 0xFFF0F0E8.toInt()
        val COLOR_SECONDARY = 0xFFA1A398.toInt()
        val COLOR_MUTED = 0xFF70736A.toInt()
        val COLOR_ACCENT = 0xFFC4F36B.toInt()
        val COLOR_ON_ACCENT = 0xFF14170F.toInt()
        val COLOR_WARNING = 0xFFD9AE63.toInt()
        val COLOR_ERROR = 0xFFE08A76.toInt()
        val COLOR_SUCCESS = 0xFFA9D47A.toInt()
        val APPROVAL_BG = 0x26D9AE63
        val APPROVAL_BORDER = 0x99D9AE63.toInt()
        val ERROR_BORDER = 0x99E08A76.toInt()
    }
}
