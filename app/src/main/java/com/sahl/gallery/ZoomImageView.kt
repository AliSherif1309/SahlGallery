package com.sahl.gallery

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class FitTransform(
    val scale: Float,
    val translateX: Float,
    val translateY: Float
)

internal object ZoomFitCalculator {
    fun computeFitCenter(
        viewWidth: Float,
        viewHeight: Float,
        drawableWidth: Float,
        drawableHeight: Float
    ): FitTransform? {
        if (viewWidth <= 0f || viewHeight <= 0f || drawableWidth <= 0f || drawableHeight <= 0f) {
            return null
        }
        val scale = minOf(viewWidth / drawableWidth, viewHeight / drawableHeight)
        val translateX = (viewWidth - drawableWidth * scale) / 2f
        val translateY = (viewHeight - drawableHeight * scale) / 2f
        return FitTransform(scale = scale, translateX = translateX, translateY = translateY)
    }

    fun shouldResetFit(
        prevDrawableWidth: Int,
        prevDrawableHeight: Int,
        newDrawableWidth: Int,
        newDrawableHeight: Int
    ): Boolean {
        return newDrawableWidth <= 0 ||
            newDrawableHeight <= 0 ||
            prevDrawableWidth != newDrawableWidth ||
            prevDrawableHeight != newDrawableHeight
    }

    fun constrainTranslation(
        tx: Float,
        ty: Float,
        contentWidth: Float,
        contentHeight: Float,
        viewWidth: Float,
        viewHeight: Float
    ): Pair<Float, Float> {
        val minX = if (contentWidth > viewWidth) viewWidth - contentWidth else (viewWidth - contentWidth) / 2f
        val maxX = if (contentWidth > viewWidth) 0f else (viewWidth - contentWidth) / 2f
        val minY = if (contentHeight > viewHeight) viewHeight - contentHeight else (viewHeight - contentHeight) / 2f
        val maxY = if (contentHeight > viewHeight) 0f else (viewHeight - contentHeight) / 2f
        return tx.coerceIn(minX, maxX) to ty.coerceIn(minY, maxY)
    }
}

/**
 * Smooth Matrix-backed zoomable ImageView with pinch-to-zoom,
 * double-tap zoom (1x <-> 2.5x), pan, and single-tap callback.
 */
class ZoomImageView(context: Context) : ImageView(context) {
    private val imgMatrix = Matrix()
    private val matrixValues = FloatArray(9)
    private var baseScale = 1f
    private var currentScale = 1f
    private val lastTouch = PointF()
    private var isDragging = false
    private var initialized = false
    private var lastDrawableWidth = 0
    private var lastDrawableHeight = 0
    private var zoomAnimator: ValueAnimator? = null
    private val scroller = OverScroller(context)
    private var lastFlingX = 0
    private var lastFlingY = 0
    private val flingRunnable = object : Runnable {
        override fun run() {
            if (scroller.computeScrollOffset()) {
                val curX = scroller.currX
                val curY = scroller.currY
                val dx = (curX - lastFlingX).toFloat()
                val dy = (curY - lastFlingY).toFloat()
                lastFlingX = curX
                lastFlingY = curY
                imgMatrix.postTranslate(dx, dy)
                constrainMatrix()
                imageMatrix = imgMatrix
                postOnAnimation(this)
            }
        }
    }

    var onSingleTap: (() -> Unit)? = null

    private fun cancelAnimations() {
        zoomAnimator?.cancel()
        zoomAnimator = null
        removeCallbacks(flingRunnable)
        if (!scroller.isFinished) scroller.forceFinished(true)
    }

    private fun animateZoomTo(targetScale: Float, focusX: Float, focusY: Float) {
        cancelAnimations()
        val startScale = currentScale
        val endScale = targetScale.coerceIn(1f, 5f)
        if (abs(endScale - startScale) < 0.01f) return
        val startMatrix = Matrix(imgMatrix)
        var prevScale = startScale
        zoomAnimator = ValueAnimator.ofFloat(startScale, endScale).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val value = anim.animatedValue as Float
                val step = value / prevScale
                prevScale = value
                currentScale = value
                imgMatrix.postScale(step, step, focusX, focusY)
                constrainMatrix()
                imageMatrix = imgMatrix
            }
            start()
        }
        // Keep reference unused warning away if needed
        startMatrix.reset()
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            cancelAnimations()
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val factor = detector.scaleFactor
            val target = (currentScale * factor).coerceIn(1f, 5f)
            val actualFactor = target / currentScale
            currentScale = target
            imgMatrix.postScale(actualFactor, actualFactor, detector.focusX, detector.focusY)
            constrainMatrix()
            imageMatrix = imgMatrix
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onSingleTap?.invoke()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val target = if (currentScale > 1.5f) 1f else 2.5f
            animateZoomTo(target, e.x, e.y)
            return true
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            if (!isZoomed()) return false
            val d = drawable ?: return false
            imgMatrix.getValues(matrixValues)
            val tx = matrixValues[Matrix.MTRANS_X].roundToInt()
            val ty = matrixValues[Matrix.MTRANS_Y].roundToInt()
            val totalScale = baseScale * currentScale
            val contentW = d.intrinsicWidth * totalScale
            val contentH = d.intrinsicHeight * totalScale
            val minX = if (contentW > width) (width - contentW).roundToInt() else tx
            val maxX = if (contentW > width) 0 else tx
            val minY = if (contentH > height) (height - contentH).roundToInt() else ty
            val maxY = if (contentH > height) 0 else ty
            lastFlingX = tx
            lastFlingY = ty
            scroller.fling(tx, ty, velocityX.roundToInt(), velocityY.roundToInt(), minX, maxX, minY, maxY)
            postOnAnimation(flingRunnable)
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
        initialized = true
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        if (initialized) {
            syncMatrixForDrawable(forceReset = true)
        }
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        if (initialized) {
            syncMatrixForDrawable(forceReset = false)
        }
    }

    private fun syncMatrixForDrawable(forceReset: Boolean) {
        val d = drawable
        if (d == null) {
            lastDrawableWidth = 0
            lastDrawableHeight = 0
            baseScale = 1f
            currentScale = 1f
            imgMatrix.reset()
            imageMatrix = imgMatrix
            return
        }
        val dw = d.intrinsicWidth
        val dh = d.intrinsicHeight
        if (forceReset || ZoomFitCalculator.shouldResetFit(lastDrawableWidth, lastDrawableHeight, dw, dh)) {
            lastDrawableWidth = dw
            lastDrawableHeight = dh
            fitToScreen()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitToScreen()
    }

    fun isZoomed(): Boolean = currentScale > 1.02f

    fun fitToScreen() {
        currentScale = 1f
        imgMatrix.reset()
        val d = drawable
        val fit = if (d != null) {
            ZoomFitCalculator.computeFitCenter(
                width.toFloat(),
                height.toFloat(),
                d.intrinsicWidth.toFloat(),
                d.intrinsicHeight.toFloat()
            )
        } else {
            null
        }
        if (fit != null) {
            baseScale = fit.scale
            imgMatrix.postScale(baseScale, baseScale)
            imgMatrix.postTranslate(fit.translateX, fit.translateY)
        } else {
            baseScale = 1f
        }
        imageMatrix = imgMatrix
    }

    private fun constrainMatrix() {
        val d = drawable ?: return
        imgMatrix.getValues(matrixValues)
        val tx = matrixValues[Matrix.MTRANS_X]
        val ty = matrixValues[Matrix.MTRANS_Y]
        val totalScale = baseScale * currentScale
        val contentW = d.intrinsicWidth * totalScale
        val contentH = d.intrinsicHeight * totalScale
        val (clampedX, clampedY) = ZoomFitCalculator.constrainTranslation(
            tx = tx,
            ty = ty,
            contentWidth = contentW,
            contentHeight = contentH,
            viewWidth = width.toFloat(),
            viewHeight = height.toFloat()
        )
        imgMatrix.postTranslate(clampedX - tx, clampedY - ty)
    }

    private fun canPanHorizontally(dx: Float): Boolean {
        val d = drawable ?: return false
        val totalScale = baseScale * currentScale
        val contentW = d.intrinsicWidth * totalScale
        if (contentW <= width + 1f) return false
        imgMatrix.getValues(matrixValues)
        val tx = matrixValues[Matrix.MTRANS_X]
        val minX = width - contentW
        val eps = 2f
        return if (dx > 0f) tx < -eps else tx > minX + eps
    }

    override fun onDetachedFromWindow() {
        cancelAnimations()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAnimations()
                lastTouch.set(event.x, event.y)
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(isZoomed())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && !scaleDetector.isInProgress && isZoomed() && event.pointerCount == 1) {
                    val dx = event.x - lastTouch.x
                    val dy = event.y - lastTouch.y
                    val allowParentSwipe = abs(dx) > abs(dy) && !canPanHorizontally(dx)
                    if (allowParentSwipe) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    } else {
                        imgMatrix.postTranslate(dx, dy)
                        constrainMatrix()
                        imageMatrix = imgMatrix
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    lastTouch.set(event.x, event.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }
        return true
    }
}
