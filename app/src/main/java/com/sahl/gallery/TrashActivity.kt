package com.sahl.gallery

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

class TrashActivity : ComponentActivity() {
    private var items = listOf<TrashedItem>()
    private val selectedIds = LinkedHashSet<Long>()
    private lateinit var recycler: RecyclerView
    private lateinit var emptyText: TextView
    private lateinit var actionsBar: LinearLayout
    private lateinit var btnRestore: Button
    private lateinit var btnDeleteForever: Button
    private lateinit var btnEmptyTrash: TextView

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
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val bg = if (dark) Color.parseColor("#0B110F") else Color.parseColor("#F7F5EE")
        val textPrimary = if (dark) Color.WHITE else Color.parseColor("#111C18")
        val textSecondary = if (dark) Color.parseColor("#9AA3AB") else Color.parseColor("#5C666F")
        val accent = Color.parseColor("#0E6B4E")
        val dp = resources.displayMetrics.density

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
        header.addView(TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(textPrimary)
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (14 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = getString(R.string.trash_title)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        btnEmptyTrash = TextView(this).apply {
            text = getString(R.string.trash_empty_all)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#D32F2F"))
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            setOnClickListener {
                if (items.isNotEmpty()) {
                    val uris = items.map { it.media.uri }
                    val pi = MediaStore.createDeleteRequest(contentResolver, uris)
                    trashActionLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                }
            }
        }
        header.addView(btnEmptyTrash)
        root.addView(header)

        emptyText = TextView(this).apply {
            text = getString(R.string.trash_empty)
            textSize = 15f
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding((24 * dp).toInt(), (48 * dp).toInt(), (24 * dp).toInt(), (48 * dp).toInt())
        }
        root.addView(emptyText)

        recycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@TrashActivity, 3)
            adapter = TrashAdapter()
        }
        root.addView(recycler, LinearLayout.LayoutParams(-1, 0, 1f))

        actionsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt())
        }
        btnRestore = Button(this).apply {
            text = getString(R.string.trash_restore)
            setBackgroundColor(accent)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (8 * dp).toInt() }
            setOnClickListener {
                val uris = items.filter { it.media.id in selectedIds }.map { it.media.uri }
                if (uris.isNotEmpty()) {
                    val pi = MediaStore.createTrashRequest(contentResolver, uris, false)
                    trashActionLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                }
            }
        }
        btnDeleteForever = Button(this).apply {
            text = getString(R.string.trash_delete_forever)
            setBackgroundColor(Color.parseColor("#D32F2F"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener {
                val uris = items.filter { it.media.id in selectedIds }.map { it.media.uri }
                if (uris.isNotEmpty()) {
                    val pi = MediaStore.createDeleteRequest(contentResolver, uris)
                    trashActionLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                }
            }
        }
        actionsBar.addView(btnRestore)
        actionsBar.addView(btnDeleteForever)
        root.addView(actionsBar)

        setContentView(root)
        loadTrash()
    }

    private fun loadTrash() {
        Thread {
            val loaded = MediaRepo.loadTrashedMedia(this)
            runOnUiThread {
                items = loaded
                emptyText.visibility = if (loaded.isEmpty()) View.VISIBLE else View.GONE
                recycler.visibility = if (loaded.isEmpty()) View.GONE else View.VISIBLE
                btnEmptyTrash.visibility = if (loaded.isEmpty()) View.GONE else View.VISIBLE
                actionsBar.visibility = if (selectedIds.isEmpty()) View.GONE else View.VISIBLE
                recycler.adapter?.notifyDataSetChanged()
            }
        }.start()
    }

    private inner class TrashAdapter : RecyclerView.Adapter<TrashAdapter.VH>() {
        inner class VH(val frame: FrameLayout, val img: ImageView, val days: TextView, val check: TextView) : RecyclerView.ViewHolder(frame)

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val dp = parent.resources.displayMetrics.density
            val size = parent.resources.displayMetrics.widthPixels / 3
            val frame = FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(size, size)
                setPadding((1 * dp).toInt(), (1 * dp).toInt(), (1 * dp).toInt(), (1 * dp).toInt())
            }
            val img = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.DKGRAY)
            }
            frame.addView(img, FrameLayout.LayoutParams(-1, -1))
            val days = TextView(parent.context).apply {
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                setBackgroundColor(0xAA000000.toInt())
                setPadding((5 * dp).toInt(), (2 * dp).toInt(), (5 * dp).toInt(), (2 * dp).toInt())
            }
            frame.addView(days, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                marginStart = (4 * dp).toInt()
                bottomMargin = (4 * dp).toInt()
            })
            val check = TextView(parent.context).apply {
                text = "✓"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#0E6B4E"))
                }
            }
            frame.addView(check, FrameLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt(), Gravity.TOP or Gravity.END).apply {
                topMargin = (6 * dp).toInt()
                marginEnd = (6 * dp).toInt()
            })
            return VH(frame, img, days, check)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val selected = item.media.id in selectedIds
            holder.check.visibility = if (selected) View.VISIBLE else View.GONE
            holder.img.alpha = if (selected) 0.65f else 1f
            holder.days.text = getString(R.string.trash_days_left, item.daysRemaining)
            holder.img.tag = item.media.id
            holder.img.setImageBitmap(null)
            MediaRepo.loadThumbnailAsync(this@TrashActivity, item.media) { id, bmp ->
                if (holder.img.tag == id && bmp != null) {
                    holder.img.post { if (holder.img.tag == id) holder.img.setImageBitmap(bmp) }
                }
            }
            holder.frame.setOnClickListener {
                if (item.media.id in selectedIds) selectedIds.remove(item.media.id) else selectedIds.add(item.media.id)
                actionsBar.visibility = if (selectedIds.isEmpty()) View.GONE else View.VISIBLE
                notifyItemChanged(position)
            }
        }
    }
}
