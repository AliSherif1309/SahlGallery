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
            val cr = context.contentResolver
            val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            cr.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            uri
        } catch (_: Exception) {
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
            muxer = MediaMuxer(outPfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) muxer.setOrientationHint(rotation)

            val trackIndexMap = HashMap<Int, Int>()
            var maxBufSize = 256 * 1024
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    trackIndexMap[i] = muxer.addTrack(fmt)
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxBufSize = maxOf(maxBufSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            }
            if (trackIndexMap.isEmpty()) {
                outPfd.close()
                return null
            }

            muxer.start()
            val startUs = startMs * 1000L
            val endUs = endMs * 1000L
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val buf = ByteBuffer.allocate(maxBufSize)
            val info = MediaCodec.BufferInfo()
            while (true) {
                info.offset = 0
                info.size = extractor.readSampleData(buf, 0)
                if (info.size < 0) break
                val pts = extractor.sampleTime
                if (pts > endUs) break
                val srcTrack = extractor.sampleTrackIndex
                val dstTrack = trackIndexMap[srcTrack]
                if (dstTrack != null) {
                    info.presentationTimeUs = (pts - startUs).coerceAtLeast(0L)
                    @Suppress("DEPRECATION")
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(dstTrack, buf, info)
                }
                extractor.advance()
            }
            muxer.stop()
            muxer.release()
            muxer = null
            outPfd.close()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cr.update(destUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            destUri
        } catch (_: Exception) {
            try { muxer?.release() } catch (_: Exception) { }
            try { cr.delete(destUri, null, null) } catch (_: Exception) { }
            null
        } finally {
            try { extractor.release() } catch (_: Exception) { }
        }
    }
}
