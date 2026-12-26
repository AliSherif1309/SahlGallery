package com.sahl.gallery

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

class TrashActivity : ComponentActivity() {
    private var items = listOf<TrashedItem>()
    private val selectedIds = LinkedHashSet<Long>()
    private lateinit var recycler: RecyclerView
    private lateinit var emptyContainer: LinearLayout
    private lateinit var subtitleText: TextView
    private lateinit var btnSelectAll: ImageView
    private lateinit var actionsBar: LinearLayout
    private lateinit var btnRestore: TextView
    private lateinit var btnDeleteForever: TextView
    private lateinit var btnEmptyTrash: TextView
    private var tileSizePx: Int = 0
    private val trashExecutor = Executors.newSingleThreadExecutor()

    private val trashActionLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            selectedIds.clear()
            setResult(RESULT_OK)
            loadTrash()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlUi.applyEdgeToEdge(this)

        val bg = SahlUi.bg(this)
        val textPrimary = SahlUi.text(this)
        val textSecondary = SahlUi.sub(this)
        val dp = resources.displayMetrics.density
        tileSizePx = computeTileSize()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        SahlCore.applySafeInsets(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        header.addView(SahlUi.backButton(this, textPrimary) { finish() })
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (6 * dp).toInt() }
        }
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.trash_title)
            textSize = 20f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        subtitleText = TextView(this).apply {
            textSize = 12f
            SahlUi.applyFont(this)
            setTextColor(textSecondary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        titleCol.addView(subtitleText)
        header.addView(titleCol)
        btnSelectAll = SahlUi.iconButton(this, R.drawable.ic_sahl_check_all, textPrimary, getString(R.string.select_all)) {
            toggleSelectAll()
        }.apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(SahlUi.dp(this@TrashActivity, 38f), SahlUi.dp(this@TrashActivity, 38f)).apply {
                marginEnd = (6 * dp).toInt()
            }
        }
        header.addView(btnSelectAll)
        btnEmptyTrash = SahlUi.pillButton(
            c = this,
            label = getString(R.string.trash_empty_all),
            filled = false,
            danger = true,
            compact = true
        ) {
            if (items.isNotEmpty()) {
                try {
                    val uris = items.map { it.media.uri }
                    val pi = MediaStore.createDeleteRequest(contentResolver, uris)
                    trashActionLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } catch (_: Exception) { }
            }
        }.apply {
            visibility = View.GONE
        }
        header.addView(btnEmptyTrash)
        root.addView(header)

        emptyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding((32 * dp).toInt(), (48 * dp).toInt(), (32 * dp).toInt(), (48 * dp).toInt())
        }
        emptyContainer.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_sahl_bin)
            setColorFilter(SahlUi.emerald(this@TrashActivity))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(SahlUi.tonal(this@TrashActivity))
                setStroke((1 * dp).toInt().coerceAtLeast(1), SahlUi.line(this@TrashActivity))
            }
            val p = (18 * dp).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams((72 * dp).toInt(), (72 * dp).toInt()).apply {
                bottomMargin = (14 * dp).toInt()
            }
        })
        emptyContainer.addView(TextView(this).apply {
            text = getString(R.string.trash_empty)
            textSize = 16.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
        })
        emptyContainer.addView(TextView(this).apply {
            text = getString(R.string.trash_empty_hint)
            textSize = 13f
            SahlUi.applyFont(this)
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            setPadding(0, (6 * dp).toInt(), 0, 0)
        })

        recycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@TrashActivity, 3)
            adapter = TrashAdapter()
        }
        val listWrap = FrameLayout(this)
        listWrap.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        listWrap.addView(emptyContainer, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.addView(listWrap, LinearLayout.LayoutParams(-1, 0, 1f))

        actionsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt())
        }
        btnRestore = SahlUi.pillButton(this, getString(R.string.trash_restore), filled = true) {
            val uris = items.filter { it.media.id in selectedIds }.map { it.media.uri }
            if (uris.isNotEmpty()) {
                try {
                    val pi = MediaStore.createTrashRequest(contentResolver, uris, false)
                    trashActionLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } catch (_: Exception) { }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (8 * dp).toInt() }
        }
        btnDeleteForever = SahlUi.pillButton(this, getString(R.string.trash_delete_forever), filled = true, danger = true) {
            val uris = items.filter { it.media.id in selectedIds }.map { it.media.uri }
            if (uris.isNotEmpty()) {
                try {
                    val pi = MediaStore.createDeleteRequest(contentResolver, uris)
                    trashActionLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } catch (_: Exception) { }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        actionsBar.addView(btnRestore)
        actionsBar.addView(btnDeleteForever)
        root.addView(actionsBar)

        setContentView(root)
        loadTrash()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        tileSizePx = computeTileSize()
        for (i in 0 until recycler.childCount) {
            val child = recycler.getChildAt(i)
            val lp = child.layoutParams
            if (lp != null && (lp.width != tileSizePx || lp.height != tileSizePx)) {
                lp.width = tileSizePx
                lp.height = tileSizePx
                child.layoutParams = lp
            }
        }
        recycler.recycledViewPool.clear()
        recycler.adapter?.notifyDataSetChanged()
    }

    override fun onDestroy() {
        trashExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun computeTileSize(): Int =
        (resources.displayMetrics.widthPixels / 3).coerceAtLeast(1)

    private fun updateHeaderAndActions() {
        actionsBar.visibility = if (selectedIds.isEmpty()) View.GONE else View.VISIBLE
        if (items.isEmpty()) {
            subtitleText.visibility = View.GONE
        } else if (selectedIds.isNotEmpty()) {
            subtitleText.text = getString(R.string.selected_count, selectedIds.size)
            subtitleText.visibility = View.VISIBLE
        } else {
            subtitleText.text = getString(R.string.items_count, items.size)
            subtitleText.visibility = View.VISIBLE
        }
    }

    private fun toggleSelectAll() {
        if (items.isEmpty()) return
        if (selectedIds.size >= items.size) {
            selectedIds.clear()
        } else {
            items.forEach { selectedIds.add(it.media.id) }
        }
        updateHeaderAndActions()
        recycler.adapter?.notifyDataSetChanged()
    }

    private fun loadTrash() {
        if (trashExecutor.isShutdown) return
        trashExecutor.execute {
            val loaded = MediaRepo.loadTrashedMedia(this)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                items = loaded
                val loadedIds = loaded.mapTo(HashSet()) { it.media.id }
                selectedIds.retainAll(loadedIds)
                emptyContainer.visibility = if (loaded.isEmpty()) View.VISIBLE else View.GONE
                recycler.visibility = if (loaded.isEmpty()) View.GONE else View.VISIBLE
                btnEmptyTrash.visibility = if (loaded.isEmpty()) View.GONE else View.VISIBLE
                btnSelectAll.visibility = if (loaded.isEmpty()) View.GONE else View.VISIBLE
                updateHeaderAndActions()
                recycler.adapter?.notifyDataSetChanged()
            }
        }
    }

    private inner class TrashAdapter : RecyclerView.Adapter<TrashAdapter.VH>() {
        inner class VH(val frame: FrameLayout, val img: ImageView, val days: TextView, val check: TextView) : RecyclerView.ViewHolder(frame) {
            var thumbReq: MediaRepo.ThumbnailRequest? = null
        }

        override fun getItemCount(): Int = items.size

        override fun onViewRecycled(holder: VH) {
            holder.thumbReq?.cancel()
            holder.thumbReq = null
            holder.img.tag = null
            super.onViewRecycled(holder)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = parent.resources.displayMetrics.density
            val size = tileSizePx
            val frame = FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(size, size)
                setPadding((1 * dp).toInt(), (1 * dp).toInt(), (1 * dp).toInt(), (1 * dp).toInt())
                foreground = SahlUi.ripplePill(parent.context, Color.TRANSPARENT, radiusDp = 2f)
            }
            val img = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(SahlUi.thumbPlaceholder(parent.context))
            }
            frame.addView(img, FrameLayout.LayoutParams(-1, -1))
            val days = TextView(parent.context).apply {
                textSize = 10f
                SahlUi.applyFont(this, bold = true)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(SahlUi.scrim(parent.context))
                    cornerRadius = 6 * dp
                }
                setPadding((5 * dp).toInt(), (2 * dp).toInt(), (5 * dp).toInt(), (2 * dp).toInt())
            }
            frame.addView(days, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                marginStart = (4 * dp).toInt()
                bottomMargin = (4 * dp).toInt()
            })
            val check = TextView(parent.context).apply {
                text = "✓"
                textSize = 12f
                SahlUi.applyFont(this, bold = true)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(SahlUi.emerald(parent.context))
                    setStroke((1.5f * dp).toInt().coerceAtLeast(1), SahlUi.gold(parent.context))
                }
            }
            frame.addView(check, FrameLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt(), Gravity.TOP or Gravity.END).apply {
                topMargin = (6 * dp).toInt()
                marginEnd = (6 * dp).toInt()
            })
            return VH(frame, img, days, check)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val lp = holder.frame.layoutParams
            if (lp != null && (lp.width != tileSizePx || lp.height != tileSizePx)) {
                lp.width = tileSizePx
                lp.height = tileSizePx
                holder.frame.layoutParams = lp
            }
            val item = items[position]
            val selected = item.media.id in selectedIds
            holder.check.visibility = if (selected) View.VISIBLE else View.GONE
            holder.img.alpha = if (selected) 0.65f else 1f
            holder.days.text = getString(R.string.trash_days_left, item.daysRemaining)
            holder.thumbReq?.cancel()
            holder.thumbReq = null
            holder.img.tag = item.media.id
            val cached = MediaRepo.getCachedThumbnail(item.media.id)
            if (cached != null) {
                holder.img.setImageBitmap(cached)
            } else {
                holder.img.setImageBitmap(null)
                holder.thumbReq = MediaRepo.loadThumbnailAsync(this@TrashActivity, item.media) { id, bmp ->
                    if (holder.img.tag == id && bmp != null) {
                        holder.img.post { if (holder.img.tag == id) holder.img.setImageBitmap(bmp) }
                    }
                }
            }
            holder.frame.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val current = items.getOrNull(pos) ?: return@setOnClickListener
                if (current.media.id in selectedIds) selectedIds.remove(current.media.id) else selectedIds.add(current.media.id)
                updateHeaderAndActions()
                notifyItemChanged(pos)
            }
        }
    }
}
