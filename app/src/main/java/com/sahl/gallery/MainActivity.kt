package com.sahl.gallery

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.provider.MediaStore
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {
    private enum class AlbumType { ALL_IMAGES, FAVORITES, VAULT, TRASH, FOLDER }

    private data class AlbumCardModel(
        val type: AlbumType,
        val bucketName: String?,
        val displayTitle: String,
        val count: Int,
        val coverItem: MediaItem?,
        val isPinned: Boolean = false,
        val isExcluded: Boolean = false
    )

    private var allItems: List<MediaItem> = emptyList()
    private var albums: List<Album> = emptyList()
    private var albumCards: List<AlbumCardModel> = emptyList()
    private var timelineEntries: List<TimelineEntry> = emptyList()
    private var visibleMedia: List<MediaItem> = emptyList()
    private var headerCounts: Map<String, Int> = emptyMap()
    private var favorites: Set<Long> = emptySet()
    private var pinnedAlbums: MutableSet<String> = mutableSetOf()
    private var excludedAlbums: MutableSet<String> = mutableSetOf()
    private var trashedCount: Int = 0
    private var vaultCount: Int = 0
    private var memoriesDismissed: Boolean = false
    private var partialAccessDismissed: Boolean = false

    private var activeTab = 0 // 0 = Photos, 1 = Albums, 2 = Search
    private var activeAlbumType: AlbumType? = null
    private var activeAlbumBucket: String? = null
    private var activeAlbumTitle: String? = null
    private var activeFilter = MediaFilter.ALL
    private var photoSort = PhotoSort.NEWEST
    private var albumSort = AlbumSort.COUNT
    private var searchQuery = ""
    private var gridCols = 3
    private var tileSizePx = 0
    private var albumCoverSizePx = 0
    private var albumsScrollState: Parcelable? = null

    private val selectedIds = LinkedHashSet<Long>()
    private var isPickMode = false
    private val scrubDateFormat by lazy { SimpleDateFormat("MMM yyyy", Locale.getDefault()) }

    private lateinit var permissionOverlay: LinearLayout
    private lateinit var partialAccessStrip: LinearLayout
    private lateinit var topTitle: TextView
    private lateinit var topSubtitle: TextView
    private lateinit var btnBackAlbum: ImageView
    private lateinit var btnSort: ImageView
    private lateinit var selectionBar: LinearLayout

    private val mediaExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reloadQueued = AtomicBoolean(false)
    private val reloadRunnable = Runnable {
        if (hasMediaPermission()) reloadMedia()
    }
    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (!hasMediaPermission()) return
            if (isSingleMediaUri(uri)) {
                loadSingleItemFast(uri!!)
            } else {
                scheduleFullReload(40L)
            }
        }
    }
    private val mediaSavedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!hasMediaPermission()) return
            val uriStr = intent?.getStringExtra("uri") ?: return
            loadSingleItemFast(Uri.parse(uriStr))
        }
    }
    private lateinit var selectionCountText: TextView
    private lateinit var btnSelPdf: View
    private lateinit var btnSelCollage: View
    private lateinit var searchBarContainer: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchClearBtn: ImageView
    private lateinit var searchCountText: TextView
    private lateinit var filterRow: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var dateScrubber: FastDateScrubberView
    private lateinit var emptyContainer: LinearLayout
    private lateinit var emptyIcon: ImageView
    private lateinit var emptyText: TextView
    private lateinit var emptyHint: TextView

    private lateinit var tabPhotos: TextView
    private lateinit var tabAlbums: TextView
    private lateinit var tabSearch: TextView
    private lateinit var tabPhotosIcon: ImageView
    private lateinit var tabAlbumsIcon: ImageView
    private lateinit var tabSearchIcon: ImageView
    private lateinit var tabPhotosBox: LinearLayout
    private lateinit var tabAlbumsBox: LinearLayout
    private lateinit var tabSearchBox: LinearLayout

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        updatePermissionUi()
        if (hasMediaPermission()) {
            reloadMedia()
        }
    }

    private val viewerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) reloadMedia()
    }

    private val trashLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            selectedIds.clear()
            updateSelectionBar()
            reloadMedia()
        }
    }

    private lateinit var updates: AppUpdates

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlUi.applyEdgeToEdge(this)
        Updater.clean(this)
        updates = AppUpdates(this)

        val act = intent?.action
        isPickMode = act == Intent.ACTION_PICK || act == Intent.ACTION_GET_CONTENT
        val sp = getSharedPreferences("sahl_gallery_prefs", MODE_PRIVATE)
        gridCols = sp.getInt("grid_cols", 3).coerceIn(2, 5)
        photoSort = PhotoSort.fromId(sp.getInt("photo_sort", PhotoSort.NEWEST.id))
        albumSort = AlbumSort.fromId(sp.getInt("album_sort", AlbumSort.COUNT.id))
        pinnedAlbums = MediaRepo.getPinnedAlbums(this)
        recomputeTileSizes()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    selectedIds.isNotEmpty() -> clearSelection()
                    activeAlbumType != null -> exitAlbum()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        buildUi()

        contentResolver.registerContentObserver(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, mediaObserver
        )
        contentResolver.registerContentObserver(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, mediaObserver
        )
        val savedFilter = IntentFilter("com.sahl.action.MEDIA_SAVED")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(mediaSavedReceiver, savedFilter, "com.sahl.permission.UNION", null, RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(mediaSavedReceiver, savedFilter, "com.sahl.permission.UNION", null)
        }

        updatePermissionUi()
        if (hasMediaPermission()) {
            reloadMedia()
        } else {
            requestMediaPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        updates.onResume()
        updates.check(false)
        val newCols = getSharedPreferences("sahl_gallery_prefs", MODE_PRIVATE).getInt("grid_cols", gridCols).coerceIn(2, 5)
        if (newCols != gridCols) {
            gridCols = newCols
            recomputeTileSizes()
            applyLayoutManager()
            refreshVisibleTileSizes()
        }
        updatePermissionUi()
        if (hasMediaPermission()) {
            reloadMedia()
        }
    }

    override fun onPause() {
        updates.onPause()
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        recomputeTileSizes()
        refreshVisibleTileSizes()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(reloadRunnable)
        try {
            contentResolver.unregisterContentObserver(mediaObserver)
        } catch (_: Exception) {}
        try {
            unregisterReceiver(mediaSavedReceiver)
        } catch (_: Exception) {}
        mediaExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun recomputeTileSizes() {
        val w = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val dp = resources.displayMetrics.density
        val gutterWidth = if (::dateScrubber.isInitialized && dateScrubber.available) dateScrubber.gutterWidth else 0
        tileSizePx = ((w - gutterWidth) / gridCols).coerceAtLeast(1)
        albumCoverSizePx = (w / 2 - (24 * dp).toInt()).coerceAtLeast((80 * dp).toInt())
    }

    private fun refreshVisibleTileSizes() {
        for (i in 0 until recycler.childCount) {
            val child = recycler.getChildAt(i)
            val holder = recycler.getChildViewHolder(child)
            when (holder) {
                is TimelineAdapter.ItemVH -> {
                    val lp = holder.box.layoutParams
                    if (lp != null && (lp.width != tileSizePx || lp.height != tileSizePx)) {
                        lp.width = tileSizePx
                        lp.height = tileSizePx
                        holder.box.layoutParams = lp
                    }
                }
                is AlbumAdapter.VH -> {
                    val lp = holder.coverWrap.layoutParams
                    if (lp != null && lp.height != albumCoverSizePx) {
                        lp.height = albumCoverSizePx
                        holder.coverWrap.layoutParams = lp
                    }
                }
            }
        }
        recycler.recycledViewPool.clear()
        recycler.adapter?.notifyDataSetChanged()
    }

    private fun requiredPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun hasFullMediaPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    private fun isPartialMediaAccess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            !hasFullMediaPermission() &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED

    private fun hasMediaPermission(): Boolean = hasFullMediaPermission() || isPartialMediaAccess()

    private fun updatePermissionUi() {
        val granted = hasMediaPermission()
        permissionOverlay.visibility = if (granted) View.GONE else View.VISIBLE
        if (hasFullMediaPermission()) {
            partialAccessDismissed = false
        }
        partialAccessStrip.visibility = if (isPartialMediaAccess() && !partialAccessDismissed) View.VISIBLE else View.GONE
    }

    private fun requestMediaPermissions() {
        permLauncher.launch(requiredPermissions())
    }

    private fun clearSelection() {
        if (selectedIds.isEmpty()) return
        selectedIds.clear()
        updateSelectionBar()
        recycler.adapter?.notifyDataSetChanged()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val dp = resources.displayMetrics.density
        val bg = SahlUi.bg(this)
        val cardBg = SahlUi.card(this)
        val textPrimary = SahlUi.text(this)
        val textSecondary = SahlUi.sub(this)
        val accent = SahlUi.emerald(this)

        val root = FrameLayout(this).apply {
            setBackgroundColor(bg)
        }
        SahlCore.applySafeInsets(root, includeIme = true)

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
        }
        btnBackAlbum = SahlUi.backButton(this, textPrimary) { exitAlbum() }.apply {
            visibility = View.GONE
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((4 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        topTitle = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 20f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        topSubtitle = TextView(this).apply {
            textSize = 12f
            SahlUi.applyFont(this)
            setTextColor(textSecondary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        titleCol.addView(topTitle)
        titleCol.addView(topSubtitle)
        btnSort = SahlUi.iconButton(this, R.drawable.ic_sahl_sort, textPrimary, getString(R.string.sort_by)) {
            showSortDialog()
        }
        val btnCleanup = SahlUi.iconButton(this, R.drawable.ic_sahl_cleaner, textPrimary, getString(R.string.cleanup_title)) {
            viewerLauncher.launch(Intent(this@MainActivity, CleanupActivity::class.java))
        }
        val btnCamera = SahlUi.iconButton(this, R.drawable.ic_sahl_camera, textPrimary) {
            val launch = packageManager.getLaunchIntentForPackage("com.sahl.camera")
                ?: Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            try { startActivity(launch) } catch (_: Exception) { }
        }
        val btnSettings = SahlUi.iconButton(this, R.drawable.ic_sahl_settings, textPrimary, getString(R.string.settings_title)) {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
        }
        topBar.addView(btnBackAlbum)
        topBar.addView(titleCol)
        topBar.addView(btnSort)
        topBar.addView(btnCleanup)
        topBar.addView(btnCamera)
        topBar.addView(btnSettings)
        col.addView(topBar)

        // Android 14+ Partial Access Compact Dismissible Strip
        partialAccessStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(SahlUi.tonal(this@MainActivity))
                cornerRadius = 14 * dp
                setStroke((1 * dp).toInt().coerceAtLeast(1), SahlUi.line(this@MainActivity))
            }
            setPadding((12 * dp).toInt(), (7 * dp).toInt(), (8 * dp).toInt(), (7 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins((12 * dp).toInt(), 0, (12 * dp).toInt(), (6 * dp).toInt())
            }
        }
        partialAccessStrip.addView(TextView(this).apply {
            text = getString(R.string.partial_access_banner)
            textSize = 12.5f
            SahlUi.applyFont(this)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginEnd = (8 * dp).toInt()
            }
        })
        partialAccessStrip.addView(SahlUi.pillButton(
            c = this,
            label = getString(R.string.partial_access_manage),
            filled = true,
            compact = true
        ) {
            requestMediaPermissions()
        })
        partialAccessStrip.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_sahl_close)
            setColorFilter(textSecondary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = getString(R.string.action_close)
            background = SahlUi.rippleCircle(this@MainActivity)
            val p = (6 * dp).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams((30 * dp).toInt(), (30 * dp).toInt()).apply {
                marginStart = (4 * dp).toInt()
            }
            setOnClickListener {
                partialAccessDismissed = true
                partialAccessStrip.visibility = View.GONE
            }
        })
        col.addView(partialAccessStrip)

        // Multi-select Bar with Sahl vector icons
        selectionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(accent)
            setPadding((12 * dp).toInt(), (7 * dp).toInt(), (10 * dp).toInt(), (7 * dp).toInt())
            visibility = View.GONE
        }
        selectionCountText = TextView(this).apply {
            textSize = 14f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.WHITE)
            setPaddingRelative(0, 0, (10 * dp).toInt(), 0)
        }
        fun selChip(iconRes: Int, label: String?, onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SahlUi.ripplePill(this@MainActivity, Color.argb(38, 255, 255, 255), radiusDp = 16f, rippleColor = Color.argb(70, 255, 255, 255))
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * dp).toInt() }
            isClickable = true
            isFocusable = true
            addView(ImageView(this@MainActivity).apply {
                setImageResource(iconRes)
                setColorFilter(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt()).apply {
                    if (label != null) marginEnd = (5 * dp).toInt()
                }
            })
            if (label != null) {
                addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 12.5f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(Color.WHITE)
                    maxLines = 1
                })
            }
            setOnClickListener { onClick() }
        }
        val btnSelAll = selChip(R.drawable.ic_sahl_check_all, getString(R.string.select_all)) { toggleSelectAll() }
        val btnSelMoveCopy = selChip(R.drawable.ic_sahl_folder, getString(R.string.action_move_to)) { moveOrCopySelected() }
        btnSelPdf = selChip(R.drawable.ic_sahl_pdf, getString(R.string.action_pdf)) { exportPdfSelected() }
        btnSelCollage = selChip(R.drawable.ic_sahl_frame, getString(R.string.create_collage)) { createCollageSelected() }
        val btnSelShare = selChip(R.drawable.ic_sahl_share, getString(R.string.action_share)) { shareSelected() }
        val btnSelDelete = selChip(R.drawable.ic_sahl_bin, getString(R.string.action_delete)) { trashSelected() }
        val btnSelClear = selChip(R.drawable.ic_sahl_close, null) { clearSelection() }.apply {
            contentDescription = getString(R.string.action_close)
        }
        val selRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        selRow.addView(selectionCountText)
        selRow.addView(btnSelAll)
        selRow.addView(btnSelMoveCopy)
        selRow.addView(btnSelPdf)
        selRow.addView(btnSelCollage)
        selRow.addView(btnSelShare)
        selRow.addView(btnSelDelete)
        selRow.addView(btnSelClear)
        selectionBar.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(selRow)
        }, LinearLayout.LayoutParams(-1, -2))
        col.addView(selectionBar)

        // Search + Filter Container
        searchBarContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * dp).toInt(), (4 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
            visibility = View.GONE
        }
        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = 16 * dp
                setStroke((1 * dp).toInt().coerceAtLeast(1), SahlUi.line(this@MainActivity))
            }
            setPaddingRelative((12 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
        }
        searchBox.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_sahl_search)
            setColorFilter(textSecondary)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt()).apply {
                marginEnd = (8 * dp).toInt()
            }
        })
        searchInput = EditText(this).apply {
            hint = getString(R.string.search_hint)
            textSize = 14.5f
            SahlUi.applyFont(this)
            setTextColor(textPrimary)
            setHintTextColor(textSecondary)
            background = null
            setSingleLine(true)
            setPadding(0, (9 * dp).toInt(), 0, (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString() ?: ""
                    searchClearBtn.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
                    refreshDisplay()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        searchClearBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_sahl_close)
            setColorFilter(textSecondary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = getString(R.string.clear_search)
            background = SahlUi.rippleCircle(this@MainActivity)
            val p = (6 * dp).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt())
            visibility = View.GONE
            setOnClickListener { searchInput.setText("") }
        }
        searchBox.addView(searchInput)
        searchBox.addView(searchClearBtn)
        filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8 * dp).toInt(), 0, 0)
        }
        val filters = listOf(
            MediaFilter.ALL to R.string.filter_all,
            MediaFilter.PHOTOS to R.string.filter_photos,
            MediaFilter.VIDEOS to R.string.filter_videos,
            MediaFilter.FAVORITES to R.string.filter_favorites,
            MediaFilter.LARGE to R.string.filter_large
        )
        for ((f, strRes) in filters) {
            val chip = TextView(this).apply {
                tag = f
                text = getString(strRes)
                textSize = 12.5f
                SahlUi.applyFont(this, bold = true)
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * dp).toInt() }
                setOnClickListener {
                    activeFilter = f
                    updateFilterChips()
                    refreshDisplay()
                }
            }
            filterRow.addView(chip)
        }
        searchCountText = TextView(this).apply {
            textSize = 12f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textSecondary)
            setPadding((2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt(), 0)
            visibility = View.GONE
        }
        searchBarContainer.addView(searchBox)
        searchBarContainer.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(filterRow)
        })
        searchBarContainer.addView(searchCountText)
        col.addView(searchBarContainer)

        // Polished Empty State
        emptyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding((32 * dp).toInt(), (48 * dp).toInt(), (32 * dp).toInt(), (48 * dp).toInt())
        }
        emptyIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_sahl_image)
            setColorFilter(accent)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(SahlUi.tonal(this@MainActivity))
                setStroke((1 * dp).toInt().coerceAtLeast(1), SahlUi.line(this@MainActivity))
            }
            val p = (18 * dp).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams((72 * dp).toInt(), (72 * dp).toInt()).apply {
                bottomMargin = (14 * dp).toInt()
            }
        }
        emptyText = TextView(this).apply {
            text = getString(R.string.empty_media)
            textSize = 16.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
        }
        emptyHint = TextView(this).apply {
            text = getString(R.string.empty_media_hint)
            textSize = 13f
            SahlUi.applyFont(this)
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            setPadding(0, (6 * dp).toInt(), 0, 0)
        }
        emptyContainer.addView(emptyIcon)
        emptyContainer.addView(emptyText)
        emptyContainer.addView(emptyHint)

        // Pinch-to-resize grid columns on RecyclerView
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleEnd(detector: ScaleGestureDetector) {
                if (activeTab == 1 && activeAlbumType == null) return
                val next = if (detector.scaleFactor > 1.1f) {
                    (gridCols - 1).coerceAtLeast(2)
                } else if (detector.scaleFactor < 0.9f) {
                    (gridCols + 1).coerceAtMost(5)
                } else gridCols
                if (next != gridCols) {
                    gridCols = next
                    getSharedPreferences("sahl_gallery_prefs", MODE_PRIVATE).edit().putInt("grid_cols", gridCols).apply()
                    recomputeTileSizes()
                    applyLayoutManager()
                    refreshVisibleTileSizes()
                }
            }
        })

        recycler = RecyclerView(this).apply {
            setHasFixedSize(true)
            setItemViewCacheSize(24)
            setOnTouchListener { _, event ->
                scaleDetector.onTouchEvent(event)
                false
            }
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val lm = rv.layoutManager as? GridLayoutManager ?: return
                    val total = timelineEntries.size
                    if (total > 1) {
                        val first = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
                        dateScrubber.setThumbFraction(first.toFloat() / (total - 1).toFloat())
                    }
                }
            })
        }
        dateScrubber = FastDateScrubberView(this).apply {
            onScrubFraction = { fraction ->
                if (timelineEntries.isNotEmpty()) {
                    val pos = (fraction * (timelineEntries.size - 1)).toInt().coerceIn(0, timelineEntries.size - 1)
                    if (recycler.scrollState != RecyclerView.SCROLL_STATE_IDLE) recycler.stopScroll()
                    (recycler.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(pos, 0)
                    label = when (val e = timelineEntries[pos]) {
                        is TimelineEntry.Header -> e.title
                        is TimelineEntry.Item -> formatScrubDate(e.media.dateAddedSec)
                        is TimelineEntry.Memories -> e.yearsAgoText.ifBlank {
                            e.items.firstOrNull()?.let { formatScrubDate(it.dateAddedSec) } ?: ""
                        }
                    }
                }
            }
        }
        val recyclerWrap = FrameLayout(this)
        recyclerWrap.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        recyclerWrap.addView(emptyContainer, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        // Leave room for the date pill while the thumb uses the grid's end gutter.
        recyclerWrap.addView(dateScrubber, FrameLayout.LayoutParams((180 * dp).toInt(), -1, Gravity.END))
        col.addView(recyclerWrap, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom Navigation Bar with Sahl vector icons & active pill
        col.addView(SahlUi.divider(this))
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cardBg)
            setPadding((8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
        }
        fun navTab(iconRes: Int, label: String, tabIdx: Int): Triple<LinearLayout, ImageView, TextView> {
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt())
            }
            val tv = TextView(this).apply {
                text = label
                textSize = 11.5f
                SahlUi.applyFont(this, bold = true)
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(0, (2 * dp).toInt(), 0, 0)
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginStart = (4 * dp).toInt()
                    marginEnd = (4 * dp).toInt()
                }
                setPadding((8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt())
                isClickable = true
                isFocusable = true
                addView(icon)
                addView(tv)
                setOnClickListener {
                    clearSelection()
                    activeTab = tabIdx
                    activeAlbumType = null
                    activeAlbumBucket = null
                    activeAlbumTitle = null
                    updateNavTabs()
                    refreshDisplay()
                }
            }
            return Triple(box, icon, tv)
        }
        val (pBox, pIcon, pTv) = navTab(R.drawable.ic_sahl_image, getString(R.string.tab_photos), 0)
        val (aBox, aIcon, aTv) = navTab(R.drawable.ic_sahl_folder, getString(R.string.tab_albums), 1)
        val (sBox, sIcon, sTv) = navTab(R.drawable.ic_sahl_search, getString(R.string.tab_search), 2)
        tabPhotosBox = pBox; tabPhotosIcon = pIcon; tabPhotos = pTv
        tabAlbumsBox = aBox; tabAlbumsIcon = aIcon; tabAlbums = aTv
        tabSearchBox = sBox; tabSearchIcon = sIcon; tabSearch = sTv
        bottomBar.addView(tabPhotosBox)
        bottomBar.addView(tabAlbumsBox)
        bottomBar.addView(tabSearchBox)
        col.addView(bottomBar)

        // Permission Overlay
        permissionOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            setPadding((32 * dp).toInt(), (32 * dp).toInt(), (32 * dp).toInt(), (32 * dp).toInt())
            visibility = View.GONE
        }
        permissionOverlay.addView(TextView(this).apply {
            text = getString(R.string.permission_needed)
            textSize = 16f
            SahlUi.applyFont(this)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (18 * dp).toInt())
        })
        permissionOverlay.addView(SahlUi.pillButton(this, getString(R.string.grant_permission), filled = true) {
            requestMediaPermissions()
        })
        root.addView(permissionOverlay, FrameLayout.LayoutParams(-1, -1))

        setContentView(root)
        updateNavTabs()
        updateFilterChips()
        applyLayoutManager()
    }

    private fun formatScrubDate(dateSec: Long): String =
        if (dateSec > 0L) scrubDateFormat.format(Date(dateSec * 1000L)) else ""

    private fun clipRounded(view: View, radiusDp: Float) {
        val radiusPx = SahlUi.dpf(this, radiusDp)
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
            }
        }
        view.clipToOutline = true
    }

    private fun toggleSelectAll() {
        if (visibleMedia.isEmpty()) return
        if (selectedIds.size >= visibleMedia.size) {
            selectedIds.clear()
        } else {
            visibleMedia.forEach { selectedIds.add(it.id) }
        }
        updateSelectionBar()
        recycler.adapter?.notifyDataSetChanged()
    }

    private fun updateNavTabs() {
        val accent = SahlUi.emerald(this)
        val idle = SahlUi.sub(this)
        val pillBg = SahlUi.tonal(this)
        val goldColor = SahlUi.gold(this)
        fun style(box: LinearLayout, icon: ImageView, label: TextView, active: Boolean) {
            val fg = if (active) accent else idle
            icon.setColorFilter(fg)
            label.setTextColor(fg)
            box.background = if (active) {
                SahlUi.ripplePill(this, pillBg, strokeColor = goldColor, strokeDp = 1f, radiusDp = 18f)
            } else {
                SahlUi.ripplePill(this, Color.TRANSPARENT, radiusDp = 18f)
            }
        }
        style(tabPhotosBox, tabPhotosIcon, tabPhotos, activeTab == 0)
        style(tabAlbumsBox, tabAlbumsIcon, tabAlbums, activeTab == 1)
        style(tabSearchBox, tabSearchIcon, tabSearch, activeTab == 2)
        updateSearchBarVisibility()
    }

    private fun updateSearchBarVisibility() {
        val inAlbumsList = activeTab == 1 && activeAlbumType == null
        val inSearchTab = activeTab == 2
        searchBarContainer.visibility = if (inAlbumsList || inSearchTab) View.VISIBLE else View.GONE
        filterRow.visibility = if (inSearchTab) View.VISIBLE else View.GONE
        searchCountText.visibility = if (inSearchTab) View.VISIBLE else View.GONE
    }

    private fun updateFilterChips() {
        val accent = SahlUi.emerald(this)
        val idleBg = SahlUi.tonal(this)
        val idleText = SahlUi.text(this)
        val strokeColor = SahlUi.line(this)
        val dp = resources.displayMetrics.density
        for (i in 0 until filterRow.childCount) {
            val v = filterRow.getChildAt(i) as? TextView ?: continue
            val selected = v.tag == activeFilter
            v.setTextColor(if (selected) Color.WHITE else idleText)
            v.background = GradientDrawable().apply {
                setColor(if (selected) accent else idleBg)
                cornerRadius = 16 * dp
                if (!selected) setStroke((1 * dp).toInt().coerceAtLeast(1), strokeColor)
            }
        }
    }

    private fun applyLayoutManager() {
        val inAlbumsGrid = activeTab == 1 && activeAlbumType == null
        val cols = if (inAlbumsGrid) 2 else gridCols
        val existing = recycler.layoutManager as? GridLayoutManager
        if (existing != null && existing.spanCount == cols) {
            val hasSpanLookup = existing.spanSizeLookup !is GridLayoutManager.DefaultSpanSizeLookup
            if (inAlbumsGrid && !hasSpanLookup) return
            if (!inAlbumsGrid && hasSpanLookup) return
        }
        recycler.itemAnimator = null
        val lm = GridLayoutManager(this, cols)
        if (!inAlbumsGrid) {
            lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int =
                    when (timelineEntries.getOrNull(position)) {
                        is TimelineEntry.Header, is TimelineEntry.Memories -> cols
                        else -> 1
                    }
            }
        }
        recycler.layoutManager = lm
    }

    private fun isSingleMediaUri(uri: Uri?): Boolean {
        val s = uri?.toString() ?: return false
        return uri.lastPathSegment?.toLongOrNull() != null &&
            (s.contains("/images/media/") || s.contains("/video/media/"))
    }

    private fun scheduleFullReload(delayMs: Long) {
        mainHandler.removeCallbacks(reloadRunnable)
        mainHandler.postDelayed(reloadRunnable, delayMs)
    }

    private fun loadSingleItemFast(uri: Uri) {
        val showHidden = getSharedPreferences("sahl_gallery_prefs", MODE_PRIVATE).getBoolean("show_hidden", false)
        if (mediaExecutor.isShutdown) return
        mediaExecutor.execute {
            val item = MediaRepo.loadMediaByUri(this, uri, includeHidden = showHidden)
            if (item == null) {
                mainHandler.post { scheduleFullReload(60L) }
                return@execute
            }
            MediaRepo.preloadThumbnail(this, item)
            runOnUiThread {
                val updated = MediaRepo.mergeOrPrepend(allItems, item)
                if (updated == allItems) return@runOnUiThread
                allItems = updated
                albums = MediaRepo.sortAlbums(MediaRepo.buildAlbums(updated), albumSort, pinnedAlbums)
                ViewerActivity.knownAlbumNames = albums.map { it.name }
                refreshDisplay()
            }
        }
    }

    private fun reloadMedia() {
        val showHidden = getSharedPreferences("sahl_gallery_prefs", MODE_PRIVATE).getBoolean("show_hidden", false)
        if (mediaExecutor.isShutdown) return
        if (!reloadQueued.compareAndSet(false, true)) return
        mediaExecutor.execute {
            reloadQueued.set(false)
            val loaded = MediaRepo.loadAllMedia(this, includeHidden = showHidden)
            val favs = MediaRepo.getFavorites(this)
            val pinned = MediaRepo.getPinnedAlbums(this)
            val excluded = MediaRepo.getExcludedAlbums(this).toMutableSet()
            val builtAlbums = MediaRepo.sortAlbums(MediaRepo.buildAlbums(loaded), albumSort, pinned)
            val vaultSz = MediaRepo.listVaultFiles(this).size
            runOnUiThread {
                if (!(loaded == allItems && favs == favorites && pinned == pinnedAlbums &&
                        excluded == excludedAlbums && vaultSz == vaultCount && allItems.isNotEmpty())
                ) {
                    allItems = loaded
                    favorites = favs
                    pinnedAlbums = pinned
                    excludedAlbums = excluded
                    albums = builtAlbums
                    vaultCount = vaultSz
                    ViewerActivity.knownAlbumNames = builtAlbums.map { it.name }
                    refreshDisplay()
                }
            }
            val trashed = MediaRepo.loadTrashedMedia(this).size
            runOnUiThread {
                if (trashed != trashedCount) {
                    trashedCount = trashed
                    if (activeTab == 1 && activeAlbumType == null) {
                        refreshDisplay()
                    }
                }
            }
        }
    }

    private fun openAlbum(type: AlbumType, bucket: String?, title: String) {
        clearSelection()
        albumsScrollState = recycler.layoutManager?.onSaveInstanceState()
        activeAlbumType = type
        activeAlbumBucket = bucket
        activeAlbumTitle = title
        refreshDisplay()
    }

    private fun exitAlbum() {
        clearSelection()
        activeAlbumType = null
        activeAlbumBucket = null
        activeAlbumTitle = null
        refreshDisplay()
        albumsScrollState?.let { state ->
            recycler.post { recycler.layoutManager?.onRestoreInstanceState(state) }
        }
    }

    private fun showSortDialog() {
        val sp = getSharedPreferences("sahl_gallery_prefs", MODE_PRIVATE)
        if (activeTab == 1 && activeAlbumType == null) {
            val labels = listOf(
                getString(R.string.sort_most_items),
                getString(R.string.sort_name),
                getString(R.string.sort_newest)
            )
            SahlUi.showBottomSheetPicker(this, getString(R.string.sort_by), labels, albumSort.id) { which ->
                albumSort = AlbumSort.fromId(which)
                sp.edit().putInt("album_sort", albumSort.id).apply()
                albums = MediaRepo.sortAlbums(albums, albumSort, pinnedAlbums)
                refreshDisplay()
            }
        } else {
            val labels = listOf(
                getString(R.string.sort_newest),
                getString(R.string.sort_oldest),
                getString(R.string.sort_largest),
                getString(R.string.sort_name)
            )
            SahlUi.showBottomSheetPicker(this, getString(R.string.sort_by), labels, photoSort.id) { which ->
                photoSort = PhotoSort.fromId(which)
                sp.edit().putInt("photo_sort", photoSort.id).apply()
                refreshDisplay()
            }
        }
    }

    private fun buildAlbumCardSnapshot(): List<AlbumCardModel> {
        val q = searchQuery.trim()
        val sortedAlbums = MediaRepo.sortAlbums(albums, albumSort, pinnedAlbums)
        val filtered = if (q.isEmpty()) sortedAlbums else sortedAlbums.filter { it.name.contains(q, ignoreCase = true) }
        val result = ArrayList<AlbumCardModel>(filtered.size + 4)

        if (q.isEmpty()) {
            var imgCount = 0
            var imgCover: MediaItem? = null
            var favCover: MediaItem? = null
            var favCount = 0
            for (item in allItems) {
                if (!item.isVideo) {
                    imgCount++
                    if (imgCover == null) imgCover = item
                }
                if (favorites.contains(item.id)) {
                    favCount++
                    if (favCover == null) favCover = item
                }
            }
            result.add(AlbumCardModel(AlbumType.ALL_IMAGES, null, getString(R.string.all_images_album), imgCount, imgCover))
            result.add(AlbumCardModel(AlbumType.FAVORITES, null, getString(R.string.favorites_album), favCount, favCover))
            result.add(AlbumCardModel(AlbumType.VAULT, null, getString(R.string.vault_album), vaultCount, null))
            result.add(AlbumCardModel(AlbumType.TRASH, null, getString(R.string.trash_title), trashedCount, null))
        }

        for (album in filtered) {
            result.add(
                AlbumCardModel(
                    type = AlbumType.FOLDER,
                    bucketName = album.name,
                    displayTitle = album.name,
                    count = album.count,
                    coverItem = album.coverItem,
                    isPinned = pinnedAlbums.contains(album.name),
                    isExcluded = excludedAlbums.contains(album.name)
                )
            )
        }
        return result
    }

    private fun refreshDisplay() {
        btnBackAlbum.visibility = if (activeAlbumType != null) View.VISIBLE else View.GONE
        btnSort.visibility = if (activeTab == 0 || activeTab == 1) View.VISIBLE else View.GONE
        updateSearchBarVisibility()
        topTitle.text = activeAlbumTitle ?: getString(R.string.app_name)
        applyLayoutManager()

        if (activeTab == 1 && activeAlbumType == null) {
            updateDateScrubberAvailability(false)
            albumCards = buildAlbumCardSnapshot()
            if (albumCards.isEmpty()) {
                emptyContainer.visibility = View.VISIBLE
                emptyIcon.setImageResource(R.drawable.ic_sahl_search)
                emptyText.text = getString(R.string.empty_search)
                emptyHint.text = getString(R.string.empty_search_hint)
            } else {
                emptyContainer.visibility = View.GONE
            }
            topSubtitle.text = getString(R.string.items_count, allItems.size)
            topSubtitle.visibility = if (allItems.isNotEmpty()) View.VISIBLE else View.GONE
            if (recycler.adapter is AlbumAdapter) {
                recycler.adapter?.notifyDataSetChanged()
            } else {
                recycler.adapter = AlbumAdapter()
            }
            return
        }

        val rawSource = when (activeAlbumType) {
            AlbumType.ALL_IMAGES -> allItems.filter { !it.isVideo }
            AlbumType.FAVORITES -> allItems.filter { favorites.contains(it.id) }
            AlbumType.FOLDER -> allItems.filter { it.bucket == activeAlbumBucket }
            else -> if (activeTab == 2) {
                MediaRepo.filterItems(allItems, activeFilter, searchQuery, favorites)
            } else {
                MediaRepo.filterOutExcluded(allItems, excludedAlbums)
            }
        }

        val sorted = MediaRepo.sortMedia(rawSource, photoSort)
        visibleMedia = sorted
        topSubtitle.text = getString(R.string.items_count, sorted.size)
        topSubtitle.visibility = if (sorted.isNotEmpty()) View.VISIBLE else View.GONE
        if (activeTab == 2) {
            searchCountText.text = getString(R.string.items_count, sorted.size)
        }
        val grouped = if (photoSort == PhotoSort.NEWEST || photoSort == PhotoSort.OLDEST) {
            MediaRepo.groupByDate(sorted, getString(R.string.today), getString(R.string.yesterday))
        } else {
            sorted.map { TimelineEntry.Item(it) }
        }
        // Compute item counts per date header for quick context while scrolling
        val countsMap = HashMap<String, Int>()
        var currentHeader: String? = null
        for (entry in grouped) {
            when (entry) {
                is TimelineEntry.Header -> {
                    currentHeader = entry.title
                    countsMap[entry.title] = 0
                }
                is TimelineEntry.Item -> {
                    currentHeader?.let { countsMap[it] = (countsMap[it] ?: 0) + 1 }
                }
                is TimelineEntry.Memories -> Unit
            }
        }
        headerCounts = countsMap
        val entries = ArrayList<TimelineEntry>(grouped.size + 1)
        if (activeTab == 0 && activeAlbumType == null && !memoriesDismissed) {
            val memories = MediaRepo.findOnThisDay(sorted)
            if (memories.isNotEmpty()) {
                val cal = Calendar.getInstance()
                val curY = cal.get(Calendar.YEAR)
                cal.timeInMillis = memories.first().dateAddedSec * 1000L
                val yrs = (curY - cal.get(Calendar.YEAR)).coerceAtLeast(1)
                entries.add(TimelineEntry.Memories(memories, getString(R.string.years_ago, yrs)))
            }
        }
        entries.addAll(grouped)
        timelineEntries = entries

        updateDateScrubberAvailability(
            activeTab == 0 && (photoSort == PhotoSort.NEWEST || photoSort == PhotoSort.OLDEST) && sorted.size > 30
        )
        if (timelineEntries.isEmpty()) {
            emptyContainer.visibility = View.VISIBLE
            if (activeTab == 2) {
                emptyIcon.setImageResource(R.drawable.ic_sahl_search)
                emptyText.text = getString(R.string.empty_search)
                emptyHint.text = getString(R.string.empty_search_hint)
            } else {
                emptyIcon.setImageResource(R.drawable.ic_sahl_image)
                emptyText.text = getString(R.string.empty_media)
                emptyHint.text = getString(R.string.empty_media_hint)
            }
        } else {
            emptyContainer.visibility = View.GONE
        }
        if (recycler.adapter is TimelineAdapter) {
            recycler.adapter?.notifyDataSetChanged()
        } else {
            recycler.adapter = TimelineAdapter()
        }
    }

    private fun updateDateScrubberAvailability(available: Boolean) {
        if (dateScrubber.available == available) return
        dateScrubber.available = available
        recycler.setPaddingRelative(0, 0, if (available) dateScrubber.gutterWidth else 0, 0)
        recomputeTileSizes()
        refreshVisibleTileSizes()
    }

    private fun updateSelectionBar() {
        if (selectedIds.isEmpty()) {
            selectionBar.visibility = View.GONE
        } else {
            selectionBar.visibility = View.VISIBLE
            selectionCountText.text = getString(R.string.selected_count, selectedIds.size)
            val selImgs = visibleMedia.count { selectedIds.contains(it.id) && !it.isVideo }
            btnSelPdf.visibility = if (selImgs >= 1) View.VISIBLE else View.GONE
            btnSelCollage.visibility = if (selImgs in 2..4) View.VISIBLE else View.GONE
        }
    }

    private fun selectedMediaList(): List<MediaItem> =
        selectedIds.mapNotNull { id -> visibleMedia.firstOrNull { it.id == id } }

    private fun moveOrCopySelected() {
        val items = selectedMediaList()
        if (items.isEmpty()) return
        val actions = listOf(getString(R.string.action_move_to), getString(R.string.action_copy_to))
        SahlUi.showBottomSheetPicker(this, getString(R.string.action_move_to), actions) { actIdx ->
            val move = actIdx == 0
            val existing = (albums.map { it.name } + listOf("SahlGallery", "Camera", "Pictures"))
                .distinct()
                .filter { it.isNotBlank() }
            val choices = existing + getString(R.string.new_album)
            SahlUi.showBottomSheetPicker(this, actions[actIdx], choices) { idx ->
                if (idx == choices.lastIndex) {
                    val input = EditText(this).apply {
                        hint = getString(R.string.new_album_hint)
                        setTextColor(SahlUi.text(this@MainActivity))
                        setHintTextColor(SahlUi.sub(this@MainActivity))
                        SahlUi.applyFont(this)
                    }
                    SahlUi.sahlAlertDialog(
                        c = this,
                        title = getString(R.string.new_album),
                        customView = input,
                        positiveLabel = getString(android.R.string.ok),
                        onPositive = {
                            val name = input.text.toString().trim()
                            if (name.isNotEmpty()) executeBatchTransfer(items, name, move)
                        },
                        negativeLabel = getString(android.R.string.cancel)
                    )
                } else {
                    executeBatchTransfer(items, choices[idx], move)
                }
            }
        }
    }

    private fun executeBatchTransfer(items: List<MediaItem>, targetAlbum: String, move: Boolean) {
        Thread {
            val succeededUris = ArrayList<Uri>()
            for (item in items) {
                if (MediaRepo.copyToAlbum(this, item, targetAlbum) != null) {
                    succeededUris.add(item.uri)
                }
            }
            runOnUiThread {
                selectedIds.clear()
                updateSelectionBar()
                if (succeededUris.isNotEmpty()) {
                    if (move) {
                        Toast.makeText(this, getString(R.string.moved_to_album, targetAlbum), Toast.LENGTH_SHORT).show()
                        try {
                            val pi = MediaStore.createTrashRequest(contentResolver, succeededUris, true)
                            trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                        } catch (_: Exception) { reloadMedia() }
                    } else {
                        Toast.makeText(this, getString(R.string.copied_to_album, targetAlbum), Toast.LENGTH_SHORT).show()
                        reloadMedia()
                    }
                }
            }
        }.start()
    }

    private fun exportPdfSelected() {
        val pages = selectedMediaList().filter { !it.isVideo }.toMutableList()
        if (pages.isEmpty()) return
        val dp = resources.displayMetrics.density
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
        }
        fun rebuildList() {
            list.removeAllViews()
            pages.forEachIndexed { idx, item ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
                }
                row.addView(TextView(this).apply {
                    text = "${idx + 1}. ${item.name}"
                    textSize = 13.5f
                    SahlUi.applyFont(this)
                    setTextColor(SahlUi.text(this@MainActivity))
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                row.addView(TextView(this).apply {
                    text = "▲"
                    setTextColor(SahlUi.emerald(this@MainActivity))
                    setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                    setOnClickListener {
                        if (idx > 0) {
                            pages.add(idx - 1, pages.removeAt(idx))
                            rebuildList()
                        }
                    }
                })
                row.addView(TextView(this).apply {
                    text = "▼"
                    setTextColor(SahlUi.emerald(this@MainActivity))
                    setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
                    setOnClickListener {
                        if (idx < pages.lastIndex) {
                            pages.add(idx + 1, pages.removeAt(idx))
                            rebuildList()
                        }
                    }
                })
                list.addView(row)
            }
        }
        rebuildList()

        fun doExport(a4: Boolean) {
            Thread {
                val uri = PdfAndCollageHelper.exportPhotosToPdf(this, pages, a4)
                runOnUiThread {
                    clearSelection()
                    if (uri != null) {
                        SahlUi.sahlAlertDialog(
                            c = this,
                            title = getString(R.string.export_pdf),
                            message = getString(R.string.pdf_exported),
                            positiveLabel = getString(R.string.open_sahl_pdf),
                            onPositive = { PdfAndCollageHelper.openPdfInSahlPdf(this, uri) },
                            neutralLabel = getString(R.string.action_share),
                            onNeutral = { MediaRepo.shareUri(this, uri, "application/pdf") },
                            negativeLabel = getString(android.R.string.ok)
                        )
                    }
                }
            }.start()
        }

        SahlUi.sahlAlertDialog(
            c = this,
            title = getString(R.string.export_pdf),
            customView = ScrollView(this).apply { addView(list) },
            positiveLabel = getString(R.string.pdf_a4),
            onPositive = { doExport(true) },
            neutralLabel = getString(R.string.pdf_fit),
            onNeutral = { doExport(false) },
            negativeLabel = getString(android.R.string.cancel)
        )
    }

    private fun createCollageSelected() {
        val imgs = selectedMediaList().filter { !it.isVideo }.take(4)
        if (imgs.size < 2) return
        val options = when (imgs.size) {
            2 -> listOf(
                getString(R.string.collage_id) to CollageLayout.FRONT_BACK_ID,
                getString(R.string.collage_side_by_side) to CollageLayout.SIDE_BY_SIDE,
                getString(R.string.collage_top_bottom) to CollageLayout.TOP_BOTTOM
            )
            3 -> listOf(getString(R.string.collage_grid) to CollageLayout.GRID_3)
            else -> listOf(getString(R.string.collage_grid) to CollageLayout.GRID_2X2)
        }
        SahlUi.showBottomSheetPicker(this, getString(R.string.create_collage), options.map { it.first }) { idx ->
            val layout = options[idx].second
            Thread {
                val uri = PdfAndCollageHelper.createCollage(this, imgs, layout)
                runOnUiThread {
                    selectedIds.clear()
                    updateSelectionBar()
                    reloadMedia()
                    if (uri != null) {
                        Toast.makeText(this, R.string.collage_saved, Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }
    }

    private fun shareSelected() {
        val items = visibleMedia.filter { selectedIds.contains(it.id) }
        MediaRepo.shareMultiple(this, items)
    }

    private fun trashSelected() {
        val uris = visibleMedia.filter { selectedIds.contains(it.id) }.map { it.uri }
        if (uris.isEmpty()) return
        try {
            val pi = MediaStore.createTrashRequest(contentResolver, uris, true)
            trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } catch (_: Exception) { }
    }

    inner class TimelineAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val TYPE_HEADER = 0
        private val TYPE_ITEM = 1
        private val TYPE_MEMORIES = 2

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = when (val e = timelineEntries[position]) {
            is TimelineEntry.Memories -> Long.MIN_VALUE
            is TimelineEntry.Header -> -(e.title.hashCode().toLong() and 0x7FFFFFFFL) - 1L
            is TimelineEntry.Item -> e.media.id
        }

        inner class HeaderVH(val row: LinearLayout, val tv: TextView, val countTv: TextView) : RecyclerView.ViewHolder(row)
        inner class MemoriesVH(val card: LinearLayout, val img: ImageView, val title: TextView, val sub: TextView, val close: ImageView) : RecyclerView.ViewHolder(card) {
            var thumbReq: MediaRepo.ThumbnailRequest? = null
        }
        inner class ItemVH(val box: FrameLayout, val img: ImageView, val badge: LinearLayout, val badgeText: TextView, val favIcon: ImageView, val check: TextView) : RecyclerView.ViewHolder(box) {
            var thumbReq: MediaRepo.ThumbnailRequest? = null
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            when (holder) {
                is ItemVH -> {
                    holder.thumbReq?.cancel()
                    holder.thumbReq = null
                    holder.img.tag = null
                }
                is MemoriesVH -> {
                    holder.thumbReq?.cancel()
                    holder.thumbReq = null
                    holder.img.tag = null
                }
            }
            super.onViewRecycled(holder)
        }

        override fun getItemViewType(position: Int): Int = when (timelineEntries[position]) {
            is TimelineEntry.Memories -> TYPE_MEMORIES
            is TimelineEntry.Header -> TYPE_HEADER
            is TimelineEntry.Item -> TYPE_ITEM
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val c = parent.context
            val dp = resources.displayMetrics.density
            if (viewType == TYPE_MEMORIES) {
                val card = LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = SahlUi.ripplePill(c, SahlUi.tonal(c), strokeColor = SahlUi.gold(c), strokeDp = 1f, radiusDp = 18f)
                    setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
                    layoutParams = ViewGroup.MarginLayoutParams(-1, -2).apply {
                        val m = (10 * dp).toInt()
                        setMargins(m, m, m, (4 * dp).toInt())
                    }
                    isClickable = true
                    isFocusable = true
                }
                val img = ImageView(c).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(SahlUi.thumbPlaceholder(c))
                    layoutParams = LinearLayout.LayoutParams((60 * dp).toInt(), (60 * dp).toInt())
                }
                clipRounded(img, 12f)
                val colText = LinearLayout(c).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (12 * dp).toInt() }
                }
                val titleRow = LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                titleRow.addView(ImageView(c).apply {
                    setImageResource(R.drawable.ic_sahl_star)
                    setColorFilter(SahlUi.gold(c))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt()).apply {
                        marginEnd = (6 * dp).toInt()
                    }
                })
                val title = TextView(c).apply {
                    textSize = 15f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(SahlUi.text(c))
                }
                titleRow.addView(title)
                val sub = TextView(c).apply {
                    textSize = 12.5f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(SahlUi.emerald(c))
                    setPadding(0, (2 * dp).toInt(), 0, 0)
                }
                val close = ImageView(c).apply {
                    setImageResource(R.drawable.ic_sahl_close)
                    setColorFilter(SahlUi.sub(c))
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    contentDescription = getString(R.string.action_close)
                    background = SahlUi.rippleCircle(c)
                    val p = (6 * dp).toInt()
                    setPadding(p, p, p, p)
                    layoutParams = LinearLayout.LayoutParams((32 * dp).toInt(), (32 * dp).toInt())
                }
                colText.addView(titleRow)
                colText.addView(sub)
                card.addView(img)
                card.addView(colText)
                card.addView(close)
                return MemoriesVH(card, img, title, sub, close)
            }
            if (viewType == TYPE_HEADER) {
                val row = LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt())
                    layoutParams = ViewGroup.LayoutParams(-1, -2)
                }
                val tv = TextView(c).apply {
                    textSize = 14f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(SahlUi.text(c))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                val countTv = TextView(c).apply {
                    textSize = 11.5f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(SahlUi.sub(c))
                }
                row.addView(tv)
                row.addView(countTv)
                return HeaderVH(row, tv, countTv)
            }
            val size = tileSizePx
            val box = FrameLayout(c).apply {
                layoutParams = ViewGroup.LayoutParams(size, size)
                setPadding(2, 2, 2, 2)
                foreground = SahlUi.ripplePill(c, Color.TRANSPARENT, radiusDp = 2f)
            }
            val img = ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(SahlUi.thumbPlaceholder(c))
            }
            val badge = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(0xB8000000.toInt())
                    cornerRadius = 10 * dp
                }
                setPadding((5 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
                visibility = View.GONE
            }
            badge.addView(ImageView(c).apply {
                setImageResource(R.drawable.ic_sahl_play)
                setColorFilter(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams((11 * dp).toInt(), (11 * dp).toInt()).apply {
                    marginEnd = (3 * dp).toInt()
                }
            })
            val badgeText = TextView(c).apply {
                textSize = 10.5f
                SahlUi.applyFont(this, bold = true)
                setTextColor(Color.WHITE)
            }
            badge.addView(badgeText)
            val favIcon = ImageView(c).apply {
                setImageResource(R.drawable.ic_favorite_filled)
                setColorFilter(SahlUi.gold(c))
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x88000000.toInt())
                }
                val p = (3 * dp).toInt()
                setPadding(p, p, p, p)
                visibility = View.GONE
            }
            val check = TextView(c).apply {
                text = "✓"
                textSize = 13f
                SahlUi.applyFont(this, bold = true)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(SahlUi.emerald(c))
                    setStroke((1.5f * dp).toInt().coerceAtLeast(1), SahlUi.gold(c))
                }
                visibility = View.GONE
            }
            box.addView(img, FrameLayout.LayoutParams(-1, -1))
            box.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                bottomMargin = (5 * dp).toInt(); marginEnd = (5 * dp).toInt()
            })
            box.addView(favIcon, FrameLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt(), Gravity.TOP or Gravity.START).apply {
                topMargin = (5 * dp).toInt(); marginStart = (5 * dp).toInt()
            })
            box.addView(check, FrameLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt(), Gravity.TOP or Gravity.END).apply {
                topMargin = (6 * dp).toInt(); marginEnd = (6 * dp).toInt()
            })
            return ItemVH(box, img, badge, badgeText, favIcon, check)
        }

        override fun getItemCount(): Int = timelineEntries.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val entry = timelineEntries[position]
            if (holder is MemoriesVH && entry is TimelineEntry.Memories) {
                holder.title.text = getString(R.string.on_this_day)
                holder.sub.text = "${entry.yearsAgoText} · ${getString(R.string.items_count, entry.items.size)}"
                val cover = entry.items.first()
                holder.thumbReq?.cancel()
                holder.thumbReq = null
                holder.img.tag = cover.id
                holder.thumbReq = MediaRepo.loadThumbnailAsync(this@MainActivity, cover) { id, bmp ->
                    if (holder.img.tag == id && bmp != null) holder.img.post { holder.img.setImageBitmap(bmp) }
                }
                holder.card.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                    val current = timelineEntries.getOrNull(pos) as? TimelineEntry.Memories ?: return@setOnClickListener
                    ViewerActivity.pendingItems = current.items
                    viewerLauncher.launch(Intent(this@MainActivity, ViewerActivity::class.java).putExtra("index", 0))
                }
                holder.close.setOnClickListener {
                    memoriesDismissed = true
                    refreshDisplay()
                }
                return
            }
            if (holder is HeaderVH && entry is TimelineEntry.Header) {
                holder.tv.text = entry.title
                val cnt = headerCounts[entry.title] ?: 0
                holder.countTv.text = if (cnt > 0) cnt.toString() else ""
                return
            }
            if (holder is ItemVH && entry is TimelineEntry.Item) {
                val lp = holder.box.layoutParams
                if (lp != null && (lp.width != tileSizePx || lp.height != tileSizePx)) {
                    lp.width = tileSizePx
                    lp.height = tileSizePx
                    holder.box.layoutParams = lp
                }
                val item = entry.media
                holder.thumbReq?.cancel()
                holder.thumbReq = null
                holder.img.tag = item.id
                val cached = MediaRepo.getCachedThumbnail(item.id)
                if (cached != null) {
                    holder.img.setImageBitmap(cached)
                } else {
                    holder.img.setImageBitmap(null)
                    holder.thumbReq = MediaRepo.loadThumbnailAsync(this@MainActivity, item) { id, bmp ->
                        if (holder.img.tag == id && bmp != null) {
                            holder.img.post {
                                if (holder.img.tag == id) holder.img.setImageBitmap(bmp)
                            }
                        }
                    }
                }

                if (item.isVideo) {
                    holder.badge.visibility = View.VISIBLE
                    holder.badgeText.text = MediaRepo.formatDuration(item.durationMs)
                } else {
                    holder.badge.visibility = View.GONE
                }

                val isSel = selectedIds.contains(item.id)
                holder.favIcon.visibility = if (!isSel && favorites.contains(item.id)) View.VISIBLE else View.GONE
                holder.check.visibility = if (isSel) View.VISIBLE else View.GONE
                holder.img.alpha = if (isSel) 0.68f else 1f

                holder.box.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                    val current = (timelineEntries.getOrNull(pos) as? TimelineEntry.Item)?.media ?: return@setOnClickListener
                    if (selectedIds.isNotEmpty()) {
                        if (selectedIds.contains(current.id)) selectedIds.remove(current.id) else selectedIds.add(current.id)
                        updateSelectionBar()
                        notifyItemChanged(pos)
                        return@setOnClickListener
                    }
                    if (isPickMode) {
                        setResult(RESULT_OK, Intent().setData(current.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        finish()
                        return@setOnClickListener
                    }
                    val idx = visibleMedia.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
                    ViewerActivity.pendingItems = visibleMedia
                    viewerLauncher.launch(Intent(this@MainActivity, ViewerActivity::class.java).putExtra("index", idx))
                }

                holder.box.setOnLongClickListener {
                    if (isPickMode) return@setOnLongClickListener false
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                    val current = (timelineEntries.getOrNull(pos) as? TimelineEntry.Item)?.media ?: return@setOnLongClickListener false
                    if (selectedIds.contains(current.id)) selectedIds.remove(current.id) else selectedIds.add(current.id)
                    updateSelectionBar()
                    notifyItemChanged(pos)
                    true
                }
            }
        }
    }

    inner class AlbumAdapter : RecyclerView.Adapter<AlbumAdapter.VH>() {
        inner class VH(
            val card: LinearLayout,
            val coverWrap: FrameLayout,
            val img: ImageView,
            val placeholderIcon: ImageView,
            val pinBadge: ImageView,
            val title: TextView,
            val count: TextView
        ) : RecyclerView.ViewHolder(card) {
            var thumbReq: MediaRepo.ThumbnailRequest? = null
        }

        override fun onViewRecycled(holder: VH) {
            holder.thumbReq?.cancel()
            holder.thumbReq = null
            holder.img.tag = null
            super.onViewRecycled(holder)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val c = parent.context
            val dp = resources.displayMetrics.density

            val card = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                background = SahlUi.ripplePill(c, SahlUi.card(c), strokeColor = SahlUi.line(c), radiusDp = 16f)
                setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
                layoutParams = ViewGroup.MarginLayoutParams(-1, -2).apply {
                    val m = (6 * dp).toInt()
                    setMargins(m, m, m, m)
                }
                isClickable = true
                isFocusable = true
            }
            val coverWrap = FrameLayout(c).apply {
                setBackgroundColor(SahlUi.thumbPlaceholder(c))
                layoutParams = LinearLayout.LayoutParams(-1, albumCoverSizePx)
            }
            clipRounded(coverWrap, 12f)
            val img = ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            val placeholderIcon = ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                visibility = View.GONE
            }
            val pinBadge = ImageView(c).apply {
                setImageResource(R.drawable.ic_sahl_star)
                setColorFilter(SahlUi.gold(c))
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xAA000000.toInt())
                }
                val p = (5 * dp).toInt()
                setPadding(p, p, p, p)
                visibility = View.GONE
            }
            coverWrap.addView(img, FrameLayout.LayoutParams(-1, -1))
            coverWrap.addView(placeholderIcon, FrameLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt(), Gravity.CENTER))
            coverWrap.addView(pinBadge, FrameLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt(), Gravity.TOP or Gravity.END).apply {
                topMargin = (6 * dp).toInt(); marginEnd = (6 * dp).toInt()
            })
            val title = TextView(c).apply {
                textSize = 14.5f
                SahlUi.applyFont(this, bold = true)
                setTextColor(SahlUi.text(c))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), 0)
            }
            val count = TextView(c).apply {
                textSize = 12f
                SahlUi.applyFont(this)
                setTextColor(SahlUi.sub(c))
                setPadding((4 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            }
            card.addView(coverWrap)
            card.addView(title)
            card.addView(count)
            return VH(card, coverWrap, img, placeholderIcon, pinBadge, title, count)
        }

        override fun getItemCount(): Int = albumCards.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val lp = holder.coverWrap.layoutParams
            if (lp != null && lp.height != albumCoverSizePx) {
                lp.height = albumCoverSizePx
                holder.coverWrap.layoutParams = lp
            }
            val model = albumCards[position]
            holder.title.text = model.displayTitle
            holder.count.text = if (model.type == AlbumType.FOLDER && model.isExcluded) {
                "${model.count} · ${getString(R.string.album_hidden_tag)}"
            } else {
                getString(R.string.items_count, model.count)
            }
            holder.pinBadge.visibility = if (model.type == AlbumType.FOLDER && model.isPinned) View.VISIBLE else View.GONE

            val cover = model.coverItem
            holder.thumbReq?.cancel()
            holder.thumbReq = null
            if (cover != null) {
                holder.placeholderIcon.visibility = View.GONE
                holder.coverWrap.setBackgroundColor(SahlUi.thumbPlaceholder(this@MainActivity))
                holder.img.visibility = View.VISIBLE
                holder.img.tag = cover.id
                val cached = MediaRepo.getCachedThumbnail(cover.id)
                if (cached != null) {
                    holder.img.setImageBitmap(cached)
                } else {
                    holder.img.setImageBitmap(null)
                    holder.thumbReq = MediaRepo.loadThumbnailAsync(this@MainActivity, cover) { id, bmp ->
                        if (holder.img.tag == id && bmp != null) {
                            holder.img.post { if (holder.img.tag == id) holder.img.setImageBitmap(bmp) }
                        }
                    }
                }
            } else {
                holder.img.tag = null
                holder.img.setImageBitmap(null)
                holder.img.visibility = View.GONE
                holder.placeholderIcon.visibility = View.VISIBLE
                when (model.type) {
                    AlbumType.ALL_IMAGES -> {
                        holder.coverWrap.setBackgroundColor(SahlUi.tonal(this@MainActivity))
                        holder.placeholderIcon.setImageResource(R.drawable.ic_sahl_image)
                        holder.placeholderIcon.setColorFilter(SahlUi.emerald(this@MainActivity))
                    }
                    AlbumType.FAVORITES -> {
                        holder.coverWrap.setBackgroundColor(SahlUi.warnBg(this@MainActivity))
                        holder.placeholderIcon.setImageResource(R.drawable.ic_favorite_filled)
                        holder.placeholderIcon.setColorFilter(SahlUi.gold(this@MainActivity))
                    }
                    AlbumType.VAULT -> {
                        holder.coverWrap.setBackgroundColor(SahlUi.emeraldDark(this@MainActivity))
                        holder.placeholderIcon.setImageResource(R.drawable.ic_sahl_vault)
                        holder.placeholderIcon.setColorFilter(SahlUi.gold(this@MainActivity))
                    }
                    AlbumType.TRASH -> {
                        holder.coverWrap.setBackgroundColor(SahlUi.dangerBg(this@MainActivity))
                        holder.placeholderIcon.setImageResource(R.drawable.ic_sahl_bin)
                        holder.placeholderIcon.setColorFilter(SahlUi.dangerFg(this@MainActivity))
                    }
                    AlbumType.FOLDER -> {
                        holder.coverWrap.setBackgroundColor(SahlUi.tonal(this@MainActivity))
                        holder.placeholderIcon.setImageResource(R.drawable.ic_sahl_folder)
                        holder.placeholderIcon.setColorFilter(SahlUi.emerald(this@MainActivity))
                    }
                }
            }

            holder.card.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val current = albumCards.getOrNull(pos) ?: return@setOnClickListener
                when (current.type) {
                    AlbumType.ALL_IMAGES -> openAlbum(AlbumType.ALL_IMAGES, null, current.displayTitle)
                    AlbumType.FAVORITES -> openAlbum(AlbumType.FAVORITES, null, current.displayTitle)
                    AlbumType.VAULT -> startActivity(Intent(this@MainActivity, VaultActivity::class.java))
                    AlbumType.TRASH -> viewerLauncher.launch(Intent(this@MainActivity, TrashActivity::class.java))
                    AlbumType.FOLDER -> openAlbum(AlbumType.FOLDER, current.bucketName, current.displayTitle)
                }
            }

            holder.card.setOnLongClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                val current = albumCards.getOrNull(pos) ?: return@setOnLongClickListener false
                if (current.type != AlbumType.FOLDER || current.bucketName == null) return@setOnLongClickListener false
                val albumName = current.bucketName
                val pinLabel = if (current.isPinned) getString(R.string.album_unpin) else getString(R.string.album_pin)
                val hideLabel = if (current.isExcluded) getString(R.string.album_include) else getString(R.string.album_exclude)
                SahlUi.showBottomSheetPicker(this@MainActivity, albumName, listOf(pinLabel, hideLabel)) { which ->
                    if (which == 0) {
                        val nowPinned = MediaRepo.togglePinnedAlbum(this@MainActivity, albumName)
                        if (nowPinned) pinnedAlbums.add(albumName) else pinnedAlbums.remove(albumName)
                        val msg = if (nowPinned) getString(R.string.album_pinned, albumName) else getString(R.string.album_unpinned, albumName)
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    } else {
                        val nowExcl = MediaRepo.toggleExcludedAlbum(this@MainActivity, albumName)
                        if (nowExcl) excludedAlbums.add(albumName) else excludedAlbums.remove(albumName)
                    }
                    refreshDisplay()
                }
                true
            }
        }
    }
}
