package com.sahl.gallery

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.roundToInt

class FastDateScrubberView(context: Context) : View(context) {
    var onScrubFraction: ((fraction: Float) -> Unit)? = null
    var label: String = ""
        set(value) {
            field = value
            invalidate()
        }

    private var dragging = false
    private var thumbFraction = 0f
    private var pointerId = -1
    private var downY = 0f
    private var thumbGrabOffset = 0f

    private val dp = resources.displayMetrics.density
    val gutterWidth = (18f * dp).roundToInt()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val padY = 16f * dp
    private val thumbWidth = 8f * dp
    private val thumbHeight = 36f * dp
    private val thumbTravel: Float
        get() = (height - 2f * padY - thumbHeight).coerceAtLeast(1f)
    private val thumbTop: Float
        get() = padY + thumbFraction * thumbTravel
    private val trackX: Float
        get() = if (isRtlLayout()) gutterWidth / 2f else width - gutterWidth / 2f

    private val hideThumb = Runnable { visibility = INVISIBLE }

    var available = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                revealThumb()
            } else {
                removeCallbacks(hideThumb)
                stopTracking()
                visibility = GONE
            }
        }

    init {
        visibility = GONE
    }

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
        if (available && pointerId == -1) {
            thumbFraction = fraction.coerceIn(0f, 1f)
            revealThumb()
            invalidate()
        }
    }

    private fun revealThumb() {
        visibility = VISIBLE
        removeCallbacks(hideThumb)
        postDelayed(hideThumb, 1500L)
    }

    private fun isRtlLayout(): Boolean = layoutDirection == View.LAYOUT_DIRECTION_RTL

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val rtl = isRtlLayout()
        val trackW = 4f * dp
        val thumbY = thumbTop
        rect.set(trackX - trackW / 2f, padY, trackX + trackW / 2f, h - padY)
        canvas.drawRoundRect(rect, trackW / 2f, trackW / 2f, trackPaint)

        rect.set(trackX - thumbWidth / 2f, thumbY, trackX + thumbWidth / 2f, thumbY + thumbHeight)
        canvas.drawRoundRect(rect, thumbWidth / 2f, thumbWidth / 2f, thumbPaint)

        if (dragging && label.isNotEmpty()) {
            val tw = textPaint.measureText(label)
            val bw = tw + 28f * dp
            val bh = 34f * dp
            val bx = if (rtl) {
                (trackX + 16f * dp).coerceAtMost((w - bw - 4f * dp).coerceAtLeast(4f * dp))
            } else {
                (trackX - 16f * dp - bw).coerceAtLeast(4f * dp)
            }
            val by = (thumbY + thumbHeight / 2f - bh / 2f).coerceIn(4f * dp, (h - bh - 4f * dp).coerceAtLeast(4f * dp))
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
        if (!available || visibility != VISIBLE) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val withinThumb = abs(event.x - trackX) <= thumbWidth / 2f + 2f * dp &&
                    event.y >= thumbTop && event.y <= thumbTop + thumbHeight
                if (!withinThumb) return false
                pointerId = event.getPointerId(0)
                downY = event.y
                thumbGrabOffset = downY - thumbTop
                removeCallbacks(hideThumb)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index < 0) return false
                val y = event.getY(index)
                if (!dragging && abs(y - downY) <= touchSlop) return true
                dragging = true
                thumbFraction = ((y - thumbGrabOffset - padY) / thumbTravel).coerceIn(0f, 1f)
                onScrubFraction?.invoke(thumbFraction)
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == pointerId) finishTouch()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pointerId != -1) finishTouch()
            }
        }
        return true
    }

    private fun finishTouch() {
        stopTracking()
        revealThumb()
        invalidate()
    }

    private fun stopTracking() {
        if (pointerId != -1) parent?.requestDisallowInterceptTouchEvent(false)
        pointerId = -1
        dragging = false
        label = ""
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hideThumb)
        stopTracking()
        if (available) visibility = INVISIBLE
        super.onDetachedFromWindow()
    }
}
