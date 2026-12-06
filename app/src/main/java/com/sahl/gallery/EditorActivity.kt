package com.sahl.gallery

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

object PhotoEditorMath {
    fun buildColorMatrix(
        brightness: Float,
        contrast: Float,
        saturation: Float,
        warmth: Float
    ): ColorMatrix {
        val cm = ColorMatrix()
        val sat = ColorMatrix().apply { setSaturation(saturation) }
        cm.postConcat(sat)

        val translate = (-0.5f * contrast + 0.5f) * 255f + brightness
        val rScale = contrast * (1f + warmth * 0.35f)
        val gScale = contrast
        val bScale = contrast * (1f - warmth * 0.35f)

        val scaleMat = ColorMatrix(
            floatArrayOf(
                rScale, 0f, 0f, 0f, translate,
                0f, gScale, 0f, 0f, translate,
                0f, 0f, bScale, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        cm.postConcat(scaleMat)
        return cm
    }

    data class CropRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    fun computeCenteredCropRect(width: Int, height: Int, targetRatio: Float?): CropRect {
        if (targetRatio == null || targetRatio <= 0f || width <= 0 || height <= 0) {
            return CropRect(0, 0, width, height)
        }
        val currentRatio = width.toFloat() / height.toFloat()
        return if (currentRatio > targetRatio) {
            val newW = (height * targetRatio).toInt().coerceIn(1, width)
            val left = (width - newW) / 2
            CropRect(left, 0, left + newW, height)
        } else {
            val newH = (width / targetRatio).toInt().coerceIn(1, height)
            val top = (height - newH) / 2
            CropRect(0, top, width, top + newH)
        }
    }

    /**
     * Minimum scale factor >= 1.0 needed so a rotated WxH rectangle has no black corners
     * inside its original axis-aligned bounds.
     */
    fun computeStraightenScale(width: Int, height: Int, degrees: Float): Float {
        if (width <= 0 || height <= 0 || abs(degrees) < 0.01f) return 1f
        val rad = Math.toRadians(abs(degrees).toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val w = width.toFloat()
        val h = height.toFloat()
        val scaleX = (w * c + h * s) / w
        val scaleY = (w * s + h * c) / h
        return maxOf(scaleX, scaleY, 1f)
    }

    fun constrainCropRect(rect: RectF, aspectRatio: Float?, minSize: Float = 0.1f): RectF {
        val out = RectF(rect)
        if (out.width() < minSize) {
            val cx = out.centerX()
            out.left = (cx - minSize / 2f).coerceIn(0f, 1f - minSize)
            out.right = out.left + minSize
        }
        if (out.height() < minSize) {
            val cy = out.centerY()
            out.top = (cy - minSize / 2f).coerceIn(0f, 1f - minSize)
            out.bottom = out.top + minSize
        }
        out.left = out.left.coerceIn(0f, 1f - minSize)
        out.top = out.top.coerceIn(0f, 1f - minSize)
        out.right = out.right.coerceIn(out.left + minSize, 1f)
        out.bottom = out.bottom.coerceIn(out.top + minSize, 1f)

        if (aspectRatio != null && aspectRatio > 0f) {
            val cx = out.centerX()
            val cy = out.centerY()
            var w = out.width()
            var h = w / aspectRatio
            if (h > 1f) {
                h = 1f
                w = h * aspectRatio
            }
            if (w > 1f) {
                w = 1f
                h = w / aspectRatio
            }
            val halfW = w / 2f
            val halfH = h / 2f
            val finalCx = cx.coerceIn(halfW, 1f - halfW)
            val finalCy = cy.coerceIn(halfH, 1f - halfH)
            out.set(finalCx - halfW, finalCy - halfH, finalCx + halfW, finalCy + halfH)
        }
        return out
    }
}

enum class BrushMode { NONE, MOSAIC, PEN, ARROW, TEXT }

sealed class EditorAnnotation
data class EditorStroke(
    val isMosaic: Boolean,
    val color: Int,
    val radiusNorm: Float,
    val points: MutableList<PointF> = mutableListOf(),
    val isHighlighter: Boolean = false
) : EditorAnnotation()

data class ArrowStroke(
    val startNorm: PointF,
    var endNorm: PointF,
    val color: Int,
    val widthNorm: Float = 0.008f
) : EditorAnnotation()

data class TextCallout(
    val posNorm: PointF,
    val text: String,
    val color: Int,
    val sizeNorm: Float = 0.042f
) : EditorAnnotation()

/**
 * Interactive editor canvas supporting:
 *  - ColorMatrix preview + Straighten rotation preview
 *  - Before/After original comparison
 *  - Interactive free-drag crop box with corner/edge handles & rule-of-thirds grid
 *  - Mosaic/Blur, Pen/Highlighter (quadratic Bezier), Arrow, and Text Callout annotations
 */
class EditorCanvasView(context: Context) : View(context) {
    var bitmap: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }
    var originalBitmap: Bitmap? = null
    var showOriginal: Boolean = false
        set(value) {
            field = value
            invalidate()
        }
    var colorFilter: ColorMatrixColorFilter? = null
        set(value) {
            field = value
            invalidate()
        }
    var straightenDeg: Float = 0f
        set(value) {
            field = value
            invalidate()
        }
    var brushMode: BrushMode = BrushMode.NONE
    var penColor: Int = Color.parseColor("#E53935")
    var penWidthNorm: Float = 0.012f
    var isHighlighterMode: Boolean = false
    val annotations = mutableListOf<EditorAnnotation>()
    private val redoStack = mutableListOf<EditorAnnotation>()

    var isCropMode: Boolean = false
        set(value) {
            field = value
            invalidate()
        }
    var cropAspectRatio: Float? = null
    val cropRectNorm = RectF(0.05f, 0.05f, 0.95f, 0.95f)

    var onRequestTextCallout: ((posNorm: PointF) -> Unit)? = null
    var onCompareChanged: ((showingOriginal: Boolean) -> Unit)? = null
    var onAnnotationsChanged: (() -> Unit)? = null

    private val imgRect = RectF()
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val penPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val mosaicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val textBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA000000.toInt()
        style = Paint.Style.FILL
    }
    private val scrimPaint = Paint().apply { color = 0x99000000.toInt() }
    private val cropBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val cropGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private var activeStroke: EditorStroke? = null
    private var activeArrow: ArrowStroke? = null
    private var draggingText: TextCallout? = null
    private var cropDragHandle: Int = -1 // 0..3 corners, 4..7 edges, 8 move
    private var lastTouchNorm = PointF()

    fun addTextCallout(posNorm: PointF, text: String) {
        annotations.add(TextCallout(posNorm, text, penColor))
        redoStack.clear()
        onAnnotationsChanged?.invoke()
        invalidate()
    }

    fun canUndo(): Boolean = annotations.isNotEmpty()
    fun canRedo(): Boolean = redoStack.isNotEmpty()

    fun undo(): Boolean {
        if (annotations.isEmpty()) return false
        redoStack.add(annotations.removeAt(annotations.lastIndex))
        onAnnotationsChanged?.invoke()
        invalidate()
        return true
    }

    fun redo(): Boolean {
        if (redoStack.isEmpty()) return false
        annotations.add(redoStack.removeAt(redoStack.lastIndex))
        onAnnotationsChanged?.invoke()
        invalidate()
        return true
    }

    fun clearAnnotations() {
        annotations.clear()
        redoStack.clear()
        onAnnotationsChanged?.invoke()
        invalidate()
    }

    fun resetCropRect(ratio: Float?) {
        cropAspectRatio = ratio
        val bmp = bitmap ?: return
        if (ratio == null) {
            cropRectNorm.set(0.05f, 0.05f, 0.95f, 0.95f)
        } else {
            val viewRatio = ratio / (bmp.width.toFloat() / bmp.height.toFloat())
            val r = PhotoEditorMath.constrainCropRect(RectF(0.08f, 0.08f, 0.92f, 0.92f), viewRatio)
            cropRectNorm.set(r)
        }
        invalidate()
    }

    private fun updateImgRect(bmp: Bitmap) {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        val scale = minOf(vw / bmp.width, vh / bmp.height)
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val dx = (vw - dw) / 2f
        val dy = (vh - dh) / 2f
        imgRect.set(dx, dy, dx + dw, dy + dh)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = if (showOriginal) (originalBitmap ?: bitmap) else bitmap
        if (bmp == null || bmp.isRecycled) return
        updateImgRect(bmp)

        if (showOriginal) {
            bmpPaint.colorFilter = null
            canvas.drawBitmap(bmp, null, imgRect, bmpPaint)
            return
        }

        bmpPaint.colorFilter = colorFilter
        if (abs(straightenDeg) > 0.05f) {
            canvas.save()
            canvas.clipRect(imgRect)
            val s = PhotoEditorMath.computeStraightenScale(bmp.width, bmp.height, straightenDeg)
            val cx = imgRect.centerX()
            val cy = imgRect.centerY()
            canvas.rotate(straightenDeg, cx, cy)
            canvas.scale(s, s, cx, cy)
            canvas.drawBitmap(bmp, null, imgRect, bmpPaint)
            canvas.restore()
        } else {
            canvas.drawBitmap(bmp, null, imgRect, bmpPaint)
        }

        for (ann in annotations) {
            when (ann) {
                is EditorStroke -> if (ann.isMosaic) drawMosaicPreview(canvas, bmp, ann, imgRect, mosaicPaint) else drawPenStroke(canvas, ann, imgRect, penPaint)
                is ArrowStroke -> drawArrow(canvas, ann, imgRect, penPaint, arrowFillPaint)
                is TextCallout -> drawTextCallout(canvas, ann, imgRect, textPaint, textBgPaint)
            }
        }

        if (isCropMode) {
            drawCropOverlay(canvas)
        }
    }

    private fun drawCropOverlay(canvas: Canvas) {
        val l = imgRect.left + cropRectNorm.left * imgRect.width()
        val t = imgRect.top + cropRectNorm.top * imgRect.height()
        val r = imgRect.left + cropRectNorm.right * imgRect.width()
        val b = imgRect.top + cropRectNorm.bottom * imgRect.height()

        canvas.drawRect(imgRect.left, imgRect.top, imgRect.right, t, scrimPaint)
        canvas.drawRect(imgRect.left, b, imgRect.right, imgRect.bottom, scrimPaint)
        canvas.drawRect(imgRect.left, t, l, b, scrimPaint)
        canvas.drawRect(r, t, imgRect.right, b, scrimPaint)

        canvas.drawRect(l, t, r, b, cropBorderPaint)
        val w = r - l
        val h = b - t
        for (i in 1..2) {
            val x = l + w * i / 3f
            val y = t + h * i / 3f
            canvas.drawLine(x, t, x, b, cropGridPaint)
            canvas.drawLine(l, y, r, y, cropGridPaint)
        }
        val hr = 11f
        canvas.drawCircle(l, t, hr, handlePaint)
        canvas.drawCircle(r, t, hr, handlePaint)
        canvas.drawCircle(l, b, hr, handlePaint)
        canvas.drawCircle(r, b, hr, handlePaint)
    }

    /**
     * Deep-copy annotations on the UI thread so off-UI export never races with onDraw() or touch input.
     */
    fun snapshotAnnotations(): List<EditorAnnotation> = annotations.map { ann ->
        when (ann) {
            is EditorStroke -> EditorStroke(
                isMosaic = ann.isMosaic,
                color = ann.color,
                radiusNorm = ann.radiusNorm,
                points = ann.points.mapTo(ArrayList(ann.points.size)) { PointF(it.x, it.y) },
                isHighlighter = ann.isHighlighter
            )
            is ArrowStroke -> ArrowStroke(
                startNorm = PointF(ann.startNorm.x, ann.startNorm.y),
                endNorm = PointF(ann.endNorm.x, ann.endNorm.y),
                color = ann.color,
                widthNorm = ann.widthNorm
            )
            is TextCallout -> TextCallout(
                posNorm = PointF(ann.posNorm.x, ann.posNorm.y),
                text = ann.text,
                color = ann.color,
                sizeNorm = ann.sizeNorm
            )
        }
    }

    companion object {
        private const val HIGHLIGHTER_ALPHA = 0x66

        private fun drawPenStroke(canvas: Canvas, s: EditorStroke, target: RectF, penPaint: Paint) {
            if (s.points.isEmpty()) return
            penPaint.color = if (s.isHighlighter) {
                (s.color and 0x00FFFFFF) or (HIGHLIGHTER_ALPHA shl 24)
            } else {
                s.color
            }
            penPaint.strokeWidth = (s.radiusNorm * target.width()).coerceAtLeast(4f)
            if (s.points.size == 1) {
                val p = s.points[0]
                canvas.drawPoint(target.left + p.x * target.width(), target.top + p.y * target.height(), penPaint)
                return
            }
            if (s.points.size == 2) {
                val p0 = s.points[0]
                val p1 = s.points[1]
                canvas.drawLine(
                    target.left + p0.x * target.width(),
                    target.top + p0.y * target.height(),
                    target.left + p1.x * target.width(),
                    target.top + p1.y * target.height(),
                    penPaint
                )
                return
            }
            val path = Path()
            var prevX = target.left + s.points[0].x * target.width()
            var prevY = target.top + s.points[0].y * target.height()
            path.moveTo(prevX, prevY)
            for (i in 1 until s.points.size) {
                val curX = target.left + s.points[i].x * target.width()
                val curY = target.top + s.points[i].y * target.height()
                val midX = (prevX + curX) / 2f
                val midY = (prevY + curY) / 2f
                path.quadTo(prevX, prevY, midX, midY)
                prevX = curX
                prevY = curY
            }
            path.lineTo(prevX, prevY)
            canvas.drawPath(path, penPaint)
        }

        private fun drawMosaicPreview(canvas: Canvas, bmp: Bitmap, s: EditorStroke, target: RectF, mosaicPaint: Paint) {
            val radiusPx = (s.radiusNorm * target.width()).coerceAtLeast(10f)
            val block = (radiusPx * 0.45f).coerceAtLeast(8f)
            for (p in s.points) {
                val cx = target.left + p.x * target.width()
                val cy = target.top + p.y * target.height()
                val bx = (p.x * (bmp.width - 1)).toInt().coerceIn(0, bmp.width - 1)
                val by = (p.y * (bmp.height - 1)).toInt().coerceIn(0, bmp.height - 1)
                mosaicPaint.color = bmp.getPixel(bx, by)
                val snapX = ((cx / block).toInt()) * block
                val snapY = ((cy / block).toInt()) * block
                canvas.drawRect(snapX - block, snapY - block, snapX + block, snapY + block, mosaicPaint)
            }
        }

        private fun drawArrow(canvas: Canvas, a: ArrowStroke, target: RectF, penPaint: Paint, arrowFillPaint: Paint) {
            val x1 = target.left + a.startNorm.x * target.width()
            val y1 = target.top + a.startNorm.y * target.height()
            val x2 = target.left + a.endNorm.x * target.width()
            val y2 = target.top + a.endNorm.y * target.height()
            val strokeW = (a.widthNorm * target.width()).coerceAtLeast(5f)
            penPaint.color = a.color
            penPaint.strokeWidth = strokeW
            canvas.drawLine(x1, y1, x2, y2, penPaint)

            val headLen = (strokeW * 3.8f).coerceAtLeast(22f)
            val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
            val spread = Math.toRadians(28.0)
            val p1x = (x2 - headLen * cos(angle - spread)).toFloat()
            val p1y = (y2 - headLen * sin(angle - spread)).toFloat()
            val p2x = (x2 - headLen * cos(angle + spread)).toFloat()
            val p2y = (y2 - headLen * sin(angle + spread)).toFloat()
            val path = Path().apply {
                moveTo(x2, y2)
                lineTo(p1x, p1y)
                lineTo(p2x, p2y)
                close()
            }
            arrowFillPaint.color = a.color
            canvas.drawPath(path, arrowFillPaint)
        }

        private fun drawTextCallout(canvas: Canvas, tc: TextCallout, target: RectF, textPaint: Paint, textBgPaint: Paint) {
            val cx = target.left + tc.posNorm.x * target.width()
            val cy = target.top + tc.posNorm.y * target.height()
            val ts = (tc.sizeNorm * target.width()).coerceAtLeast(22f)
            textPaint.textSize = ts
            textPaint.color = tc.color
            val tw = textPaint.measureText(tc.text)
            val fm = textPaint.fontMetrics
            val padX = ts * 0.45f
            val padY = ts * 0.25f
            val bgRect = RectF(cx - tw / 2f - padX, cy + fm.ascent - padY, cx + tw / 2f + padX, cy + fm.descent + padY)
            canvas.drawRoundRect(bgRect, ts * 0.35f, ts * 0.35f, textBgPaint)
            canvas.drawText(tc.text, cx, cy, textPaint)
        }

        fun renderAnnotationsSnapshot(outBmp: Bitmap, snapshot: List<EditorAnnotation>, boldTypeface: Typeface = Typeface.DEFAULT_BOLD) {
            if (snapshot.isEmpty()) return
            val canvas = Canvas(outBmp)
            val target = RectF(0f, 0f, outBmp.width.toFloat(), outBmp.height.toFloat())
            val localPenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val localMosaicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val localArrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val localTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = boldTypeface
                textAlign = Paint.Align.CENTER
            }
            val localTextBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xAA000000.toInt()
                style = Paint.Style.FILL
            }
            for (ann in snapshot) {
                when (ann) {
                    is EditorStroke -> if (ann.isMosaic) {
                        drawMosaicPreview(canvas, outBmp, ann, target, localMosaicPaint)
                    } else {
                        drawPenStroke(canvas, ann, target, localPenPaint)
                    }
                    is ArrowStroke -> drawArrow(canvas, ann, target, localPenPaint, localArrowFillPaint)
                    is TextCallout -> drawTextCallout(canvas, ann, target, localTextPaint, localTextBgPaint)
                }
            }
        }
    }

    private fun hitTestCropHandle(x: Float, y: Float): Int {
        val l = imgRect.left + cropRectNorm.left * imgRect.width()
        val t = imgRect.top + cropRectNorm.top * imgRect.height()
        val r = imgRect.left + cropRectNorm.right * imgRect.width()
        val b = imgRect.top + cropRectNorm.bottom * imgRect.height()
        val tol = 42f
        if (hypot(x - l, y - t) < tol) return 0
        if (hypot(x - r, y - t) < tol) return 1
        if (hypot(x - l, y - b) < tol) return 2
        if (hypot(x - r, y - b) < tol) return 3
        if (abs(x - l) < tol && y in t..b) return 4
        if (abs(x - r) < tol && y in t..b) return 5
        if (abs(y - t) < tol && x in l..r) return 6
        if (abs(y - b) < tol && x in l..r) return 7
        if (x in l..r && y in t..b) return 8
        return -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bmp = bitmap ?: return false
        if (imgRect.width() <= 0f) return false
        val nx = ((event.x - imgRect.left) / imgRect.width()).coerceIn(0f, 1f)
        val ny = ((event.y - imgRect.top) / imgRect.height()).coerceIn(0f, 1f)

        if (isCropMode) {
            val viewRatio = cropAspectRatio?.let { it / (bmp.width.toFloat() / bmp.height.toFloat()) }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cropDragHandle = hitTestCropHandle(event.x, event.y)
                    lastTouchNorm.set(nx, ny)
                    return cropDragHandle >= 0
                }
                MotionEvent.ACTION_MOVE -> {
                    if (cropDragHandle < 0) return false
                    val dx = nx - lastTouchNorm.x
                    val dy = ny - lastTouchNorm.y
                    lastTouchNorm.set(nx, ny)
                    val next = RectF(cropRectNorm)
                    when (cropDragHandle) {
                        0 -> { next.left = nx; next.top = ny }
                        1 -> { next.right = nx; next.top = ny }
                        2 -> { next.left = nx; next.bottom = ny }
                        3 -> { next.right = nx; next.bottom = ny }
                        4 -> next.left = nx
                        5 -> next.right = nx
                        6 -> next.top = ny
                        7 -> next.bottom = ny
                        8 -> {
                            val w = next.width()
                            val h = next.height()
                            next.left = (next.left + dx).coerceIn(0f, 1f - w)
                            next.top = (next.top + dy).coerceIn(0f, 1f - h)
                            next.right = next.left + w
                            next.bottom = next.top + h
                        }
                    }
                    cropRectNorm.set(PhotoEditorMath.constrainCropRect(next, if (cropDragHandle == 8) null else viewRatio))
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cropDragHandle = -1
                    return true
                }
            }
            return true
        }

        if (brushMode == BrushMode.NONE) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    showOriginal = true
                    onCompareChanged?.invoke(true)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    showOriginal = false
                    onCompareChanged?.invoke(false)
                    return true
                }
            }
            return false
        }

        if (event.actionMasked == MotionEvent.ACTION_DOWN && !imgRect.contains(event.x, event.y)) {
            return false
        }

        when (brushMode) {
            BrushMode.MOSAIC, BrushMode.PEN -> {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val isMos = brushMode == BrushMode.MOSAIC
                        val isHi = !isMos && isHighlighterMode
                        val radius = when {
                            isMos -> 0.045f
                            isHi -> (penWidthNorm * 2.2f).coerceAtMost(0.08f)
                            else -> penWidthNorm
                        }
                        val stroke = EditorStroke(
                            isMosaic = isMos,
                            color = penColor,
                            radiusNorm = radius,
                            isHighlighter = isHi
                        )
                        stroke.points.add(PointF(nx, ny))
                        annotations.add(stroke)
                        redoStack.clear()
                        activeStroke = stroke
                        onAnnotationsChanged?.invoke()
                        invalidate()
                    }
                    MotionEvent.ACTION_MOVE -> {
                        activeStroke?.points?.add(PointF(nx, ny))
                        invalidate()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> activeStroke = null
                }
            }
            BrushMode.ARROW -> {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val arrow = ArrowStroke(
                            startNorm = PointF(nx, ny),
                            endNorm = PointF(nx, ny),
                            color = penColor,
                            widthNorm = (penWidthNorm * 0.75f).coerceIn(0.004f, 0.025f)
                        )
                        annotations.add(arrow)
                        redoStack.clear()
                        activeArrow = arrow
                        onAnnotationsChanged?.invoke()
                        invalidate()
                    }
                    MotionEvent.ACTION_MOVE -> {
                        activeArrow?.endNorm?.set(nx, ny)
                        invalidate()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> activeArrow = null
                }
            }
            BrushMode.TEXT -> {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val existing = annotations.filterIsInstance<TextCallout>().lastOrNull {
                            hypot(it.posNorm.x - nx, it.posNorm.y - ny) < 0.08f
                        }
                        if (existing != null) {
                            draggingText = existing
                        } else {
                            onRequestTextCallout?.invoke(PointF(nx, ny))
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        draggingText?.let {
                            it.posNorm.set(nx, ny)
                            invalidate()
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> draggingText = null
                }
            }
            BrushMode.NONE -> Unit
        }
        return true
    }
}

class EditorActivity : Activity() {
    private data class ToolChip(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView
    )

    private var sourceUri: Uri? = null
    private var originalBitmap: Bitmap? = null
    private var workingBitmap: Bitmap? = null
    private lateinit var canvasView: EditorCanvasView
    private lateinit var originalBadge: TextView
    private lateinit var busyOverlay: FrameLayout

    private val editorExecutor = Executors.newSingleThreadExecutor()
    private val destroyed = AtomicBoolean(false)
    private var isBusy = false

    private var brightness = 0f
    private var contrast = 1f
    private var saturation = 1f
    private var warmth = 0f

    private lateinit var chipAdjust: ToolChip
    private lateinit var chipCrop: ToolChip
    private lateinit var chipBlur: ToolChip
    private lateinit var chipDraw: ToolChip
    private lateinit var chipArrow: ToolChip
    private lateinit var chipText: ToolChip
    private lateinit var chipUndo: ToolChip
    private lateinit var chipRedo: ToolChip

    private lateinit var cropPanel: LinearLayout
    private lateinit var slidersPanel: LinearLayout
    private lateinit var markupPanel: LinearLayout
    private lateinit var btnPenMode: LinearLayout
    private lateinit var btnPenIcon: ImageView
    private lateinit var btnPenLabel: TextView
    private lateinit var btnHighlighterMode: LinearLayout
    private lateinit var btnHighlighterIcon: ImageView
    private lateinit var btnHighlighterLabel: TextView
    private lateinit var btnMarkupUndo: ImageView
    private lateinit var btnMarkupClear: TextView
    private lateinit var strokePreviewDot: View
    private lateinit var seekStrokeWidth: SeekBar
    private val swatchViews = mutableListOf<Pair<Int, View>>()

    private lateinit var seekStraighten: SeekBar
    private lateinit var straightenLabel: TextView
    private lateinit var seekBright: SeekBar
    private lateinit var seekContrast: SeekBar
    private lateinit var seekSat: SeekBar
    private lateinit var seekWarmth: SeekBar

    private val paletteColors = listOf(
        Color.WHITE to "White",
        Color.parseColor("#111111") to "Black",
        Color.parseColor("#E53935") to "Red",
        Color.parseColor("#D4AF37") to "Gold",
        Color.parseColor("#1E8A70") to "Emerald",
        Color.parseColor("#1E88E5") to "Blue",
        Color.parseColor("#FB8C00") to "Orange",
        Color.parseColor("#8E24AA") to "Purple"
    )

    companion object {
        private const val SURFACE_DARK = 0xFF121A17.toInt()
        private const val SURFACE_TONAL = 0xFF1C2B27.toInt()
        private const val ACTIVE_FILL = 0x441E8A70
        private const val GOLD_ACCENT = 0xFFD4AF37.toInt()
        private const val EMERALD_ACCENT = 0xFF1E8A70.toInt()
        private const val BORDER_SUBTLE = 0xFF2A3632.toInt()
        private const val RIPPLE_LIGHT = 0x33FFFFFF
    }

    private fun darkCircleRipple(): Drawable {
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(RIPPLE_LIGHT), null, mask)
    }

    private fun toolChipBg(active: Boolean): Drawable {
        val r = SahlUi.dpf(this, 14f)
        val content = GradientDrawable().apply {
            cornerRadius = r
            if (active) {
                setColor(ACTIVE_FILL)
                setStroke(SahlUi.dp(this@EditorActivity, 1.2f).coerceAtLeast(1), GOLD_ACCENT)
            } else {
                setColor(Color.TRANSPARENT)
            }
        }
        val mask = GradientDrawable().apply {
            cornerRadius = r
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(RIPPLE_LIGHT), content, mask)
    }

    private fun modePillBg(active: Boolean): Drawable {
        val r = SahlUi.dpf(this, 18f)
        val content = GradientDrawable().apply {
            cornerRadius = r
            if (active) {
                setColor(ACTIVE_FILL)
                setStroke(SahlUi.dp(this@EditorActivity, 1.2f).coerceAtLeast(1), GOLD_ACCENT)
            } else {
                setColor(SURFACE_TONAL)
                setStroke(SahlUi.dp(this@EditorActivity, 1f).coerceAtLeast(1), BORDER_SUBTLE)
            }
        }
        val mask = GradientDrawable().apply {
            cornerRadius = r
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(RIPPLE_LIGHT), content, mask)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlUi.applyEdgeToEdge(this, darkBars = true)
        sourceUri = intent.data
        if (sourceUri == null) {
            finish()
            return
        }

        val dp = resources.displayMetrics.density
        val accent = SahlUi.emerald(this)
        val goldTint = ColorStateList.valueOf(GOLD_ACCENT)

        val outerRoot = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        // Top Bar
        val topPadH = SahlUi.dp(this, 12f)
        val topPadV = SahlUi.dp(this, 10f)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(topPadH, topPadV, topPadH, topPadV)
        }
        val closeSz = SahlUi.dp(this, 40f)
        val closePad = SahlUi.dp(this, 8f)
        topBar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = getString(R.string.back_cd)
            background = darkCircleRipple()
            setPadding(closePad, closePad, closePad, closePad)
            layoutParams = LinearLayout.LayoutParams(closeSz, closeSz).apply {
                marginEnd = SahlUi.dp(this@EditorActivity, 8f)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { if (!isBusy) finish() }
        })
        topBar.addView(TextView(this).apply {
            text = getString(R.string.editor_title)
            textSize = 18f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })

        // Hold-to-Compare vector pill
        val btnCompare = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = getString(R.string.editor_compare)
            background = SahlUi.ripplePill(
                this@EditorActivity,
                fillColor = SURFACE_TONAL,
                strokeColor = BORDER_SUBTLE,
                radiusDp = 18f,
                rippleColor = RIPPLE_LIGHT
            )
            setPadding(
                SahlUi.dp(this@EditorActivity, 10f),
                SahlUi.dp(this@EditorActivity, 7f),
                SahlUi.dp(this@EditorActivity, 12f),
                SahlUi.dp(this@EditorActivity, 7f)
            )
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = SahlUi.dp(this@EditorActivity, 8f)
            }
            addView(ImageView(this@EditorActivity).apply {
                setImageResource(R.drawable.ic_compare)
                setColorFilter(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    SahlUi.dp(this@EditorActivity, 18f),
                    SahlUi.dp(this@EditorActivity, 18f)
                ).apply {
                    marginEnd = SahlUi.dp(this@EditorActivity, 5f)
                }
            })
            addView(TextView(this@EditorActivity).apply {
                text = getString(R.string.editor_compare)
                textSize = 12.5f
                SahlUi.applyFont(this, bold = true)
                setTextColor(Color.WHITE)
            })
            isClickable = true
            isFocusable = true
            setOnTouchListener { _, event ->
                if (isBusy) return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        canvasView.showOriginal = true
                        originalBadge.visibility = View.VISIBLE
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        canvasView.showOriginal = false
                        originalBadge.visibility = View.GONE
                        true
                    }
                    else -> false
                }
            }
        }
        topBar.addView(btnCompare)
        topBar.addView(SahlUi.pillButton(this, getString(R.string.editor_save), filled = true, compact = true) {
            saveEditedCopy()
        })
        root.addView(topBar)

        // Canvas Container with Original Badge
        val canvasContainer = FrameLayout(this)
        canvasView = EditorCanvasView(this).apply {
            penColor = paletteColors[2].first // Default Red
            onCompareChanged = { showing ->
                originalBadge.visibility = if (showing) View.VISIBLE else View.GONE
            }
            onRequestTextCallout = { pos -> if (!isBusy) promptTextCallout(pos) }
            onAnnotationsChanged = { refreshBrushButtons() }
        }
        originalBadge = TextView(this).apply {
            visibility = View.GONE
            text = getString(R.string.editor_original_badge)
            textSize = 12f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(accent)
                alpha = 215
                cornerRadius = 14 * dp
            }
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
        }
        canvasContainer.addView(canvasView, FrameLayout.LayoutParams(-1, -1))
        canvasContainer.addView(originalBadge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = (10 * dp).toInt()
        })
        root.addView(canvasContainer, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom Deck (Tools Bar + Context Panel) with proper navigationBars/displayCutout insets
        val bottomDeck = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SURFACE_DARK)
        }

        // Quick Tools Row inside HorizontalScrollView
        val toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                SahlUi.dp(this@EditorActivity, 10f),
                SahlUi.dp(this@EditorActivity, 8f),
                SahlUi.dp(this@EditorActivity, 10f),
                SahlUi.dp(this@EditorActivity, 6f)
            )
        }
        val toolIconSz = SahlUi.dp(this, 22f)
        val toolMinW = SahlUi.dp(this, 60f)
        fun createToolChip(iconRes: Int, labelText: String, onClick: () -> Unit): ToolChip {
            val iv = ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(toolIconSz, toolIconSz)
            }
            val tv = TextView(this).apply {
                text = labelText
                textSize = 11f
                SahlUi.applyFont(this, bold = true)
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    topMargin = SahlUi.dp(this@EditorActivity, 4f)
                }
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumWidth = toolMinW
                contentDescription = labelText
                background = toolChipBg(false)
                setPadding(
                    SahlUi.dp(this@EditorActivity, 10f),
                    SahlUi.dp(this@EditorActivity, 7f),
                    SahlUi.dp(this@EditorActivity, 10f),
                    SahlUi.dp(this@EditorActivity, 7f)
                )
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    marginEnd = SahlUi.dp(this@EditorActivity, 4f)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { if (!isBusy) onClick() }
                addView(iv)
                addView(tv)
            }
            return ToolChip(box, iv, tv)
        }

        chipAdjust = createToolChip(R.drawable.ic_sliders, getString(R.string.editor_adjust)) {
            switchToAdjustMode()
        }
        val chipAuto = createToolChip(R.drawable.ic_auto, getString(R.string.editor_auto)) {
            applyAutoEnhance()
        }
        val chipRotate = createToolChip(R.drawable.ic_rotate, getString(R.string.editor_rotate)) {
            confirmIfAnnotations { transformBitmap(90f, false) }
        }
        val chipFlip = createToolChip(R.drawable.ic_flip, getString(R.string.editor_flip)) {
            confirmIfAnnotations { transformBitmap(0f, true) }
        }
        chipCrop = createToolChip(R.drawable.ic_crop, getString(R.string.editor_crop)) {
            toggleCropMode()
        }
        chipBlur = createToolChip(R.drawable.ic_blur, getString(R.string.editor_blur)) {
            exitCropIfNeeded()
            canvasView.brushMode = if (canvasView.brushMode == BrushMode.MOSAIC) BrushMode.NONE else BrushMode.MOSAIC
            syncPanelsAndButtons()
        }
        chipDraw = createToolChip(R.drawable.ic_pen, getString(R.string.editor_draw)) {
            exitCropIfNeeded()
            canvasView.brushMode = if (canvasView.brushMode == BrushMode.PEN) BrushMode.NONE else BrushMode.PEN
            syncPanelsAndButtons()
        }
        chipArrow = createToolChip(R.drawable.ic_arrow, getString(R.string.editor_arrow)) {
            exitCropIfNeeded()
            canvasView.brushMode = if (canvasView.brushMode == BrushMode.ARROW) BrushMode.NONE else BrushMode.ARROW
            syncPanelsAndButtons()
        }
        chipText = createToolChip(R.drawable.ic_text, getString(R.string.editor_text)) {
            exitCropIfNeeded()
            canvasView.brushMode = if (canvasView.brushMode == BrushMode.TEXT) BrushMode.NONE else BrushMode.TEXT
            syncPanelsAndButtons()
        }
        chipUndo = createToolChip(R.drawable.ic_undo, getString(R.string.editor_undo)) {
            canvasView.undo()
        }
        chipRedo = createToolChip(R.drawable.ic_redo, getString(R.string.editor_redo)) {
            canvasView.redo()
        }

        listOf(
            chipAdjust, chipAuto, chipRotate, chipFlip, chipCrop,
            chipBlur, chipDraw, chipArrow, chipText, chipUndo, chipRedo
        ).forEach { toolsRow.addView(it.container) }

        bottomDeck.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(toolsRow)
        })

        // Subtle divider between tools bar and context panel
        bottomDeck.addView(View(this).apply {
            setBackgroundColor(BORDER_SUBTLE)
            layoutParams = LinearLayout.LayoutParams(-1, SahlUi.dp(this@EditorActivity, 1f).coerceAtLeast(1))
        })

        // Interactive Crop + Straighten Panel (hidden until Crop is tapped)
        cropPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
        }
        val aspectRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val aspects = listOf(
            getString(R.string.editor_crop_free) to null,
            "1:1" to 1f,
            "4:3" to 4f / 3f,
            "16:9" to 16f / 9f,
            "3:4" to 3f / 4f
        )
        for ((lbl, ratio) in aspects) {
            aspectRow.addView(TextView(this).apply {
                text = lbl
                textSize = 12f
                SahlUi.applyFont(this, bold = true)
                setTextColor(Color.WHITE)
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                setOnClickListener { if (!isBusy) canvasView.resetCropRect(ratio) }
            })
        }
        cropPanel.addView(aspectRow)

        val straightRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
        }
        straightenLabel = TextView(this).apply {
            text = "${getString(R.string.editor_straighten)} 0°"
            textSize = 12f
            SahlUi.applyFont(this)
            setTextColor(Color.LTGRAY)
            layoutParams = LinearLayout.LayoutParams((104 * dp).toInt(), -2)
        }
        seekStraighten = SeekBar(this).apply {
            max = 90
            progress = 45
            thumbTintList = goldTint
            progressTintList = goldTint
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val deg = (p - 45).toFloat()
                    canvasView.straightenDeg = deg
                    straightenLabel.text = "${getString(R.string.editor_straighten)} ${deg.toInt()}°"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        straightRow.addView(straightenLabel)
        straightRow.addView(seekStraighten)
        cropPanel.addView(straightRow)

        val cropActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        cropActions.addView(SahlUi.pillButton(this, getString(R.string.editor_reset), filled = false, compact = true) {
            if (!isBusy) {
                seekStraighten.progress = 45
                canvasView.straightenDeg = 0f
                canvasView.resetCropRect(null)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (8 * dp).toInt() }
        })
        cropActions.addView(SahlUi.pillButton(this, getString(R.string.editor_apply), filled = true, compact = true) {
            confirmIfAnnotations { applyInteractiveCrop() }
        })
        cropPanel.addView(cropActions)
        bottomDeck.addView(cropPanel)

        // Pen & Markup Controls Panel (shown when Pen, Arrow, or Text is active)
        markupPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(
                SahlUi.dp(this@EditorActivity, 14f),
                SahlUi.dp(this@EditorActivity, 10f),
                SahlUi.dp(this@EditorActivity, 14f),
                SahlUi.dp(this@EditorActivity, 12f)
            )
        }

        // Markup Row 1: Pen / Highlighter toggle + Undo / Clear / Adjust
        val markupHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, SahlUi.dp(this@EditorActivity, 10f))
        }
        fun modePill(iconRes: Int, textStr: String, onClick: () -> Unit): Triple<LinearLayout, ImageView, TextView> {
            val iv = ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    SahlUi.dp(this@EditorActivity, 16f),
                    SahlUi.dp(this@EditorActivity, 16f)
                ).apply {
                    marginEnd = SahlUi.dp(this@EditorActivity, 5f)
                }
            }
            val tv = TextView(this).apply {
                text = textStr
                textSize = 12f
                SahlUi.applyFont(this, bold = true)
                setTextColor(Color.WHITE)
            }
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = textStr
                background = modePillBg(false)
                setPadding(
                    SahlUi.dp(this@EditorActivity, 10f),
                    SahlUi.dp(this@EditorActivity, 6f),
                    SahlUi.dp(this@EditorActivity, 12f),
                    SahlUi.dp(this@EditorActivity, 6f)
                )
                isClickable = true
                isFocusable = true
                setOnClickListener { if (!isBusy) onClick() }
                addView(iv)
                addView(tv)
            }
            return Triple(pill, iv, tv)
        }

        val (penPill, penIv, penTv) = modePill(R.drawable.ic_pen, getString(R.string.editor_pen)) {
            canvasView.isHighlighterMode = false
            canvasView.brushMode = BrushMode.PEN
            syncPanelsAndButtons()
        }
        btnPenMode = penPill
        btnPenIcon = penIv
        btnPenLabel = penTv
        btnPenMode.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            marginEnd = SahlUi.dp(this@EditorActivity, 6f)
        }

        val (hiPill, hiIv, hiTv) = modePill(R.drawable.ic_highlighter, getString(R.string.editor_highlighter)) {
            canvasView.isHighlighterMode = true
            canvasView.brushMode = BrushMode.PEN
            syncPanelsAndButtons()
        }
        btnHighlighterMode = hiPill
        btnHighlighterIcon = hiIv
        btnHighlighterLabel = hiTv

        markupHeaderRow.addView(btnPenMode)
        markupHeaderRow.addView(btnHighlighterMode)
        markupHeaderRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })

        btnMarkupUndo = ImageView(this).apply {
            setImageResource(R.drawable.ic_undo)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = getString(R.string.editor_undo)
            background = darkCircleRipple()
            val p = SahlUi.dp(this@EditorActivity, 6f)
            setPadding(p, p, p, p)
            val sz = SahlUi.dp(this@EditorActivity, 34f)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                marginEnd = SahlUi.dp(this@EditorActivity, 6f)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { if (!isBusy) canvasView.undo() }
        }
        markupHeaderRow.addView(btnMarkupUndo)

        btnMarkupClear = TextView(this).apply {
            text = getString(R.string.editor_clear)
            textSize = 12f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.WHITE)
            background = modePillBg(false)
            setPadding(
                SahlUi.dp(this@EditorActivity, 10f),
                SahlUi.dp(this@EditorActivity, 6f),
                SahlUi.dp(this@EditorActivity, 10f),
                SahlUi.dp(this@EditorActivity, 6f)
            )
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = SahlUi.dp(this@EditorActivity, 6f)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { if (!isBusy) canvasView.clearAnnotations() }
        }
        markupHeaderRow.addView(btnMarkupClear)

        val (adjReturnPill, _, _) = modePill(R.drawable.ic_sliders, getString(R.string.editor_adjust)) {
            switchToAdjustMode()
        }
        markupHeaderRow.addView(adjReturnPill)
        markupPanel.addView(markupHeaderRow)

        // Markup Row 2: 8-color circular swatch palette
        val paletteRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, SahlUi.dp(this@EditorActivity, 2f), 0, SahlUi.dp(this@EditorActivity, 10f))
        }
        val swatchSize = SahlUi.dp(this, 32f)
        val swatchGap = SahlUi.dp(this, 10f)
        paletteColors.forEachIndexed { idx, (colorInt, colorName) ->
            val swatch = View(this).apply {
                contentDescription = colorName
                layoutParams = LinearLayout.LayoutParams(swatchSize, swatchSize).apply {
                    if (idx < paletteColors.lastIndex) marginEnd = swatchGap
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    canvasView.penColor = colorInt
                    refreshPaletteAndStrokePreview()
                    refreshBrushButtons()
                }
            }
            swatchViews.add(colorInt to swatch)
            paletteRow.addView(swatch)
        }
        markupPanel.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(paletteRow)
        })

        // Markup Row 3: Stroke Width SeekBar + live preview dot
        val strokeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        strokeRow.addView(TextView(this).apply {
            text = getString(R.string.editor_stroke_size)
            textSize = 12f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.LTGRAY)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = SahlUi.dp(this@EditorActivity, 10f)
            }
        })
        val dotContainer = FrameLayout(this).apply {
            val boxSz = SahlUi.dp(this@EditorActivity, 28f)
            layoutParams = LinearLayout.LayoutParams(boxSz, boxSz).apply {
                marginEnd = SahlUi.dp(this@EditorActivity, 8f)
            }
        }
        strokePreviewDot = View(this)
        dotContainer.addView(strokePreviewDot, FrameLayout.LayoutParams(SahlUi.dp(this, 12f), SahlUi.dp(this, 12f), Gravity.CENTER))
        strokeRow.addView(dotContainer)

        seekStrokeWidth = SeekBar(this).apply {
            max = 100
            progress = 30
            thumbTintList = goldTint
            progressTintList = goldTint
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    canvasView.penWidthNorm = 0.004f + (p / 100f) * 0.028f
                    refreshPaletteAndStrokePreview()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        strokeRow.addView(seekStrokeWidth)
        markupPanel.addView(strokeRow)
        bottomDeck.addView(markupPanel)

        // Color Sliders Panel
        slidersPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
        }

        fun sliderRow(label: String, max: Int, initial: Int, onChange: (Int) -> Unit): SeekBar {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (3 * dp).toInt(), 0, (3 * dp).toInt())
            }
            row.addView(TextView(this).apply {
                text = label
                textSize = 12f
                SahlUi.applyFont(this)
                setTextColor(Color.LTGRAY)
                layoutParams = LinearLayout.LayoutParams((82 * dp).toInt(), -2)
            })
            val sb = SeekBar(this).apply {
                this.max = max
                progress = initial
                thumbTintList = goldTint
                progressTintList = goldTint
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, p: Int, fromUser: Boolean) {
                        onChange(p)
                        updateFilterPreview()
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            row.addView(sb)
            slidersPanel.addView(row)
            return sb
        }

        seekBright = sliderRow(getString(R.string.editor_brightness), 100, 50) { p -> brightness = (p - 50) * 1.4f }
        seekContrast = sliderRow(getString(R.string.editor_contrast), 100, 50) { p -> contrast = 0.6f + (p / 100f) * 0.8f }
        seekSat = sliderRow(getString(R.string.editor_saturation), 100, 50) { p -> saturation = p / 50f }
        seekWarmth = sliderRow(getString(R.string.editor_warmth), 100, 50) { p -> warmth = (p - 50) / 160f }
        bottomDeck.addView(slidersPanel)

        root.addView(bottomDeck)

        // Proper statusBars/displayCutout top insets and navigationBars/displayCutout bottom insets
        outerRoot.setOnApplyWindowInsetsListener { _, insets ->
            val topIns = insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
            val navIns = insets.getInsets(
                WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
            )
            val sideLeft = maxOf(topIns.left, navIns.left)
            val sideRight = maxOf(topIns.right, navIns.right)
            topBar.setPadding(
                topPadH + sideLeft,
                topPadV + topIns.top,
                topPadH + sideRight,
                topPadV
            )
            bottomDeck.setPadding(sideLeft, 0, sideRight, navIns.bottom)
            insets
        }

        outerRoot.addView(root, FrameLayout.LayoutParams(-1, -1))

        // Busy overlay (blocks concurrent edits/exit during crop, transform, or save)
        busyOverlay = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            val pill = LinearLayout(this@EditorActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#18221F"))
                    cornerRadius = 18 * dp
                    setStroke((1 * dp).toInt().coerceAtLeast(1), SahlUi.gold(this@EditorActivity))
                }
                setPadding((18 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
                addView(ProgressBar(this@EditorActivity).apply {
                    isIndeterminate = true
                    layoutParams = LinearLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt()).apply {
                        marginEnd = (12 * dp).toInt()
                    }
                })
                addView(TextView(this@EditorActivity).apply {
                    text = getString(R.string.editor_processing)
                    textSize = 14f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(Color.WHITE)
                })
            }
            addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        outerRoot.addView(busyOverlay, FrameLayout.LayoutParams(-1, -1))

        setContentView(outerRoot)
        outerRoot.requestApplyInsets()
        syncPanelsAndButtons()
        loadBitmap()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isBusy) return
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun setBusy(busy: Boolean) {
        isBusy = busy
        busyOverlay.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun confirmIfAnnotations(action: () -> Unit) {
        if (isBusy) return
        if (canvasView.annotations.isEmpty()) {
            action()
            return
        }
        SahlUi.sahlAlertDialog(
            c = this,
            title = getString(R.string.editor_discard_annotations_title),
            message = getString(R.string.editor_discard_annotations_msg),
            positiveLabel = getString(R.string.editor_continue),
            onPositive = { action() },
            negativeLabel = getString(android.R.string.cancel)
        )
    }

    private fun switchToAdjustMode() {
        canvasView.isCropMode = false
        canvasView.brushMode = BrushMode.NONE
        syncPanelsAndButtons()
    }

    private fun toggleCropMode() {
        val entering = !canvasView.isCropMode
        canvasView.isCropMode = entering
        if (entering) {
            canvasView.brushMode = BrushMode.NONE
            canvasView.resetCropRect(null)
        }
        syncPanelsAndButtons()
    }

    private fun exitCropIfNeeded() {
        if (canvasView.isCropMode) {
            canvasView.isCropMode = false
            syncPanelsAndButtons()
        }
    }

    private fun isMarkupBrushActive(): Boolean =
        canvasView.brushMode == BrushMode.PEN ||
            canvasView.brushMode == BrushMode.ARROW ||
            canvasView.brushMode == BrushMode.TEXT

    private fun syncPanelsAndButtons() {
        cropPanel.visibility = if (canvasView.isCropMode) View.VISIBLE else View.GONE
        val showMarkup = !canvasView.isCropMode && isMarkupBrushActive()
        markupPanel.visibility = if (showMarkup) View.VISIBLE else View.GONE
        slidersPanel.visibility = if (!canvasView.isCropMode && !showMarkup) View.VISIBLE else View.GONE
        refreshPaletteAndStrokePreview()
        refreshBrushButtons()
    }

    private fun refreshPaletteAndStrokePreview() {
        val selectedColor = canvasView.penColor
        val ringWidth = SahlUi.dp(this, 2.5f).coerceAtLeast(2)
        val idleBorder = SahlUi.dp(this, 1f).coerceAtLeast(1)
        for ((colorInt, view) in swatchViews) {
            val isSelected = colorInt == selectedColor
            val ringColor = if (isSelected) {
                if (colorInt == GOLD_ACCENT) Color.WHITE else GOLD_ACCENT
            } else {
                0x55FFFFFF
            }
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(colorInt)
                setStroke(if (isSelected) ringWidth else idleBorder, ringColor)
            }
            view.scaleX = if (isSelected) 1.14f else 1f
            view.scaleY = if (isSelected) 1.14f else 1f
        }

        val normFactor = ((canvasView.penWidthNorm - 0.004f) / 0.028f).coerceIn(0f, 1f)
        val baseDp = 6f + normFactor * 18f
        val dotPx = SahlUi.dp(this, if (canvasView.isHighlighterMode) (baseDp * 1.25f).coerceAtMost(26f) else baseDp)
        val lp = strokePreviewDot.layoutParams
        lp.width = dotPx
        lp.height = dotPx
        strokePreviewDot.layoutParams = lp
        val previewColor = if (canvasView.isHighlighterMode) {
            (selectedColor and 0x00FFFFFF) or (0x88 shl 24)
        } else {
            selectedColor
        }
        strokePreviewDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(previewColor)
            setStroke(idleBorder, 0x66FFFFFF)
        }
    }

    private fun applyInteractiveCrop() {
        if (isBusy || editorExecutor.isShutdown) return
        val bmp = workingBitmap ?: return
        if (bmp.isRecycled) return
        val inputCopy = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return
        val deg = canvasView.straightenDeg
        val cropRect = RectF(canvasView.cropRectNorm)
        setBusy(true)

        editorExecutor.execute {
            var straightened: Bitmap? = null
            var cropped: Bitmap? = null
            try {
                straightened = if (abs(deg) > 0.05f) {
                    val out = Bitmap.createBitmap(inputCopy.width, inputCopy.height, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    val s = PhotoEditorMath.computeStraightenScale(inputCopy.width, inputCopy.height, deg)
                    val cx = inputCopy.width / 2f
                    val cy = inputCopy.height / 2f
                    c.rotate(deg, cx, cy)
                    c.scale(s, s, cx, cy)
                    c.drawBitmap(inputCopy, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    out
                } else {
                    inputCopy
                }
                val st = straightened
                val left = (cropRect.left * st.width).toInt().coerceIn(0, (st.width - 2).coerceAtLeast(0))
                val top = (cropRect.top * st.height).toInt().coerceIn(0, (st.height - 2).coerceAtLeast(0))
                val right = (cropRect.right * st.width).toInt().coerceIn(left + 1, st.width)
                val bottom = (cropRect.bottom * st.height).toInt().coerceIn(top + 1, st.height)
                cropped = Bitmap.createBitmap(st, left, top, right - left, bottom - top)
            } catch (_: Throwable) {
                cropped?.recycle()
                cropped = null
            } finally {
                if (straightened != null && straightened !== inputCopy && straightened !== cropped) {
                    straightened.recycle()
                }
                if (inputCopy !== cropped) {
                    inputCopy.recycle()
                }
            }

            val resultBmp = cropped
            runOnUiThread {
                if (destroyed.get() || isFinishing || isDestroyed) {
                    resultBmp?.recycle()
                    return@runOnUiThread
                }
                if (resultBmp != null) {
                    val old = workingBitmap
                    workingBitmap = resultBmp
                    canvasView.clearAnnotations()
                    canvasView.straightenDeg = 0f
                    seekStraighten.progress = 45
                    canvasView.bitmap = resultBmp
                    if (old != null && old !== resultBmp && old !== originalBitmap) {
                        old.recycle()
                    }
                    toggleCropMode()
                }
                setBusy(false)
            }
        }
    }

    private fun promptTextCallout(posNorm: PointF) {
        val input = EditText(this).apply {
            hint = getString(R.string.editor_text_hint)
            setTextColor(SahlUi.text(this@EditorActivity))
            setHintTextColor(SahlUi.sub(this@EditorActivity))
            SahlUi.applyFont(this)
        }
        SahlUi.sahlAlertDialog(
            c = this,
            title = getString(R.string.editor_text),
            customView = input,
            positiveLabel = getString(android.R.string.ok),
            onPositive = {
                val txt = input.text.toString().trim()
                if (txt.isNotEmpty()) canvasView.addTextCallout(posNorm, txt)
            },
            negativeLabel = getString(android.R.string.cancel)
        )
    }

    private fun styleToolChip(chip: ToolChip, active: Boolean, activeTint: Int = GOLD_ACCENT) {
        chip.container.background = toolChipBg(active)
        val tint = if (active) activeTint else Color.WHITE
        chip.icon.setColorFilter(tint)
        chip.label.setTextColor(tint)
    }

    private fun refreshBrushButtons() {
        val isAdjustActive = !canvasView.isCropMode && canvasView.brushMode == BrushMode.NONE
        styleToolChip(chipAdjust, isAdjustActive, GOLD_ACCENT)
        styleToolChip(chipCrop, canvasView.isCropMode, GOLD_ACCENT)
        styleToolChip(chipBlur, canvasView.brushMode == BrushMode.MOSAIC, GOLD_ACCENT)
        styleToolChip(chipDraw, canvasView.brushMode == BrushMode.PEN, GOLD_ACCENT)
        styleToolChip(chipArrow, canvasView.brushMode == BrushMode.ARROW, GOLD_ACCENT)
        styleToolChip(chipText, canvasView.brushMode == BrushMode.TEXT, GOLD_ACCENT)

        val undoAlpha = if (canvasView.canUndo()) 1f else 0.4f
        val redoAlpha = if (canvasView.canRedo()) 1f else 0.4f
        chipUndo.container.alpha = undoAlpha
        chipRedo.container.alpha = redoAlpha
        btnMarkupUndo.alpha = undoAlpha
        btnMarkupClear.alpha = undoAlpha

        val penSelected = canvasView.brushMode == BrushMode.PEN && !canvasView.isHighlighterMode
        val hiSelected = canvasView.brushMode == BrushMode.PEN && canvasView.isHighlighterMode
        btnPenMode.background = modePillBg(penSelected)
        btnPenIcon.setColorFilter(if (penSelected) GOLD_ACCENT else Color.WHITE)
        btnPenLabel.setTextColor(if (penSelected) GOLD_ACCENT else Color.WHITE)
        btnHighlighterMode.background = modePillBg(hiSelected)
        btnHighlighterIcon.setColorFilter(if (hiSelected) GOLD_ACCENT else Color.WHITE)
        btnHighlighterLabel.setTextColor(if (hiSelected) GOLD_ACCENT else Color.WHITE)
    }

    private fun loadBitmap() {
        val uri = sourceUri ?: return
        if (editorExecutor.isShutdown) return
        setBusy(true)
        editorExecutor.execute {
            val bmp = MediaRepo.decodeSampledBitmap(this, uri, maxPixels = 12_000_000L)
            runOnUiThread {
                if (destroyed.get() || isFinishing || isDestroyed) {
                    bmp?.recycle()
                    return@runOnUiThread
                }
                setBusy(false)
                if (bmp == null) {
                    finish()
                } else {
                    originalBitmap = bmp.copy(Bitmap.Config.ARGB_8888, false)
                    workingBitmap = bmp
                    canvasView.originalBitmap = originalBitmap
                    canvasView.bitmap = bmp
                }
            }
        }
    }

    private fun applyAutoEnhance() {
        brightness = 12f
        contrast = 1.12f
        saturation = 1.12f
        warmth = 0.06f
        seekBright.progress = 58
        seekContrast.progress = 65
        seekSat.progress = 56
        seekWarmth.progress = 60
        updateFilterPreview()
    }

    private fun transformBitmap(rotateDeg: Float, flipH: Boolean) {
        if (isBusy || editorExecutor.isShutdown) return
        exitCropIfNeeded()
        val bmp = workingBitmap ?: return
        if (bmp.isRecycled) return
        val inputCopy = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return
        setBusy(true)

        editorExecutor.execute {
            var next: Bitmap? = null
            try {
                val m = Matrix()
                if (rotateDeg != 0f) m.postRotate(rotateDeg)
                if (flipH) m.postScale(-1f, 1f)
                next = Bitmap.createBitmap(inputCopy, 0, 0, inputCopy.width, inputCopy.height, m, true)
            } catch (_: Throwable) {
                next?.recycle()
                next = null
            } finally {
                if (inputCopy !== next) inputCopy.recycle()
            }

            val resultBmp = next
            runOnUiThread {
                if (destroyed.get() || isFinishing || isDestroyed) {
                    resultBmp?.recycle()
                    return@runOnUiThread
                }
                if (resultBmp != null) {
                    val old = workingBitmap
                    workingBitmap = resultBmp
                    canvasView.clearAnnotations()
                    canvasView.bitmap = resultBmp
                    if (old != null && old !== resultBmp && old !== originalBitmap) {
                        old.recycle()
                    }
                }
                setBusy(false)
            }
        }
    }

    private fun updateFilterPreview() {
        val cm = PhotoEditorMath.buildColorMatrix(brightness, contrast, saturation, warmth)
        canvasView.colorFilter = ColorMatrixColorFilter(cm)
    }

    private fun saveEditedCopy() {
        if (isBusy || editorExecutor.isShutdown) return
        val src = workingBitmap ?: return
        if (src.isRecycled) return
        // Take an immutable snapshot copy on the UI thread so onDestroy() can never recycle the bitmap being encoded.
        val srcCopy = src.copy(Bitmap.Config.ARGB_8888, false) ?: return
        val annSnapshot = canvasView.snapshotAnnotations()
        val cm = PhotoEditorMath.buildColorMatrix(brightness, contrast, saturation, warmth)
        val boldFont = SahlUi.loadFont(this, bold = true)
        setBusy(true)

        editorExecutor.execute {
            var out: Bitmap? = null
            var destUri: Uri? = null
            var savedOk = false
            val cr = contentResolver
            try {
                out = Bitmap.createBitmap(srcCopy.width, srcCopy.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(cm)
                }
                canvas.drawBitmap(srcCopy, 0f, 0f, paint)
                EditorCanvasView.renderAnnotationsSnapshot(out, annSnapshot, boldFont)

                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_${System.currentTimeMillis()}_edited")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SahlGallery")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
                destUri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (destUri != null) {
                    val compressed = cr.openOutputStream(destUri)?.use { stream ->
                        out.compress(Bitmap.CompressFormat.JPEG, 95, stream)
                    } == true
                    if (compressed) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            cr.update(destUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                        }
                        savedOk = true
                    } else {
                        try { cr.delete(destUri, null, null) } catch (_: Exception) {}
                        destUri = null
                    }
                }
            } catch (_: Throwable) {
                if (destUri != null && !savedOk) {
                    try { cr.delete(destUri, null, null) } catch (_: Exception) {}
                }
                destUri = null
            } finally {
                out?.recycle()
                srcCopy.recycle()
            }

            val finalUri = if (savedOk) destUri else null
            runOnUiThread {
                if (destroyed.get() || isFinishing || isDestroyed) return@runOnUiThread
                setBusy(false)
                if (finalUri != null) {
                    Toast.makeText(this, R.string.editor_saved, Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK, Intent().setData(finalUri))
                    finish()
                } else {
                    Toast.makeText(this, R.string.editor_save_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroy() {
        destroyed.set(true)
        if (::canvasView.isInitialized) {
            canvasView.bitmap = null
            canvasView.originalBitmap = null
        }
        workingBitmap?.recycle()
        workingBitmap = null
        originalBitmap?.recycle()
        originalBitmap = null
        editorExecutor.shutdown()
        super.onDestroy()
    }
}
