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
 * Lightweight, non-touchable canvas layer drawing visual annotations over the target screen:
 * - Target element bounding frame + label pill
 * - Tap point crosshair & ring
 * - Active input highlight
 * - Scroll direction indicator
 * - Completed interaction confirmation flash
 */
class OverlayAnnotationView(context: Context) : View(context) {

    private var annotations: List<VisualAnnotationDto> = emptyList()

    private val targetBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val targetFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A38BDF8")
        style = Paint.Style.FILL
    }

    private val activeInputPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2DD4BF")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val completedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#34D399")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val tapRingOuter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val tapDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.FILL
    }

    private val scrollLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FBBF24")
        style = Paint.Style.STROKE
        strokeWidth = 6f
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E60F172A")
        style = Paint.Style.FILL
    }

    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8FAFC")
        textSize = 32f
        isFakeBoldText = true
    }

    fun updateAnnotations(items: List<VisualAnnotationDto>) {
        annotations = items
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (annotations.isEmpty()) return

        for (item in annotations) {
            when (item.kind) {
                "target_element" -> {
                    item.bounds?.let { b ->
                        val rect = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                        canvas.drawRoundRect(rect, 18f, 18f, targetFillPaint)
                        canvas.drawRoundRect(rect, 18f, 18f, targetBoxPaint)
                        drawLabelPill(canvas, item.label, rect.left, (rect.top - 14f).coerceAtLeast(48f))
                    }
                }
                "active_input" -> {
                    item.bounds?.let { b ->
                        val rect = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                        canvas.drawRoundRect(rect, 18f, 18f, activeInputPaint)
                        drawLabelPill(canvas, item.label.ifBlank { "Typing" }, rect.left, (rect.top - 14f).coerceAtLeast(48f))
                    }
                }
                "completed_highlight" -> {
                    item.bounds?.let { b ->
                        val rect = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
                        canvas.drawRoundRect(rect, 18f, 18f, completedPaint)
                    }
                }
                "tap_point" -> {
                    val cx = (item.x ?: 0).toFloat()
                    val cy = (item.y ?: 0).toFloat()
                    canvas.drawCircle(cx, cy, 34f, tapRingOuter)
                    canvas.drawCircle(cx, cy, 12f, tapDot)
                }
                "scroll_indicator" -> {
                    val cx = item.bounds?.let { (it.left + it.right) / 2f } ?: (width / 2f)
                    val cy = item.bounds?.let { (it.top + it.bottom) / 2f } ?: (height / 2f)
                    val delta = 160f
                    when (item.direction) {
                        "down" -> canvas.drawLine(cx, cy + delta, cx, cy - delta, scrollLinePaint)
                        "up" -> canvas.drawLine(cx, cy - delta, cx, cy + delta, scrollLinePaint)
                        "right" -> canvas.drawLine(cx + delta, cy, cx - delta, cy, scrollLinePaint)
                        else -> canvas.drawLine(cx - delta, cy, cx + delta, cy, scrollLinePaint)
                    }
                    drawLabelPill(canvas, "Scroll ${item.direction ?: ""}", cx - 90f, cy - delta - 20f)
                }
            }
        }
    }

    private fun drawLabelPill(canvas: Canvas, rawText: String, anchorX: Float, anchorBottomY: Float) {
        val text = rawText.trim().take(36)
        if (text.isEmpty()) return
        val padH = 18f
        val padV = 10f
        val textW = labelTextPaint.measureText(text)
        val left = anchorX.coerceIn(16f, (width - textW - padH * 2 - 16f).coerceAtLeast(16f))
        val top = (anchorBottomY - 42f - padV).coerceAtLeast(16f)
        val pillRect = RectF(left, top, left + textW + padH * 2, top + 42f + padV)
        canvas.drawRoundRect(pillRect, 20f, 20f, labelBgPaint)
        canvas.drawRoundRect(pillRect, 20f, 20f, labelBorderPaint)
        canvas.drawText(text, left + padH, top + 34f, labelTextPaint)
    }
}
