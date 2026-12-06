package com.sahl.gallery

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

class FastDateScrubberView(context: Context) : View(context) {
    var onScrubFraction: ((fraction: Float, dragging: Boolean) -> Unit)? = null
    var label: String = ""
        set(value) {
            field = value
            invalidate()
        }

    private var dragging = false
    private var thumbFraction = 0f

    private val dp = resources.displayMetrics.density
    private val handleTouchWidth = 40f * dp

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55888888
        style = Paint.Style.FILL
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = SahlUi.emerald(context)
        style = Paint.Style.FILL
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = SahlUi.emerald(context)
        alpha = 238
        style = Paint.Style.FILL
    }
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = SahlUi.gold(context)
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * dp
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * dp
        typeface = SahlUi.loadFont(context, bold = true)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    fun setThumbFraction(fraction: Float) {
        if (!dragging) {
            thumbFraction = fraction.coerceIn(0f, 1f)
            invalidate()
        }
    }

    private fun isRtlLayout(): Boolean = layoutDirection == View.LAYOUT_DIRECTION_RTL

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val rtl = isRtlLayout()
        val padY = 16f * dp
        val trackW = 4f * dp
        val thumbW = 8f * dp
        val thumbH = 36f * dp
        val usableH = (h - padY * 2f - thumbH).coerceAtLeast(1f)
        val thumbY = padY + thumbFraction * usableH

        val trackX = if (rtl) 10f * dp else w - 10f * dp
        rect.set(trackX - trackW / 2f, padY, trackX + trackW / 2f, h - padY)
        canvas.drawRoundRect(rect, trackW / 2f, trackW / 2f, trackPaint)

        rect.set(trackX - thumbW / 2f, thumbY, trackX + thumbW / 2f, thumbY + thumbH)
        canvas.drawRoundRect(rect, thumbW / 2f, thumbW / 2f, thumbPaint)

        if (dragging && label.isNotEmpty()) {
            val tw = textPaint.measureText(label)
            val bw = tw + 28f * dp
            val bh = 34f * dp
            val bx = if (rtl) {
                (trackX + 16f * dp).coerceAtMost((w - bw - 4f * dp).coerceAtLeast(4f * dp))
            } else {
                (trackX - 16f * dp - bw).coerceAtLeast(4f * dp)
            }
            val by = (thumbY + thumbH / 2f - bh / 2f).coerceIn(4f * dp, (h - bh - 4f * dp).coerceAtLeast(4f * dp))
            rect.set(bx, by, bx + bw, by + bh)
            canvas.drawRoundRect(rect, bh / 2f, bh / 2f, bubblePaint)
            canvas.drawRoundRect(rect, bh / 2f, bh / 2f, bubbleStrokePaint)
            val fm = textPaint.fontMetrics
            val ty = rect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, rect.centerX(), ty, textPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val padY = 16f * dp
        val usableH = (height - padY * 2f).coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val rtl = isRtlLayout()
                val inHandle = if (rtl) {
                    event.x <= handleTouchWidth
                } else {
                    event.x >= width - handleTouchWidth
                }
                if (!inHandle) return false
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                thumbFraction = ((event.y - padY) / usableH).coerceIn(0f, 1f)
                onScrubFraction?.invoke(thumbFraction, true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                thumbFraction = ((event.y - padY) / usableH).coerceIn(0f, 1f)
                onScrubFraction?.invoke(thumbFraction, true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onScrubFraction?.invoke(thumbFraction, false)
                invalidate()
                return true
            }
        }
        return false
    }
}
