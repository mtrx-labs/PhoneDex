package com.phonedex.agent.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.phonedex.agent.core.VisualAnnotationDto

/**
 * Lightweight, non-touchable canvas layer drawing precise, unobtrusive annotations over the
 * target screen: thin signal-lime outlines for the selected/active target, small tap markers,
 * minimal action labels, and a distinct restrained treatment for completed interactions.
 * The underlying app remains fully readable.
 */
class OverlayAnnotationView(context: Context) : View(context) {

    private var annotations: List<VisualAnnotationDto> = emptyList()
    private val density = resources.displayMetrics.density

    private val accent = Color.parseColor("#C4F36B")
    private val accentAlphaFill = Color.parseColor("#14C4F36B")
    private val completed = Color.parseColor("#A9D47A")
    private val completedAlphaFill = Color.parseColor("#10A9D47A")
    private val labelBg = Color.parseColor("#F2111310")
    private val labelBorder = Color.parseColor("#99C4F36B")
    private val labelText = Color.parseColor("#F0F0E8")
    private val completedBorder = Color.parseColor("#80A9D47A")
    private val warning = Color.parseColor("#D9AE63")

    private val selectedStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val selectedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentAlphaFill
        style = Paint.Style.FILL
    }
    private val completedStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = completed
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val completedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = completedAlphaFill
        style = Paint.Style.FILL
    }
    private val executingStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val tapRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        alpha = 220
    }
    private val tapDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.FILL
    }
    private val markerDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.FILL
    }
    private val scrollStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
        alpha = 210
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = labelBg
        style = Paint.Style.FILL
    }
    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = labelBorder
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = labelText
        textSize = 10f * density
        isFakeBoldText = false
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun updateAnnotations(items: List<VisualAnnotationDto>) {
        annotations = items
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (annotations.isEmpty() || width == 0 || height == 0) return
        val corner = 4f * density

        for (item in annotations) {
            when (item.kind) {
                "target_element" -> {
                    item.bounds?.let { b ->
                        val rect = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                        if (rect.width() <= 0f || rect.height() <= 0f) return@let
                        canvas.drawRoundRect(rect, corner, corner, selectedFill)
                        canvas.drawRoundRect(rect, corner, corner, selectedStroke)
                        // Small corner target marker keeps the frame readable without heavy chrome.
                        canvas.drawCircle(rect.left, rect.top, 2.5f * density, markerDot)
                        drawLabelPill(canvas, item.label, rect.left, rect.top - 4f * density)
                    }
                }
                "active_input" -> {
                    item.bounds?.let { b ->
                        val rect = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                        if (rect.width() <= 0f || rect.height() <= 0f) return@let
                        canvas.drawRoundRect(rect, corner, corner, selectedFill)
                        canvas.drawRoundRect(rect, corner, corner, executingStroke)
                        canvas.drawCircle(rect.left, rect.top, 2.5f * density, markerDot)
                        drawLabelPill(
                            canvas,
                            item.label.ifBlank { "Typing" },
                            rect.left,
                            rect.top - 4f * density
                        )
                    }
                }
                "completed_highlight" -> {
                    item.bounds?.let { b ->
                        val rect = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                        if (rect.width() <= 0f || rect.height() <= 0f) return@let
                        // Completed uses a restrained green dashed outline, visually distinct from
                        // the lime selected/executing treatment and without a fill wash.
                        canvas.drawRoundRect(rect, corner, corner, completedStroke)
                        if (item.label.isNotBlank()) {
                            drawLabelPill(canvas, item.label, rect.left, rect.top - 4f * density, completed = true)
                        }
                    }
                }
                "tap_point" -> {
                    val cx = (item.x ?: 0).toFloat()
                    val cy = (item.y ?: 0).toFloat()
                    canvas.drawCircle(cx, cy, 10f * density, tapRing)
                    canvas.drawCircle(cx, cy, 3f * density, tapDot)
                    if (item.label.isNotBlank()) {
                        drawLabelPill(canvas, item.label, cx + 12f * density, cy - 10f * density)
                    }
                }
                "scroll_indicator" -> {
                    val cx = item.bounds?.let { (it.left + it.right) / 2f } ?: (width / 2f)
                    val cy = item.bounds?.let { (it.top + it.bottom) / 2f } ?: (height / 2f)
                    val delta = 28f * density
                    val arrow = 4f * density
                    when (item.direction) {
                        "down" -> {
                            canvas.drawLine(cx, cy - delta, cx, cy + delta, scrollStroke)
                            canvas.drawLine(cx, cy + delta, cx - arrow, cy + delta - arrow, scrollStroke)
                            canvas.drawLine(cx, cy + delta, cx + arrow, cy + delta - arrow, scrollStroke)
                        }
                        "up" -> {
                            canvas.drawLine(cx, cy + delta, cx, cy - delta, scrollStroke)
                            canvas.drawLine(cx, cy - delta, cx - arrow, cy - delta + arrow, scrollStroke)
                            canvas.drawLine(cx, cy - delta, cx + arrow, cy - delta + arrow, scrollStroke)
                        }
                        "right" -> {
                            canvas.drawLine(cx - delta, cy, cx + delta, cy, scrollStroke)
                            canvas.drawLine(cx + delta, cy, cx + delta - arrow, cy - arrow, scrollStroke)
                            canvas.drawLine(cx + delta, cy, cx + delta - arrow, cy + arrow, scrollStroke)
                        }
                        else -> {
                            canvas.drawLine(cx + delta, cy, cx - delta, cy, scrollStroke)
                            canvas.drawLine(cx - delta, cy, cx - delta + arrow, cy - arrow, scrollStroke)
                            canvas.drawLine(cx - delta, cy, cx - delta + arrow, cy + arrow, scrollStroke)
                        }
                    }
                    if (item.label.isNotBlank()) {
                        val label = if (item.direction.isNullOrBlank()) item.label else "${item.label} ${item.direction}"
                        drawLabelPill(canvas, label, cx - 18f * density, cy - delta - 10f * density)
                    }
                }
            }
        }
    }

    private fun drawLabelPill(
        canvas: Canvas,
        rawText: String,
        anchorX: Float,
        anchorBottomY: Float,
        completed: Boolean = false
    ) {
        val text = rawText.trim().replace('\n', ' ').take(28)
        if (text.isEmpty()) return
        val padH = 6f * density
        val padV = 3f * density
        val textH = labelTextPaint.textSize
        val textW = labelTextPaint.measureText(text)
        val pillH = textH + padV * 2
        val pillW = textW + padH * 2
        val margin = 4f * density
        val left = anchorX.coerceIn(margin, (width - pillW - margin).coerceAtLeast(margin))
        val top = (anchorBottomY - pillH).coerceIn(margin, (height - pillH - margin).coerceAtLeast(margin))
        val pillRect = RectF(left, top, left + pillW, top + pillH)
        val radius = 3f * density
        canvas.drawRoundRect(pillRect, radius, radius, labelBgPaint)
        labelBorderPaint.color = if (completed) completedBorder else labelBorder
        canvas.drawRoundRect(pillRect, radius, radius, labelBorderPaint)
        canvas.drawText(text, left + padH, top + padV - labelTextPaint.fontMetrics.ascent, labelTextPaint)
    }
}
