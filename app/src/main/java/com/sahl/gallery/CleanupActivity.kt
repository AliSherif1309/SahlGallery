package com.sahl.gallery

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class CleanupActivity : ComponentActivity() {
    private sealed class CleanupRow {
        data class Header(val title: String) : CleanupRow()
        data class Item(val media: MediaItem, val tag: String, val isKeepHint: Boolean = false) : CleanupRow()
    }

    private val selectedItems = LinkedHashMap<Long, MediaItem>()
    private var rows: List<CleanupRow> = emptyList()
    private var previewItems: List<MediaItem> = emptyList()
    private lateinit var statusText: TextView
    private lateinit var scanProgress: ProgressBar
    private lateinit var btnSelectAll: ImageView
    private lateinit var emptyContainer: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var btnTrash: TextView

    private val scanExecutor = Executors.newSingleThreadExecutor()
    private val destroyed = AtomicBoolean(false)
    @Volatile
    private var activeScanCancel: AtomicBoolean? = null

    private val trashLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            selectedItems.clear()
            setResult(RESULT_OK)
            scanStorage()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlUi.applyEdgeToEdge(this)

        val bg = SahlUi.bg(this)
        val textPrimary = SahlUi.text(this)
        val accent = SahlUi.emerald(this)
        val dp = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        SahlCore.applySafeInsets(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
        }
        header.addView(SahlUi.backButton(this, textPrimary) { finish() })
        header.addView(TextView(this).apply {
            text = getString(R.string.cleanup_title)
            textSize = 20f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        btnSelectAll = SahlUi.iconButton(this, R.drawable.ic_sahl_check_all, textPrimary, getString(R.string.select_all)) {
            toggleSelectAll()
        }.apply {
            visibility = View.GONE
        }
        header.addView(btnSelectAll)
        root.addView(header)

        statusText = TextView(this).apply {
            text = getString(R.string.cleanup_scanning)
            textSize = 14f
            SahlUi.applyFont(this, bold = true)
            setTextColor(accent)
            setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (6 * dp).toInt())
        }
        root.addView(statusText)

        scanProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(accent)
            indeterminateTintList = ColorStateList.valueOf(SahlUi.gold(this@CleanupActivity))
            progressBackgroundTintList = ColorStateList.valueOf(SahlUi.line(this@CleanupActivity))
            layoutParams = LinearLayout.LayoutParams(-1, (4 * dp).toInt()).apply {
                setMargins((16 * dp).toInt(), 0, (16 * dp).toInt(), (8 * dp).toInt())
            }
        }
        root.addView(scanProgress)

        emptyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding((32 * dp).toInt(), (48 * dp).toInt(), (32 * dp).toInt(), (48 * dp).toInt())
        }
        emptyContainer.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_sahl_cleaner)
            setColorFilter(accent)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(SahlUi.tonal(this@CleanupActivity))
                setStroke((1 * dp).toInt().coerceAtLeast(1), SahlUi.line(this@CleanupActivity))
            }
            val p = (18 * dp).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams((72 * dp).toInt(), (72 * dp).toInt()).apply {
                bottomMargin = (14 * dp).toInt()
            }
        })
        emptyContainer.addView(TextView(this).apply {
            text = getString(R.string.cleanup_clean)
            textSize = 16.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
        })
        emptyContainer.addView(TextView(this).apply {
            text = getString(R.string.cleanup_clean_hint)
            textSize = 13f
            SahlUi.applyFont(this)
            setTextColor(SahlUi.sub(this@CleanupActivity))
            gravity = Gravity.CENTER
            setPadding(0, (6 * dp).toInt(), 0, 0)
        })

        recycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@CleanupActivity)
            adapter = CleanupAdapter()
            setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
            clipToPadding = false
        }
        val listWrap = FrameLayout(this)
        listWrap.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        listWrap.addView(emptyContainer, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.addView(listWrap, LinearLayout.LayoutParams(-1, 0, 1f))

        btnTrash = SahlUi.pillButton(this, getString(R.string.action_delete), filled = true, danger = true) {
            trashSelected()
        }.apply {
            visibility = View.GONE
        }
        root.addView(btnTrash, LinearLayout.LayoutParams(-1, -2).apply {
            val m = (16 * dp).toInt()
            setMargins(m, (8 * dp).toInt(), m, m)
        })

        setContentView(root)
        scanStorage()
    }

    override fun onDestroy() {
        destroyed.set(true)
        activeScanCancel?.set(true)
        scanExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun scanStorage() {
        activeScanCancel?.set(true)
        val cancelToken = AtomicBoolean(false)
        activeScanCancel = cancelToken

        statusText.text = getString(R.string.cleanup_scanning)
        scanProgress.visibility = View.VISIBLE
        scanProgress.isIndeterminate = true
        emptyContainer.visibility = View.GONE
        btnSelectAll.visibility = View.GONE
        rows = emptyList()
        previewItems = emptyList()
        recycler.adapter?.notifyDataSetChanged()
        btnTrash.visibility = View.GONE

        if (scanExecutor.isShutdown) return
        scanExecutor.execute {
            if (cancelToken.get() || destroyed.get()) return@execute
            val all = MediaRepo.loadAllMedia(this)
            if (cancelToken.get() || destroyed.get()) return@execute

            val result = DuplicateFinder.scanLibrary(this, all) { done, total ->
                if (!cancelToken.get() && !destroyed.get()) {
                    runOnUiThread {
                        if (!cancelToken.get() && !destroyed.get()) {
                            statusText.text = getString(R.string.cleanup_scanning_progress, done, total)
                            if (total > 0) {
                                scanProgress.isIndeterminate = false
                                scanProgress.max = total
                                scanProgress.progress = done.coerceIn(0, total)
                            }
                        }
                    }
                }
            }
            if (cancelToken.get() || destroyed.get()) return@execute

            val large = all.filter { it.sizeBytes >= 20L * 1024L * 1024L }.sortedByDescending { it.sizeBytes }
            val screenshots = all.filter { it.bucket.equals("Screenshots", ignoreCase = true) }

            val builtRows = ArrayList<CleanupRow>()
            if (result.duplicateGroups.isNotEmpty()) {
                builtRows.add(CleanupRow.Header("${getString(R.string.cleanup_duplicates)} (${result.duplicateGroups.sumOf { it.size - 1 }})"))
                result.duplicateGroups.forEachIndexed { gIdx, group ->
                    group.forEachIndexed { idx, item ->
                        val label = if (idx == 0) {
                            "${getString(R.string.cleanup_keep_sharpest)} #${gIdx + 1}"
                        } else {
                            getString(R.string.cleanup_duplicate_num, gIdx + 1)
                        }
                        builtRows.add(CleanupRow.Item(item, label, isKeepHint = idx == 0))
                    }
                }
            }
            if (result.blurryOrDark.isNotEmpty()) {
                builtRows.add(CleanupRow.Header("${getString(R.string.cleanup_blurry)} (${result.blurryOrDark.size})"))
                result.blurryOrDark.take(30).forEach { builtRows.add(CleanupRow.Item(it, it.bucket)) }
            }
            if (large.isNotEmpty()) {
                builtRows.add(CleanupRow.Header("${getString(R.string.cleanup_large)} (${large.size})"))
                large.take(20).forEach { builtRows.add(CleanupRow.Item(it, it.bucket)) }
            }
            if (screenshots.isNotEmpty()) {
                builtRows.add(CleanupRow.Header("${getString(R.string.cleanup_screenshots)} (${screenshots.size})"))
                val ssLabel = getString(R.string.cleanup_screenshots)
                screenshots.take(20).forEach { builtRows.add(CleanupRow.Item(it, ssLabel)) }
            }

            if (cancelToken.get() || destroyed.get()) return@execute

            runOnUiThread {
                if (cancelToken.get() || destroyed.get() || isFinishing || isDestroyed) return@runOnUiThread
                scanProgress.visibility = View.GONE
                selectedItems.clear()
                for (g in result.duplicateGroups) {
                    for (idx in 1 until g.size) {
                        selectedItems[g[idx].id] = g[idx]
                    }
                }
                rows = builtRows
                previewItems = builtRows.mapNotNull { (it as? CleanupRow.Item)?.media }.distinctBy { it.id }
                recycler.adapter?.notifyDataSetChanged()
                if (builtRows.isEmpty()) {
                    statusText.text = getString(R.string.cleanup_clean)
                    emptyContainer.visibility = View.VISIBLE
                    btnSelectAll.visibility = View.GONE
                    btnTrash.visibility = View.GONE
                } else {
                    emptyContainer.visibility = View.GONE
                    btnSelectAll.visibility = View.VISIBLE
                    updateTrashButton()
                }
            }
        }
    }

    private fun toggleSelectAll() {
        val selectable = rows.mapNotNull { row ->
            (row as? CleanupRow.Item)?.takeIf { !it.isKeepHint }?.media
        }.distinctBy { it.id }
        val pool = selectable.ifEmpty { previewItems }
        if (pool.isEmpty()) return
        val allSelected = pool.all { selectedItems.containsKey(it.id) }
        if (allSelected) {
            selectedItems.clear()
        } else {
            selectedItems.clear()
            pool.forEach { selectedItems[it.id] = it }
        }
        updateTrashButton()
        recycler.adapter?.notifyDataSetChanged()
    }

    private fun updateTrashButton() {
        val totalBytes = selectedItems.values.sumOf { it.sizeBytes }
        if (selectedItems.isEmpty()) {
            btnTrash.visibility = View.GONE
            statusText.text = getString(R.string.cleanup_ready)
        } else {
            btnTrash.visibility = View.VISIBLE
            val summary = "${selectedItems.size} · ${MediaRepo.formatBytes(totalBytes)}"
            btnTrash.text = "${getString(R.string.action_delete)} ($summary)"
            statusText.text = getString(R.string.cleanup_reclaimable, MediaRepo.formatBytes(totalBytes))
        }
    }

    private fun trashSelected() {
        val uris = selectedItems.values.map { it.uri }
        if (uris.isEmpty()) return
        try {
            val pi = MediaStore.createTrashRequest(contentResolver, uris, true)
            trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } catch (_: Exception) { }
    }

    private inner class CleanupAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val TYPE_HEADER = 0
        private val TYPE_ITEM = 1

        inner class HeaderVH(val tv: TextView) : RecyclerView.ViewHolder(tv)
        inner class ItemVH(
            val row: LinearLayout,
            val thumb: ImageView,
            val info: LinearLayout,
            val title: TextView,
            val sub: TextView,
            val cb: CheckBox
        ) : RecyclerView.ViewHolder(row) {
            var thumbReq: MediaRepo.ThumbnailRequest? = null
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            if (holder is ItemVH) {
                holder.thumbReq?.cancel()
                holder.thumbReq = null
                holder.thumb.tag = null
            }
            super.onViewRecycled(holder)
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is CleanupRow.Header -> TYPE_HEADER
            is CleanupRow.Item -> TYPE_ITEM
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val c = parent.context
            val dp = c.resources.displayMetrics.density
            if (viewType == TYPE_HEADER) {
                val tv = TextView(c).apply {
                    textSize = 15.5f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(SahlUi.text(c))
                    setPadding(0, (12 * dp).toInt(), 0, (6 * dp).toInt())
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                }
                return HeaderVH(tv)
            }
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = SahlUi.ripplePill(c, SahlUi.card(c), strokeColor = SahlUi.line(c), radiusDp = 14f)
                setPaddingRelative((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
                    bottomMargin = (8 * dp).toInt()
                }
            }
            val thumbRadius = 10f * dp
            val thumb = ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(SahlUi.thumbPlaceholder(c))
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: Outline) {
                        outline.setRoundRect(0, 0, v.width, v.height, thumbRadius)
                    }
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams((52 * dp).toInt(), (52 * dp).toInt())
            }
            val info = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginStart = (10 * dp).toInt()
                    marginEnd = (6 * dp).toInt()
                }
            }
            val title = TextView(c).apply {
                textSize = 13.5f
                SahlUi.applyFont(this, bold = true)
                setTextColor(SahlUi.text(c))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val sub = TextView(c).apply {
                textSize = 12f
                SahlUi.applyFont(this)
                setTextColor(SahlUi.sub(c))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (2 * dp).toInt(), 0, 0)
            }
            info.addView(title)
            info.addView(sub)
            val cb = CheckBox(c).apply {
                buttonTintList = ColorStateList.valueOf(SahlUi.emerald(c))
            }
            row.addView(thumb)
            row.addView(info)
            row.addView(cb)
            return ItemVH(row, thumb, info, title, sub, cb)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val rowModel = rows[position]
            if (holder is HeaderVH && rowModel is CleanupRow.Header) {
                holder.tv.text = rowModel.title
                return
            }
            if (holder is ItemVH && rowModel is CleanupRow.Item) {
                val item = rowModel.media
                holder.title.text = item.name
                holder.sub.text = "${MediaRepo.formatBytes(item.sizeBytes)} · ${rowModel.tag}"
                holder.sub.setTextColor(if (rowModel.isKeepHint) SahlUi.emerald(this@CleanupActivity) else SahlUi.sub(this@CleanupActivity))
                holder.thumbReq?.cancel()
                holder.thumbReq = null
                holder.thumb.tag = item.id
                val cached = MediaRepo.getCachedThumbnail(item.id)
                if (cached != null) {
                    holder.thumb.setImageBitmap(cached)
                } else {
                    holder.thumb.setImageBitmap(null)
                    holder.thumbReq = MediaRepo.loadThumbnailAsync(this@CleanupActivity, item) { id, bmp ->
                        if (holder.thumb.tag == id && bmp != null) {
                            holder.thumb.post { if (holder.thumb.tag == id) holder.thumb.setImageBitmap(bmp) }
                        }
                    }
                }
                holder.cb.setOnCheckedChangeListener(null)
                holder.cb.isChecked = selectedItems.containsKey(item.id)
                holder.cb.setOnCheckedChangeListener { _, checked ->
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnCheckedChangeListener
                    val current = (rows.getOrNull(pos) as? CleanupRow.Item)?.media ?: return@setOnCheckedChangeListener
                    if (checked) selectedItems[current.id] = current else selectedItems.remove(current.id)
                    updateTrashButton()
                }
                val openPreview = View.OnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@OnClickListener
                    val current = (rows.getOrNull(pos) as? CleanupRow.Item)?.media ?: return@OnClickListener
                    val list = previewItems.ifEmpty { listOf(current) }
                    val idx = list.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
                    ViewerActivity.pendingItems = list
                    startActivity(Intent(this@CleanupActivity, ViewerActivity::class.java).putExtra("index", idx))
                }
                holder.thumb.setOnClickListener(openPreview)
                holder.info.setOnClickListener(openPreview)
            }
        }
    }
}
