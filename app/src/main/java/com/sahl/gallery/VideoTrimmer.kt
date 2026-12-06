package com.sahl.gallery

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.nio.ByteBuffer

object VideoTrimmer {

    fun saveVideoFrame(context: Context, videoUri: Uri, positionMs: Long): Uri? {
        val mmr = MediaMetadataRetriever()
        var bmp: Bitmap? = null
        var insertedUri: Uri? = null
        val cr = context.contentResolver
        return try {
            mmr.setDataSource(context, videoUri)
            bmp = mmr.getFrameAtTime(positionMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: mmr.getFrameAtTime(positionMs * 1000L)
                ?: return null
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_${System.currentTimeMillis()}_frame")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SahlGallery")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            insertedUri = uri
            val out = cr.openOutputStream(uri) ?: throw java.io.IOException("Cannot open output stream")
            val ok = out.use {
                val compressed = bmp.compress(Bitmap.CompressFormat.JPEG, 95, it)
                it.flush()
                compressed
            }
            if (!ok) throw java.io.IOException("JPEG compression failed")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val updated = cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                if (updated <= 0) throw java.io.IOException("Failed to clear IS_PENDING")
            }
            insertedUri = null
            uri
        } catch (_: Exception) {
            insertedUri?.let { u ->
                try { cr.delete(u, null, null) } catch (_: Exception) { }
            }
            null
        } finally {
            bmp?.recycle()
            try { mmr.release() } catch (_: Exception) { }
        }
    }

    fun trimLossless(context: Context, sourceUri: Uri, startMs: Long, endMs: Long): Uri? {
        if (endMs <= startMs) return null
        val cr = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_${System.currentTimeMillis()}_trim")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SahlGallery")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val destUri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var succeeded = false
        return try {
            val mmr = MediaMetadataRetriever()
            val rotation = try {
                mmr.setDataSource(context, sourceUri)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            } catch (_: Exception) {
                0
            } finally {
                try { mmr.release() } catch (_: Exception) { }
            }

            cr.openFileDescriptor(sourceUri, "r")?.use { inPfd ->
                extractor.setDataSource(inPfd.fileDescriptor)
            } ?: return null

            val outPfd = cr.openFileDescriptor(destUri, "rw") ?: return null
            outPfd.use { pfd ->
                try {
                    val m = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    muxer = m
                    if (rotation != 0) m.setOrientationHint(rotation)

                    val trackIndexMap = HashMap<Int, Int>()
                    var maxBufSize = 256 * 1024
                    for (i in 0 until extractor.trackCount) {
                        val fmt = extractor.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                        if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                            extractor.selectTrack(i)
                            trackIndexMap[i] = m.addTrack(fmt)
                            if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                                maxBufSize = maxOf(maxBufSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                            }
                        }
                    }
                    if (trackIndexMap.isEmpty()) return null

                    m.start()
                    muxerStarted = true
                    val startUs = startMs * 1000L
                    val endUs = endMs * 1000L
                    extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

                    val buf = ByteBuffer.allocate(maxBufSize)
                    val info = MediaCodec.BufferInfo()
                    var basePtsUs = -1L
                    var wroteAny = false
                    while (true) {
                        info.offset = 0
                        info.size = extractor.readSampleData(buf, 0)
                        if (info.size < 0) break
                        val pts = extractor.sampleTime
                        if (pts < 0L) {
                            extractor.advance()
                            continue
                        }
                        if (pts > endUs) break
                        if (pts < startUs) {
                            extractor.advance()
                            continue
                        }
                        val srcTrack = extractor.sampleTrackIndex
                        val dstTrack = trackIndexMap[srcTrack]
                        if (dstTrack != null) {
                            if (basePtsUs < 0L) basePtsUs = pts
                            info.presentationTimeUs = (pts - basePtsUs).coerceAtLeast(0L)
                            @Suppress("DEPRECATION")
                            info.flags = extractor.sampleFlags
                            m.writeSampleData(dstTrack, buf, info)
                            wroteAny = true
                        }
                        extractor.advance()
                    }
                    if (!wroteAny) return null
                    m.stop()
                    muxerStarted = false
                    m.release()
                    muxer = null
                } finally {
                    muxer?.let { m ->
                        if (muxerStarted) {
                            try { m.stop() } catch (_: Exception) { }
                            muxerStarted = false
                        }
                        try { m.release() } catch (_: Exception) { }
                        muxer = null
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val updated = cr.update(destUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                if (updated <= 0) return null
            }
            succeeded = true
            destUri
        } catch (_: Exception) {
            null
        } finally {
            try { extractor.release() } catch (_: Exception) { }
            if (!succeeded) {
                try { cr.delete(destUri, null, null) } catch (_: Exception) { }
            }
        }
    }
}
