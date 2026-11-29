package com.sahl.gallery

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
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
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55888888
        style = Paint.Style.FILL
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0E6B4E")
        style = Paint.Style.FILL
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EE0E6B4E")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * dp
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    fun setThumbFraction(fraction: Float) {
        if (!dragging) {
            thumbFraction = fraction.coerceIn(0f, 1f)
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padY = 16f * dp
        val trackW = 4f * dp
        val thumbW = 8f * dp
        val thumbH = 36f * dp
        val usableH = (h - padY * 2f - thumbH).coerceAtLeast(1f)
        val thumbY = padY + thumbFraction * usableH

        val trackX = w - 10f * dp
        rect.set(trackX - trackW / 2f, padY, trackX + trackW / 2f, h - padY)
        canvas.drawRoundRect(rect, trackW / 2f, trackW / 2f, trackPaint)

        rect.set(trackX - thumbW / 2f, thumbY, trackX + thumbW / 2f, thumbY + thumbH)
        canvas.drawRoundRect(rect, thumbW / 2f, thumbW / 2f, thumbPaint)

        if (dragging && label.isNotEmpty()) {
            val tw = textPaint.measureText(label)
            val bw = tw + 26f * dp
            val bh = 32f * dp
            val bx = (trackX - 16f * dp - bw).coerceAtLeast(4f * dp)
            val by = (thumbY + thumbH / 2f - bh / 2f).coerceIn(4f * dp, h - bh - 4f * dp)
            rect.set(bx, by, bx + bw, by + bh)
            canvas.drawRoundRect(rect, bh / 2f, bh / 2f, bubblePaint)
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
                if (event.x < width - 40f * dp) return false
                dragging = true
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
                onScrubFraction?.invoke(thumbFraction, false)
                invalidate()
                return true
            }
        }
        return false
    }
}
