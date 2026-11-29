package com.sahl.gallery

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import java.io.File
import java.util.concurrent.Executors

class ViewerActivity : ComponentActivity() {
    companion object {
        var pendingItems: List<MediaItem> = emptyList()
        var knownAlbumNames: List<String> = emptyList()
    }

    private var items: MutableList<MediaItem> = mutableListOf()
    private var favorites: MutableSet<Long> = mutableSetOf()
    private lateinit var pager: ViewPager2
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var btnFav: TextView
    private lateinit var btnEdit: TextView
    private var chromeVisible = true
    private var pendingVaultFile: File? = null
    private val viewerExecutor = Executors.newFixedThreadPool(2)
    private val activeVideoViews = HashMap<Int, VideoView>()

    private val trashLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            if (pendingVaultFile != null) {
                pendingVaultFile = null
                Toast.makeText(this, R.string.vault_added, Toast.LENGTH_SHORT).show()
            }
            val pos = pager.currentItem
            if (pos in items.indices) {
                items.removeAt(pos)
                if (items.isEmpty()) {
                    setResult(RESULT_OK)
                    finish()
                } else {
                    pager.adapter?.notifyItemRemoved(pos)
                    updateHeader()
                    setResult(RESULT_OK)
                }
            }
        } else {
            pendingVaultFile?.delete()
            pendingVaultFile = null
        }
    }

    private val editLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            setResult(RESULT_OK)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        favorites = MediaRepo.getFavorites(this)

        val externalUri: Uri? = intent.data
        val startIndex = intent.getIntExtra("index", 0)
        items = if (pendingItems.isNotEmpty() && externalUri == null) {
            pendingItems.toMutableList()
        } else if (externalUri != null) {
            val mime = intent.type ?: contentResolver.getType(externalUri) ?: "image/*"
            mutableListOf(
                MediaItem(
                    id = System.currentTimeMillis(),
                    uriString = externalUri.toString(),
                    name = externalUri.lastPathSegment ?: "media",
                    bucket = "",
                    dateAddedSec = System.currentTimeMillis() / 1000L,
                    sizeBytes = 0L,
                    durationMs = 0L,
                    isVideo = mime.startsWith("video"),
                    mimeType = mime
                )
            )
        } else {
            finish()
            return
        }

        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        pager = ViewPager2(this).apply {
            adapter = ViewerAdapter()
            offscreenPageLimit = 1
            setPageTransformer { page, position ->
                val absPos = kotlin.math.abs(position).coerceIn(0f, 1f)
                page.alpha = 1f - absPos * 0.25f
                val s = 1f - absPos * 0.05f
                page.scaleX = s
                page.scaleY = s
            }
            setCurrentItem(startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)), false)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    updateHeader()
                    activeVideoViews.forEach { (pos, vv) ->
                        if (pos != position && vv.isPlaying) {
                            vv.pause()
                        }
                    }
                }
            })
        }
        root.addView(pager, FrameLayout.LayoutParams(-1, -1))

        // Top Bar
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        topBar.addView(TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (14 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener { finish() }
        })
        titleText = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        topBar.addView(titleText)
        topBar.addView(TextView(this).apply {
            text = "⋮"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding((12 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener { showMoreMenu() }
        })
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Bottom Bar
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(160, 0, 0, 0))
            setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
        }
        fun actionBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
            setOnClickListener { onClick() }
        }
        btnFav = actionBtn("♡ ${getString(R.string.action_favorite)}") { toggleFav() }
        btnEdit = actionBtn(getString(R.string.action_edit)) { openEditor() }
        val btnShare = actionBtn("↗ ${getString(R.string.action_share)}") { showShareSheet() }
        val btnInfo = actionBtn("ⓘ ${getString(R.string.action_info)}") { showInfo() }
        val btnDelete = actionBtn(getString(R.string.action_delete)) { trashCurrent() }

        bottomBar.addView(btnFav)
        bottomBar.addView(btnEdit)
        bottomBar.addView(btnShare)
        bottomBar.addView(btnInfo)
        bottomBar.addView(btnDelete)
        root.addView(bottomBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val ins = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            topBar.setPadding((12 * dp).toInt() + ins.left, (10 * dp).toInt() + ins.top, (12 * dp).toInt() + ins.right, (10 * dp).toInt())
            bottomBar.setPadding((8 * dp).toInt() + ins.left, (10 * dp).toInt(), (8 * dp).toInt() + ins.right, (10 * dp).toInt() + ins.bottom)
            insets
        }
        root.requestApplyInsets()

        setContentView(root)
        updateHeader()
    }

    override fun onPause() {
        activeVideoViews.values.forEach { vv ->
            try { if (vv.isPlaying) vv.pause() } catch (_: Exception) { }
        }
        super.onPause()
    }

    override fun onDestroy() {
        activeVideoViews.values.forEach { vv ->
            try { vv.stopPlayback() } catch (_: Exception) { }
        }
        activeVideoViews.clear()
        viewerExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun currentItem(): MediaItem? = items.getOrNull(pager.currentItem)

    private fun updateHeader() {
        val item = currentItem() ?: return
        titleText.text = item.name
        val isFav = favorites.contains(item.id)
        btnFav.text = if (isFav) "♥ ${getString(R.string.action_favorite)}" else "♡ ${getString(R.string.action_favorite)}"
        btnEdit.visibility = if (item.isVideo) View.GONE else View.VISIBLE
    }

    private fun toggleChrome() {
        chromeVisible = !chromeVisible
        val v = if (chromeVisible) View.VISIBLE else View.GONE
        topBar.visibility = v
        bottomBar.visibility = v
    }

    private fun toggleFav() {
        val item = currentItem() ?: return
        val added = MediaRepo.toggleFavorite(this, item.id)
        if (added) favorites.add(item.id) else favorites.remove(item.id)
        updateHeader()
        setResult(RESULT_OK)
    }

    private fun openEditor() {
        val item = currentItem() ?: return
        if (item.isVideo) return
        editLauncher.launch(Intent(this, EditorActivity::class.java).setData(item.uri))
    }

    private fun showShareSheet() {
        val item = currentItem() ?: return
        if (item.isVideo) {
            MediaRepo.shareUri(this, item.uri, item.mimeType)
            return
        }
        val opts = arrayOf(
            getString(R.string.share_original),
            getString(R.string.share_clean),
            getString(R.string.share_compress)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.action_share)
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> MediaRepo.shareUri(this, item.uri, item.mimeType)
                    1 -> Thread {
                        val cleanUri = ImageExportHelper.stripMetadataToCache(this, item)
                        runOnUiThread {
                            if (cleanUri != null) MediaRepo.shareUri(this, cleanUri, "image/jpeg")
                            else Toast.makeText(this, "Export failed", Toast.LENGTH_SHORT).show()
                        }
                    }.start()
                    2 -> showCompressDialog(item, shareAfter = true)
                }
            }.show()
    }

    private fun showCompressDialog(item: MediaItem, shareAfter: Boolean) {
        val dp = resources.displayMetrics.density
        val presets = arrayOf(
            CompressPreset.UNDER_500KB.label,
            CompressPreset.UNDER_1MB.label,
            CompressPreset.MAX_1080P.label,
            CompressPreset.CUSTOM.label
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.compress_title)
            .setItems(presets) { _, which ->
                val preset = CompressPreset.entries[which]
                if (preset == CompressPreset.CUSTOM) {
                    var q = 80
                    val box = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (8 * dp).toInt())
                    }
                    val lbl = TextView(this).apply { text = "Quality: 80%" }
                    val sb = SeekBar(this).apply {
                        max = 90
                        progress = 70
                        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                                q = p + 10
                                lbl.text = "Quality: $q%"
                            }
                            override fun onStartTrackingTouch(s: SeekBar?) {}
                            override fun onStopTrackingTouch(s: SeekBar?) {}
                        })
                    }
                    box.addView(lbl)
                    box.addView(sb)
                    AlertDialog.Builder(this)
                        .setTitle(R.string.compress_title)
                        .setView(box)
                        .setPositiveButton(if (shareAfter) R.string.action_share else R.string.compress_save_copy) { _, _ ->
                            runCompress(item, preset, q, !shareAfter)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    runCompress(item, preset, 85, !shareAfter)
                }
            }.show()
    }

    private fun runCompress(item: MediaItem, preset: CompressPreset, quality: Int, saveToGallery: Boolean) {
        Thread {
            val res = ImageExportHelper.compressImage(this, item, preset, quality, saveToGallery)
            runOnUiThread {
                if (res == null) {
                    Toast.makeText(this, "Compression failed", Toast.LENGTH_SHORT).show()
                } else if (saveToGallery) {
                    Toast.makeText(this, getString(R.string.compress_saved, MediaRepo.formatBytes(res.sizeBytes)), Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK)
                } else {
                    MediaRepo.shareUri(this, res.uri, "image/jpeg")
                }
            }
        }.start()
    }

    private fun showInfo() {
        val item = currentItem() ?: return
        val details = MediaRepo.readExifDetails(this, item)
        val b = AlertDialog.Builder(this)
            .setTitle(R.string.action_info)
            .setMessage(details.summary)
            .setPositiveButton(android.R.string.ok, null)
        details.latLong?.let { ll ->
            b.setNeutralButton(R.string.open_in_maps) { _, _ ->
                try {
                    val geo = Uri.parse("geo:${ll[0]},${ll[1]}?q=${ll[0]},${ll[1]}")
                    startActivity(Intent(Intent.ACTION_VIEW, geo))
                } catch (_: Exception) { }
            }
        }
        b.show()
    }

    private fun trashCurrent() {
        val item = currentItem() ?: return
        try {
            val pi = MediaStore.createTrashRequest(contentResolver, listOf(item.uri), true)
            trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } catch (_: Exception) {
            Toast.makeText(this, "Cannot delete this item", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pickAlbumAndTransfer(item: MediaItem, moveAfterCopy: Boolean) {
        val albums = (knownAlbumNames + listOf("SahlGallery", "Camera", "Pictures"))
            .distinct()
            .filter { it.isNotBlank() }
        val choices = albums + getString(R.string.new_album)
        AlertDialog.Builder(this)
            .setTitle(if (moveAfterCopy) R.string.action_move_to else R.string.action_copy_to)
            .setItems(choices.toTypedArray()) { _, idx ->
                if (idx == choices.lastIndex) {
                    val input = EditText(this).apply { hint = getString(R.string.new_album_hint) }
                    AlertDialog.Builder(this)
                        .setTitle(R.string.new_album)
                        .setView(input)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            val name = input.text.toString().trim()
                            if (name.isNotEmpty()) executeTransfer(item, name, moveAfterCopy)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    executeTransfer(item, choices[idx], moveAfterCopy)
                }
            }.show()
    }

    private fun executeTransfer(item: MediaItem, targetAlbum: String, moveAfterCopy: Boolean) {
        Thread {
            val dest = MediaRepo.copyToAlbum(this, item, targetAlbum)
            runOnUiThread {
                if (dest != null) {
                    setResult(RESULT_OK)
                    if (moveAfterCopy) {
                        Toast.makeText(this, getString(R.string.moved_to_album, targetAlbum), Toast.LENGTH_SHORT).show()
                        trashCurrent()
                    } else {
                        Toast.makeText(this, getString(R.string.copied_to_album, targetAlbum), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    private fun showMoreMenu() {
        val item = currentItem() ?: return
        val opts = mutableListOf(
            getString(R.string.action_move_to),
            getString(R.string.action_copy_to),
            getString(R.string.action_lock)
        )
        if (!item.isVideo) {
            opts.add(getString(R.string.compress_title))
            opts.add(getString(R.string.action_wallpaper))
        }
        AlertDialog.Builder(this)
            .setItems(opts.toTypedArray()) { _, which ->
                when (opts[which]) {
                    getString(R.string.action_move_to) -> pickAlbumAndTransfer(item, moveAfterCopy = true)
                    getString(R.string.action_copy_to) -> pickAlbumAndTransfer(item, moveAfterCopy = false)
                    getString(R.string.compress_title) -> showCompressDialog(item, shareAfter = false)
                    getString(R.string.action_lock) -> {
                        if (viewerExecutor.isShutdown) return@setItems
                        viewerExecutor.execute {
                            val vaultFile = MediaRepo.moveToVault(this, item)
                            runOnUiThread {
                                if (vaultFile != null) {
                                    pendingVaultFile = vaultFile
                                    trashCurrent()
                                }
                            }
                        }
                    }
                    getString(R.string.action_wallpaper) -> {
                        Thread {
                            val bmp = MediaRepo.decodeSampledBitmap(this, item.uri, 8_000_000L)
                            if (bmp != null) {
                                WallpaperManager.getInstance(this).setBitmap(bmp)
                                bmp.recycle()
                                runOnUiThread { Toast.makeText(this, R.string.wallpaper_set, Toast.LENGTH_SHORT).show() }
                            }
                        }.start()
                    }
                }
            }.show()
    }

    private fun showTrimDialog(item: MediaItem, durationMs: Long) {
        val totalMs = durationMs.coerceAtLeast(2000L)
        val dp = resources.displayMetrics.density
        var startMs = 0L
        var endMs = totalMs
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (8 * dp).toInt())
        }
        val infoLabel = TextView(this).apply {
            text = "${MediaRepo.formatDuration(startMs)} – ${MediaRepo.formatDuration(endMs)}"
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, (8 * dp).toInt())
        }
        val sbStart = SeekBar(this).apply {
            max = (totalMs / 1000L).toInt().coerceAtLeast(1)
            progress = 0
        }
        val sbEnd = SeekBar(this).apply {
            max = sbStart.max
            progress = sbStart.max
        }
        val updateLbl = {
            infoLabel.text = "${MediaRepo.formatDuration(startMs)} – ${MediaRepo.formatDuration(endMs)}"
        }
        sbStart.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                startMs = (p * 1000L).coerceAtMost((endMs - 1000L).coerceAtLeast(0L))
                updateLbl()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        sbEnd.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                endMs = (p * 1000L).coerceAtLeast((startMs + 1000L).coerceAtMost(totalMs))
                updateLbl()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        box.addView(infoLabel)
        box.addView(TextView(this).apply { text = getString(R.string.video_trim_start) })
        box.addView(sbStart)
        box.addView(TextView(this).apply { text = getString(R.string.video_trim_end) })
        box.addView(sbEnd)

        AlertDialog.Builder(this)
            .setTitle(R.string.video_trim_title)
            .setView(box)
            .setPositiveButton(R.string.editor_apply) { _, _ ->
                Thread {
                    val out = VideoTrimmer.trimLossless(this, item.uri, startMs, endMs)
                    runOnUiThread {
                        if (out != null) {
                            Toast.makeText(this, R.string.video_trimmed, Toast.LENGTH_SHORT).show()
                            setResult(RESULT_OK)
                        } else {
                            Toast.makeText(this, "Trim failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    inner class ViewerAdapter : RecyclerView.Adapter<ViewerAdapter.VH>() {
        inner class VH(val container: FrameLayout) : RecyclerView.ViewHolder(container) {
            var ownedBitmap: Bitmap? = null
            var boundPosition: Int = -1
            var videoView: VideoView? = null
            var handler: Handler? = null

            fun cleanup() {
                handler?.removeCallbacksAndMessages(null)
                handler = null
                videoView?.let { vv ->
                    try { vv.stopPlayback() } catch (_: Exception) { }
                }
                videoView = null
                if (boundPosition >= 0) {
                    activeVideoViews.remove(boundPosition)
                    boundPosition = -1
                }
                container.removeAllViews()
                ownedBitmap?.let { bmp ->
                    if (!bmp.isRecycled) bmp.recycle()
                }
                ownedBitmap = null
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val box = FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(-1, -1)
                setBackgroundColor(Color.BLACK)
            }
            return VH(box)
        }

        override fun getItemCount(): Int = items.size

        override fun onViewRecycled(holder: VH) {
            holder.cleanup()
            super.onViewRecycled(holder)
        }

        override fun onViewDetachedFromWindow(holder: VH) {
            holder.videoView?.let { vv ->
                try { if (vv.isPlaying) vv.pause() } catch (_: Exception) { }
            }
            super.onViewDetachedFromWindow(holder)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.cleanup()
            holder.boundPosition = position
            val item = items[position]
            holder.container.tag = item.id
            if (item.isVideo) {
                val ctx = holder.container.context
                val dp = ctx.resources.displayMetrics.density
                val handler = Handler(Looper.getMainLooper())
                holder.handler = handler
                var mediaPlayer: MediaPlayer? = null
                var isMuted = false
                val speeds = floatArrayOf(0.5f, 1.0f, 1.5f, 2.0f)
                var speedIdx = 1
                var videoDurMs = item.durationMs.coerceAtLeast(1000L)

                val vv = VideoView(ctx).apply {
                    setVideoURI(item.uri)
                }
                holder.videoView = vv
                activeVideoViews[position] = vv
                holder.container.addView(vv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

                val seekToast = TextView(ctx).apply {
                    visibility = View.GONE
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        setColor(0xAA000000.toInt())
                        cornerRadius = 16 * dp
                    }
                    setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
                }
                holder.container.addView(seekToast, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

                val overlay = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.argb(150, 0, 0, 0))
                    setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
                }
                val seekRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val tvCur = TextView(ctx).apply { text = "0:00"; textSize = 11.5f; setTextColor(Color.WHITE) }
                val tvTotal = TextView(ctx).apply { text = MediaRepo.formatDuration(videoDurMs); textSize = 11.5f; setTextColor(Color.LTGRAY) }
                val sb = SeekBar(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                            if (fromUser) {
                                vv.seekTo(p)
                                tvCur.text = MediaRepo.formatDuration(p.toLong())
                            }
                        }
                        override fun onStartTrackingTouch(s: SeekBar?) {}
                        override fun onStopTrackingTouch(s: SeekBar?) {}
                    })
                }
                seekRow.addView(tvCur)
                seekRow.addView(sb)
                seekRow.addView(tvTotal)
                overlay.addView(seekRow)

                val ctrlRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(0, (4 * dp).toInt(), 0, 0)
                }
                fun vBtn(lbl: String, onClick: (TextView) -> Unit): TextView = TextView(ctx).apply {
                    text = lbl
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                    setOnClickListener { onClick(this) }
                }
                val btnPlay = vBtn("⏸") { b ->
                    if (vv.isPlaying) {
                        vv.pause()
                        b.text = "▶"
                    } else {
                        vv.start()
                        b.text = "⏸"
                    }
                }
                val btnMute = vBtn("🔊") { b ->
                    isMuted = !isMuted
                    val vol = if (isMuted) 0f else 1f
                    mediaPlayer?.setVolume(vol, vol)
                    b.text = if (isMuted) "🔇" else "🔊"
                }
                val btnSpeed = vBtn("1×") { b ->
                    speedIdx = (speedIdx + 1) % speeds.size
                    val sp = speeds[speedIdx]
                    b.text = "${if (sp == 1f) "1" else sp}×"
                    try {
                        mediaPlayer?.let { mp ->
                            mp.playbackParams = mp.playbackParams.setSpeed(sp)
                        }
                    } catch (_: Exception) { }
                }
                val btnFrame = vBtn("📷 ${getString(R.string.video_save_frame)}") {
                    val posMs = vv.currentPosition.toLong().coerceAtLeast(0L)
                    Thread {
                        val u = VideoTrimmer.saveVideoFrame(this@ViewerActivity, item.uri, posMs)
                        runOnUiThread {
                            if (u != null) {
                                Toast.makeText(this@ViewerActivity, R.string.video_frame_saved, Toast.LENGTH_SHORT).show()
                                setResult(RESULT_OK)
                            }
                        }
                    }.start()
                }
                val btnTrim = vBtn("✂ ${getString(R.string.video_trim)}") {
                    vv.pause()
                    btnPlay.text = "▶"
                    showTrimDialog(item, videoDurMs)
                }
                ctrlRow.addView(btnPlay)
                ctrlRow.addView(btnMute)
                ctrlRow.addView(btnSpeed)
                ctrlRow.addView(btnFrame)
                ctrlRow.addView(btnTrim)
                overlay.addView(ctrlRow)

                holder.container.addView(overlay, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                    bottomMargin = (68 * dp).toInt()
                })

                val tick = object : Runnable {
                    override fun run() {
                        if (vv.isAttachedToWindow) {
                            val pos = vv.currentPosition
                            sb.progress = pos
                            tvCur.text = MediaRepo.formatDuration(pos.toLong())
                            handler.postDelayed(this, 300L)
                        }
                    }
                }

                vv.setOnPreparedListener { mp ->
                    mediaPlayer = mp
                    mp.isLooping = true
                    videoDurMs = mp.duration.toLong().coerceAtLeast(1000L)
                    sb.max = videoDurMs.toInt()
                    tvTotal.text = MediaRepo.formatDuration(videoDurMs)
                    vv.start()
                    handler.post(tick)
                }

                val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        toggleChrome()
                        overlay.visibility = if (chromeVisible) View.VISIBLE else View.GONE
                        return true
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        val forward = e.x > holder.container.width / 2f
                        val delta = if (forward) 10_000 else -10_000
                        val target = (vv.currentPosition + delta).coerceIn(0, videoDurMs.toInt())
                        vv.seekTo(target)
                        seekToast.text = if (forward) "+10s ⏩" else "⏪ -10s"
                        seekToast.visibility = View.VISIBLE
                        handler.postDelayed({ seekToast.visibility = View.GONE }, 700L)
                        return true
                    }
                })
                holder.container.setOnTouchListener { _, ev ->
                    gd.onTouchEvent(ev)
                    true
                }
            } else {
                val zv = ZoomImageView(holder.container.context).apply {
                    onSingleTap = { toggleChrome() }
                }
                val thumb = MediaRepo.getCachedThumbnail(item.id)
                if (thumb != null) {
                    zv.setImageBitmap(thumb)
                }
                holder.container.addView(zv, FrameLayout.LayoutParams(-1, -1))
                if (!viewerExecutor.isShutdown) {
                    viewerExecutor.execute {
                        val bmp = MediaRepo.decodeSampledBitmap(this@ViewerActivity, item.uri)
                        runOnUiThread {
                            if (bmp != null) {
                                if (holder.container.tag == item.id && !isFinishing && !isDestroyed) {
                                    holder.ownedBitmap = bmp
                                    zv.setImageBitmap(bmp)
                                } else {
                                    bmp.recycle()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
