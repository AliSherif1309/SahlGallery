package com.sahl.gallery

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

enum class CollageLayout {
    FRONT_BACK_ID,
    SIDE_BY_SIDE,
    TOP_BOTTOM,
    GRID_3,
    GRID_2X2
}

object PdfAndCollageHelper {

    fun exportPhotosToPdf(context: Context, items: List<MediaItem>, a4Mode: Boolean): Uri? {
        val images = items.filter { !it.isVideo }
        if (images.isEmpty()) return null

        val doc = PdfDocument()
        try {
            images.forEachIndexed { idx, item ->
                val bmp = MediaRepo.decodeSampledBitmap(context, item.uri, maxPixels = 4_000_000L) ?: return@forEachIndexed
                try {
                    val pageW = if (a4Mode) 595 else bmp.width.coerceIn(400, 1600)
                    val pageH = if (a4Mode) 842 else (bmp.height * pageW / bmp.width.coerceAtLeast(1)).coerceIn(400, 2200)
                    val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, idx + 1).create()
                    val page = doc.startPage(pageInfo)
                    val canvas = page.canvas
                    canvas.drawColor(Color.WHITE)

                    val margin = if (a4Mode) 24f else 0f
                    val availW = pageW - margin * 2f
                    val availH = pageH - margin * 2f
                    val scale = minOf(availW / bmp.width, availH / bmp.height)
                    val dw = bmp.width * scale
                    val dh = bmp.height * scale
                    val left = (pageW - dw) / 2f
                    val top = (pageH - dh) / 2f
                    canvas.drawBitmap(bmp, null, RectF(left, top, left + dw, top + dh), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    doc.finishPage(page)
                } finally {
                    bmp.recycle()
                }
            }

            if (doc.pages.isEmpty()) return null
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "SahlGallery_${System.currentTimeMillis()}.pdf")
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/SahlGallery")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            }
            val cr = context.contentResolver
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Files.getContentUri("external")
            }
            val uri = cr.insert(collection, values) ?: return null
            return try {
                val out = cr.openOutputStream(uri) ?: throw java.io.IOException("Cannot open output stream")
                out.use {
                    doc.writeTo(it)
                    it.flush()
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val updated = cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    if (updated <= 0) throw java.io.IOException("Failed to clear IS_PENDING")
                }
                uri
            } catch (_: Exception) {
                try { cr.delete(uri, null, null) } catch (_: Exception) { }
                null
            }
        } finally {
            doc.close()
        }
    }

    fun openPdfInSahlPdf(context: Context, pdfUri: Uri) {
        val sahlIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(pdfUri, "application/pdf")
            setPackage("com.aly.sahlpdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(sahlIntent)
            return
        } catch (_: Exception) { }

        val generic = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(pdfUri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(Intent.createChooser(generic, null))
        } catch (_: Exception) { }
    }

    fun createCollage(context: Context, items: List<MediaItem>, layout: CollageLayout): Uri? {
        val images = items.filter { !it.isVideo }.take(4)
        if (images.size < 2) return null

        val bitmaps = images.mapNotNull { MediaRepo.decodeSampledBitmap(context, it.uri, maxPixels = 3_000_000L) }
        if (bitmaps.size < 2) {
            bitmaps.forEach { it.recycle() }
            return null
        }

        val outW: Int
        val outH: Int
        val rects: List<RectF>
        when (layout) {
            CollageLayout.FRONT_BACK_ID -> {
                outW = 1240
                outH = 1754 // Crisp A4-ratio page for Front + Back ID
                val padX = 110f
                val cardW = outW - padX * 2f
                val cardH = cardW * 0.63f // Standard ID card aspect ~1.586:1
                val gap = 90f
                val startY = (outH - (cardH * 2f + gap)) / 2f
                rects = listOf(
                    RectF(padX, startY, padX + cardW, startY + cardH),
                    RectF(padX, startY + cardH + gap, padX + cardW, startY + cardH * 2f + gap)
                )
            }
            CollageLayout.SIDE_BY_SIDE -> {
                outW = 1600
                outH = 1000
                val g = 24f
                val cellW = (outW - g * 3f) / 2f
                val cellH = outH - g * 2f
                rects = listOf(
                    RectF(g, g, g + cellW, g + cellH),
                    RectF(g * 2f + cellW, g, g * 2f + cellW * 2f, g + cellH)
                )
            }
            CollageLayout.TOP_BOTTOM -> {
                outW = 1200
                outH = 1600
                val g = 24f
                val cellW = outW - g * 2f
                val cellH = (outH - g * 3f) / 2f
                rects = listOf(
                    RectF(g, g, g + cellW, g + cellH),
                    RectF(g, g * 2f + cellH, g + cellW, g * 2f + cellH * 2f)
                )
            }
            CollageLayout.GRID_3 -> {
                outW = 1400
                outH = 1400
                val g = 20f
                val topH = (outH - g * 3f) * 0.55f
                val botH = outH - g * 3f - topH
                val botW = (outW - g * 3f) / 2f
                rects = listOf(
                    RectF(g, g, outW - g, g + topH),
                    RectF(g, g * 2f + topH, g + botW, g * 2f + topH + botH),
                    RectF(g * 2f + botW, g * 2f + topH, outW - g, g * 2f + topH + botH)
                )
            }
            CollageLayout.GRID_2X2 -> {
                outW = 1400
                outH = 1400
                val g = 20f
                val cw = (outW - g * 3f) / 2f
                val ch = (outH - g * 3f) / 2f
                rects = listOf(
                    RectF(g, g, g + cw, g + ch),
                    RectF(g * 2f + cw, g, g * 2f + cw * 2f, g + ch),
                    RectF(g, g * 2f + ch, g + cw, g * 2f + ch * 2f),
                    RectF(g * 2f + cw, g * 2f + ch, g * 2f + cw * 2f, g * 2f + ch * 2f)
                )
            }
        }

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFD0D5DD.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        try {
            rects.forEachIndexed { idx, rect ->
                if (idx >= bitmaps.size) return@forEachIndexed
                val bmp = bitmaps[idx]
                val scale = minOf(rect.width() / bmp.width, rect.height() / bmp.height)
                val dw = bmp.width * scale
                val dh = bmp.height * scale
                val l = rect.centerX() - dw / 2f
                val t = rect.centerY() - dh / 2f
                canvas.drawBitmap(bmp, null, RectF(l, t, l + dw, t + dh), bmpPaint)
                if (layout == CollageLayout.FRONT_BACK_ID) {
                    canvas.drawRoundRect(rect, 16f, 16f, borderPaint)
                }
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_${System.currentTimeMillis()}_collage")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SahlGallery")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val cr = context.contentResolver
            val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            return try {
                val stream = cr.openOutputStream(uri) ?: throw java.io.IOException("Cannot open output stream")
                val ok = stream.use {
                    val compressed = out.compress(Bitmap.CompressFormat.JPEG, 95, it)
                    it.flush()
                    compressed
                }
                if (!ok) throw java.io.IOException("JPEG compression failed")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val updated = cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    if (updated <= 0) throw java.io.IOException("Failed to clear IS_PENDING")
                }
                uri
            } catch (_: Exception) {
                try { cr.delete(uri, null, null) } catch (_: Exception) { }
                null
            }
        } catch (_: Exception) {
            return null
        } finally {
            out.recycle()
            bitmaps.forEach { it.recycle() }
        }
    }
}
