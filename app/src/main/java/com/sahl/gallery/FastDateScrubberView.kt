package com.sahl.gallery

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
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
    val gutterWidth = (22f * dp).roundToInt()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val padY = 16f * dp
    private val thumbWidth = 7f * dp
    private val thumbHeight = 48f * dp
    private val thumbTravel: Float
        get() = (height - 2f * padY - thumbHeight).coerceAtLeast(1f)
    private val thumbTop: Float
        get() = padY + thumbFraction * thumbTravel
    private val trackX: Float
        get() = if (isRtlLayout()) gutterWidth / 2f else width - gutterWidth / 2f

    private val dimThumb = Runnable {
        if (available && pointerId == -1) {
            animate().alpha(IDLE_ALPHA).setDuration(220L).start()
        }
    }

    var available = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                visibility = VISIBLE
                revealThumb()
                updateGestureExclusion()
            } else {
                removeCallbacks(dimThumb)
                animate().cancel()
                stopTracking()
                visibility = GONE
                clearGestureExclusion()
            }
        }

    init {
        visibility = GONE
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x44888888
        style = Paint.Style.FILL
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = SahlUi.emerald(context)
        style = Paint.Style.FILL
    }
    private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = SahlUi.gold(context)
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * dp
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
    private val exclusionRect = Rect()

    fun setThumbFraction(fraction: Float) {
        if (available && pointerId == -1) {
            thumbFraction = fraction.coerceIn(0f, 1f)
            revealThumb()
            updateGestureExclusion()
            invalidate()
        }
    }

    private fun revealThumb() {
        visibility = VISIBLE
        animate().cancel()
        alpha = 1f
        removeCallbacks(dimThumb)
        postDelayed(dimThumb, 1800L)
    }

    private fun isRtlLayout(): Boolean = layoutDirection == View.LAYOUT_DIRECTION_RTL

    private fun updateGestureExclusion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (!available || width <= 0 || height <= 0) {
            clearGestureExclusion()
            return
        }
        val stripW = (gutterWidth + (16f * dp).roundToInt()).coerceAtMost(width)
        val bandHalf = (64f * dp).roundToInt()
        val cy = (thumbTop + thumbHeight / 2f).roundToInt()
        val top = (cy - bandHalf).coerceIn(0, height)
        val bottom = (cy + bandHalf).coerceIn(top, height)
        if (isRtlLayout()) {
            exclusionRect.set(0, top, stripW, bottom)
        } else {
            exclusionRect.set((width - stripW).coerceAtLeast(0), top, width, bottom)
        }
        systemGestureExclusionRects = listOf(exclusionRect)
    }

    private fun clearGestureExclusion() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            systemGestureExclusionRects = emptyList()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGestureExclusion()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val rtl = isRtlLayout()
        val trackW = 3.5f * dp
        val thumbY = thumbTop
        rect.set(trackX - trackW / 2f, padY, trackX + trackW / 2f, h - padY)
        canvas.drawRoundRect(rect, trackW / 2f, trackW / 2f, trackPaint)

        val drawThumbW = if (dragging) thumbWidth + 2f * dp else thumbWidth
        rect.set(trackX - drawThumbW / 2f, thumbY, trackX + drawThumbW / 2f, thumbY + thumbHeight)
        canvas.drawRoundRect(rect, drawThumbW / 2f, drawThumbW / 2f, thumbPaint)
        canvas.drawRoundRect(rect, drawThumbW / 2f, drawThumbW / 2f, thumbStrokePaint)

        if (dragging && label.isNotEmpty()) {
            val tw = textPaint.measureText(label)
            val bw = tw + 28f * dp
            val bh = 34f * dp
            val bx = if (rtl) {
                (trackX + 18f * dp).coerceAtMost((w - bw - 4f * dp).coerceAtLeast(4f * dp))
            } else {
                (trackX - 18f * dp - bw).coerceAtLeast(4f * dp)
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
                val rtl = isRtlLayout()
                val inStripX = if (rtl) {
                    event.x <= gutterWidth + 8f * dp
                } else {
                    event.x >= width - gutterWidth - 8f * dp
                }
                val yPad = 18f * dp
                val withinThumb = inStripX &&
                    event.y >= thumbTop - yPad && event.y <= thumbTop + thumbHeight + yPad
                if (!withinThumb) return false
                pointerId = event.getPointerId(0)
                downY = event.y
                thumbGrabOffset = (downY - thumbTop).coerceIn(0f, thumbHeight)
                removeCallbacks(dimThumb)
                animate().cancel()
                alpha = 1f
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index < 0) return false
                val y = event.getY(index)
                if (!dragging && abs(y - downY) <= touchSlop / 2f) return true
                dragging = true
                thumbFraction = ((y - thumbGrabOffset - padY) / thumbTravel).coerceIn(0f, 1f)
                onScrubFraction?.invoke(thumbFraction)
                updateGestureExclusion()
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
        updateGestureExclusion()
        invalidate()
    }

    private fun stopTracking() {
        if (pointerId != -1) parent?.requestDisallowInterceptTouchEvent(false)
        pointerId = -1
        dragging = false
        label = ""
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(dimThumb)
        animate().cancel()
        stopTracking()
        clearGestureExclusion()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val IDLE_ALPHA = 0.42f
    }
}
