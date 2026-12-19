package com.phonedex.agent.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.phonedex.agent.MainActivity
import com.phonedex.agent.core.ConfirmationRequestDto
import com.phonedex.agent.core.VisualAnnotationDto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val errorText: String? = null
)

/**
 * Manages the Skydive-inspired floating activity capsule and non-touchable visual annotation layer
 * via Android WindowManager when SYSTEM_ALERT_WINDOW is granted, with automatic in-app fallback.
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
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var annotationView: OverlayAnnotationView? = null
    private var capsuleView: LinearLayout? = null
    private var statePillView: TextView? = null
    private var taskTitleView: TextView? = null
    private var actionSubtitleView: TextView? = null
    private var approvalPanel: LinearLayout? = null
    private var approvalDetailView: TextView? = null
    private var pauseResumeBtn: Button? = null
    private var muteBtn: Button? = null
    private var controlsListener: ControlsListener? = null
    private var clearAnnotationsRunnable: Runnable? = null
    private var appInForeground = false

    private val _uiModel = MutableStateFlow(OverlayUiModel())
    val uiModel: StateFlow<OverlayUiModel> = _uiModel.asStateFlow()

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
            } else if (_uiModel.value.visible && _uiModel.value.usingSystemOverlay) {
                attachWindowViews()
                renderCapsule(_uiModel.value)
            }
        }
    }

    fun showSessionOverlay() {
        mainHandler.post {
            val hasPerm = Settings.canDrawOverlays(context)
            _uiModel.value = _uiModel.value.copy(
                visible = true,
                usingSystemOverlay = hasPerm
            )
            if (hasPerm && !appInForeground) {
                attachWindowViews()
                renderCapsule(_uiModel.value)
            } else if (hasPerm) {
                attachAnnotationViewOnly()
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
        errorText: String?
    ) {
        mainHandler.post {
            val next = _uiModel.value.copy(
                usingSystemOverlay = Settings.canDrawOverlays(context),
                state = state,
                currentTask = task,
                currentAction = action,
                transcriptSnippet = transcript,
                isMuted = isMuted,
                pendingApproval = pendingApproval,
                errorText = errorText
            )
            _uiModel.value = next
            if (next.visible && next.usingSystemOverlay) {
                if (!appInForeground) {
                    attachWindowViews()
                    renderCapsule(next)
                } else {
                    attachAnnotationViewOnly()
                    detachCapsuleView()
                }
            }
        }
    }

    fun showAnnotations(items: List<VisualAnnotationDto>, enabled: Boolean) {
        mainHandler.post {
            clearAnnotationsRunnable?.let { mainHandler.removeCallbacks(it) }
            val list = if (enabled) items else emptyList()
            _uiModel.value = _uiModel.value.copy(annotations = list)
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

    private fun attachAnnotationViewOnly() {
        if (annotationView != null) return
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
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
        }
    }

    private fun attachWindowViews() {
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        attachAnnotationViewOnly()

        if (capsuleView == null) {
            val root = buildCapsuleView()
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(24)
            }
            runCatching {
                windowManager.addView(root, params)
                capsuleView = root
            }
        }
    }

    private fun detachCapsuleView() {
        capsuleView?.let { runCatching { windowManager.removeView(it) } }
        capsuleView = null
    }

    private fun detachWindowViews() {
        annotationView?.let { runCatching { windowManager.removeView(it) } }
        annotationView = null
        detachCapsuleView()
    }

    private fun buildCapsuleView(): LinearLayout {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            val marginLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(14), 0, dp(14), 0)
            }
            layoutParams = marginLp
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB0D131C"))
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.parseColor("#5538BDF8"))
            }
            elevation = 16f
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val pill = TextView(context).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#0B1017"))
            setPadding(dp(8), dp(3), dp(8), dp(3))
            isSingleLine = true
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#38BDF8"))
                cornerRadius = dp(12).toFloat()
            }
        }
        statePillView = pill

        val title = TextView(context).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#F1F5F9"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        taskTitleView = title

        val expandBtn = makeMiniButton("Open", "#1E293B", "#E2E8F0") {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.startActivity(intent)
        }

        headerRow.addView(pill)
        headerRow.addView(title)
        headerRow.addView(expandBtn)
        container.addView(headerRow)

        val actionSub = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, dp(4))
        }
        actionSubtitleView = actionSub
        container.addView(actionSub)

        // Approval confirmation panel
        val appPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E1B2E"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
        }
        val appDetail = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#FEF3C7"))
            setPadding(0, 0, 0, dp(8))
        }
        approvalDetailView = appDetail
        appPanel.addView(appDetail)

        val approveRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val approveBtn = makeMiniButton("Approve", "#10B981", "#062019") {
            _uiModel.value.pendingApproval?.let { req ->
                controlsListener?.onApprovalDecision(req.requestId, true)
            }
        }
        val rejectBtn = makeMiniButton("Reject", "#EF4444", "#FFFFFF") {
            _uiModel.value.pendingApproval?.let { req ->
                controlsListener?.onApprovalDecision(req.requestId, false)
            }
        }
        approveRow.addView(approveBtn)
        approveRow.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
        approveRow.addView(rejectBtn)
        appPanel.addView(approveRow)
        approvalPanel = appPanel
        container.addView(appPanel)

        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        val pauseBtn = makeMiniButton("Pause", "#1E293B", "#E2E8F0") {
            if (_uiModel.value.state == "paused") {
                controlsListener?.onResumeClicked()
            } else {
                controlsListener?.onPauseClicked()
            }
        }
        pauseResumeBtn = pauseBtn

        val mBtn = makeMiniButton("Mute", "#1E293B", "#E2E8F0") {
            controlsListener?.onToggleMuteClicked()
        }
        muteBtn = mBtn

        val stopBtn = makeMiniButton("Stop", "#7F1D1D", "#FECACA") {
            controlsListener?.onStopClicked()
        }

        controlsRow.addView(pauseBtn)
        controlsRow.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
        controlsRow.addView(mBtn)
        controlsRow.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
        controlsRow.addView(stopBtn)
        container.addView(controlsRow)

        return container
    }

    private fun renderCapsule(model: OverlayUiModel) {
        val stateLabel = model.state.replace('_', ' ').uppercase()
        statePillView?.text = stateLabel
        val pillColor = when (model.state) {
            "listening", "wake_listening" -> "#2DD4BF"
            "thinking" -> "#38BDF8"
            "executing" -> "#60A5FA"
            "awaiting_approval" -> "#FBBF24"
            "paused" -> "#94A3B8"
            "completed" -> "#34D399"
            "error" -> "#F87171"
            else -> "#64748B"
        }
        (statePillView?.background as? GradientDrawable)?.setColor(Color.parseColor(pillColor))

        taskTitleView?.text = model.currentTask ?: "PhoneDex Ready"
        actionSubtitleView?.text = model.errorText
            ?: model.currentAction
            ?: model.transcriptSnippet
            ?: "Say \"Hey Phone\" or tap mic to speak"

        pauseResumeBtn?.text = if (model.state == "paused") "Resume" else "Pause"
        muteBtn?.text = if (model.isMuted) "Unmute" else "Mute"

        val req = model.pendingApproval
        if (req != null) {
            approvalPanel?.visibility = View.VISIBLE
            approvalDetailView?.text = buildString {
                append(req.actionSummary)
                req.recipient?.let { append("\nRecipient: $it") }
                req.messagePreview?.let { append("\nMessage: \"$it\"") }
            }
        } else {
            approvalPanel?.visibility = View.GONE
        }
    }

    private fun makeMiniButton(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(12), dp(4), dp(12), dp(4))
            minHeight = 0
            minimumHeight = dp(32)
            minWidth = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
