package com.sahl.gallery

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class ViewerActivity : ComponentActivity() {
    companion object {
        const val EXTRA_CAMERA_ROLL = "com.sahl.extra.CAMERA_ROLL"
        const val EXTRA_SESSION_URIS = "com.sahl.extra.SESSION_URIS"
        private const val STATE_ACTIVE_URI = "state_active_uri"
        private const val STATE_ACTIVE_BUCKET = "state_active_bucket"
        private const val STATE_CAMERA_ROLL = "state_camera_roll"
        private const val STATE_SESSION_URIS = "state_session_uris"
        private const val FAVORITE_GOLD = 0xFFD4AF37.toInt()
        private const val BAR_RIPPLE_COLOR = 0x33FFFFFF

        var pendingItems: List<MediaItem> = emptyList()
        var knownAlbumNames: List<String> = emptyList()
    }

    private var items: MutableList<MediaItem> = mutableListOf()
    private var favorites: MutableSet<Long> = mutableSetOf()
    private lateinit var backdropView: View
    private lateinit var pager: ViewPager2
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var btnFavIcon: ImageView
    private lateinit var btnFavLabel: TextView
    private lateinit var btnEdit: LinearLayout
    private var chromeVisible = true
    private val viewerDateFormat by lazy { SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault()) }
    private var activeItemId: Long? = null
    private var isResumed = false
    private var pendingVaultFile: File? = null
    private var pendingTrashItemKey: String? = null
    private var savedActiveUri: String? = null
    private var savedBucket: String? = null
    private var isCameraRoll: Boolean = false
    private var sessionUris: ArrayList<Uri> = arrayListOf()
    private val viewerExecutor = Executors.newFixedThreadPool(3)
    private val decodeLock = Any()
    private val inFlightDecodes = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val viewerMaxPixels: Long by lazy {
        val dm = resources.displayMetrics
        val area = dm.widthPixels.toLong() * dm.heightPixels.toLong()
        (area * 4L).coerceIn(4_000_000L, 12_000_000L)
    }
    private val activeVideoViews = HashMap<String, VideoView>()
    private val activePlayButtons = HashMap<String, ImageView>()
    private val activeVideoOverlays = HashMap<String, View>()
    private val activeZoomViews = HashMap<String, ZoomImageView>()
    private var bottomBarHeightPx = 0
    private var isWindowTranslucent = false

    private val trashLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        val targetKey = pendingTrashItemKey
        pendingTrashItemKey = null
        if (res.resultCode == RESULT_OK) {
            if (pendingVaultFile != null) {
                pendingVaultFile = null
                Toast.makeText(this, R.string.vault_added, Toast.LENGTH_SHORT).show()
            }
            val pos = if (targetKey != null) {
                items.indexOfFirst { it.uriString == targetKey }
            } else {
                pager.currentItem
            }
            if (pos in items.indices) {
                val removed = items.removeAt(pos)
                activeVideoViews.remove(removed.uriString)?.let { vv ->
                    try { vv.stopPlayback() } catch (_: Exception) { }
                }
                activePlayButtons.remove(removed.uriString)
                activeVideoOverlays.remove(removed.uriString)
                activeZoomViews.remove(removed.uriString)
                if (items.isEmpty()) {
                    setResult(RESULT_OK)
                    finish()
                } else {
                    pager.adapter?.notifyItemRemoved(pos)
                    activeItemId = currentItem()?.id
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

    private fun extractSessionUris(sourceIntent: Intent, savedState: Bundle?): ArrayList<Uri> {
        val fromSaved = if (savedState != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                savedState.getParcelableArrayList(STATE_SESSION_URIS, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                savedState.getParcelableArrayList<Uri>(STATE_SESSION_URIS)
            }
        } else null
        if (!fromSaved.isNullOrEmpty()) return ArrayList(fromSaved)

        val fromIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            sourceIntent.getParcelableArrayListExtra(EXTRA_SESSION_URIS, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            sourceIntent.getParcelableArrayListExtra<Uri>(EXTRA_SESSION_URIS)
        }
        return if (fromIntent != null) ArrayList(fromIntent) else arrayListOf()
    }

    private fun findIndexByUri(list: List<MediaItem>, targetUriStr: String): Int {
        val exact = list.indexOfFirst { it.uriString == targetUriStr }
        if (exact >= 0) return exact
        val targetKey = MediaRepo.canonicalMediaKey(Uri.parse(targetUriStr))
        return list.indexOfFirst { MediaRepo.canonicalMediaKey(it.uri) == targetKey }
    }

    private fun loadExternalContextAsync(
        targetUri: Uri,
        fallbackMime: String?,
        cameraRoll: Boolean,
        sessions: List<Uri>,
        restoredBucket: String?
    ) {
        if (viewerExecutor.isShutdown) return
        viewerExecutor.execute {
            val loaded = if (restoredBucket != null && !cameraRoll && sessions.isEmpty()) {
                val bucketList = MediaRepo.loadBucketMedia(this, restoredBucket, includeHidden = false)
                if (bucketList.isNotEmpty()) {
                    val targetKey = MediaRepo.canonicalMediaKey(targetUri)
                    if (bucketList.any { MediaRepo.canonicalMediaKey(it.uri) == targetKey }) {
                        bucketList
                    } else {
                        val resolved = MediaRepo.loadMediaByUri(this, targetUri, includeHidden = true)
                            ?: MediaRepo.buildFallbackItem(this, targetUri, fallbackMime)
                        (bucketList + resolved).sortedByDescending { it.dateAddedSec }
                    }
                } else {
                    MediaRepo.loadExternalViewerContext(this, targetUri, fallbackMime, false, emptyList())
                }
            } else {
                MediaRepo.loadExternalViewerContext(this, targetUri, fallbackMime, cameraRoll, sessions)
            }
            if (loaded.isEmpty()) return@execute
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val anchorUri = currentItem()?.uriString ?: targetUri.toString()
                items.clear()
                items.addAll(loaded)
                pager.adapter?.notifyDataSetChanged()
                val idx = findIndexByUri(items, anchorUri).coerceAtLeast(0)
                activeItemId = items.getOrNull(idx)?.id
                pager.setCurrentItem(idx, false)
                updateHeader()
                prefetchAround(idx)
            }
        }
    }

    private fun loadViewerBitmapAsync(item: MediaItem, onReady: ((Bitmap?) -> Unit)? = null) {
        if (item.isVideo) {
            onReady?.invoke(null)
            return
        }
        val key = item.uriString
        MediaRepo.getCachedViewerBitmap(key)?.let { cached ->
            onReady?.invoke(cached)
            return
        }
        if (viewerExecutor.isShutdown) {
            onReady?.invoke(null)
            return
        }
        var shouldStart = false
        synchronized(decodeLock) {
            val existing = inFlightDecodes[key]
            if (existing != null) {
                if (onReady != null) existing.add(onReady)
            } else {
                val waiters = ArrayList<(Bitmap?) -> Unit>(2)
                if (onReady != null) waiters.add(onReady)
                inFlightDecodes[key] = waiters
                shouldStart = true
            }
        }
        if (!shouldStart) return

        val appCtx = applicationContext
        val maxPx = viewerMaxPixels
        viewerExecutor.execute {
            val decoded = MediaRepo.decodeSampledBitmap(appCtx, item.uri, maxPx)
            if (decoded != null) {
                MediaRepo.putCachedViewerBitmap(key, decoded)
            }
            val waiters = synchronized(decodeLock) {
                inFlightDecodes.remove(key).orEmpty()
            }
            if (waiters.isNotEmpty()) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    waiters.forEach { it(decoded) }
                }
            }
        }
    }

    private fun prefetchAround(position: Int) {
        if (viewerExecutor.isShutdown || items.isEmpty()) return
        val appCtx = applicationContext
        for (offset in intArrayOf(0, 1, -1)) {
            val idx = position + offset
            val item = items.getOrNull(idx) ?: continue
            if (!item.isVideo) {
                loadViewerBitmapAsync(item, onReady = null)
            } else if (MediaRepo.getCachedThumbnail(item.id) == null) {
                viewerExecutor.execute { MediaRepo.preloadThumbnail(appCtx, item) }
            }
        }
        for (offset in intArrayOf(2, -2)) {
            val idx = position + offset
            val item = items.getOrNull(idx) ?: continue
            if (MediaRepo.getCachedThumbnail(item.id) == null) {
                viewerExecutor.execute { MediaRepo.preloadThumbnail(appCtx, item) }
            }
        }
    }

    private fun viewerCircleRipple(): Drawable {
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(BAR_RIPPLE_COLOR), null, mask)
    }

    private fun viewerRoundedRipple(radiusDp: Float = 12f): Drawable {
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = SahlUi.dpf(this@ViewerActivity, radiusDp)
        }
        return RippleDrawable(ColorStateList.valueOf(BAR_RIPPLE_COLOR), null, mask)
    }

    private fun pauseAllVideos(exceptKey: String? = null) {
        activeVideoViews.forEach { (key, vv) ->
            if (key != exceptKey) {
                try {
                    if (vv.isPlaying) vv.pause()
                } catch (_: Exception) { }
                activePlayButtons[key]?.setImageResource(R.drawable.ic_sahl_play)
            }
        }
    }

    private fun isCurrentPageZoomed(): Boolean {
        val key = currentItem()?.uriString ?: return false
        return activeZoomViews[key]?.isZoomed() == true
    }

    private fun finishWithoutTransition() {
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun setSwipeDismissTranslucency(enabled: Boolean) {
        if (isWindowTranslucent == enabled) return
        isWindowTranslucent = enabled
        if (enabled) {
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setTranslucent(true)
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setTranslucent(false)
            }
            window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        }
    }

    private inner class SwipeDismissLayout(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private val dismissDistancePx = SahlUi.dpf(context, 110f)
        private val dismissVelocityPx = 1200f
        private var downX = 0f
        private var downY = 0f
        private var isDismissDragging = false
        private var dragCanceled = false
        private var velocityTracker: VelocityTracker? = null

        private fun isPointInView(v: View, x: Float, y: Float): Boolean {
            if (v.visibility != View.VISIBLE || v.alpha <= 0.01f) return false
            return x >= v.left && x <= v.right && y >= v.top && y <= v.bottom
        }

        private fun recycleVelocityTracker() {
            velocityTracker?.recycle()
            velocityTracker = null
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isDismissDragging = false
                    val inVideoOverlay = currentItem()?.isVideo == true &&
                        chromeVisible &&
                        ev.y >= height - bottomBarHeightPx - SahlUi.dp(context, 116f)
                    dragCanceled = isPointInView(topBar, ev.x, ev.y) || isPointInView(bottomBar, ev.x, ev.y) || inVideoOverlay
                    downX = ev.x
                    downY = ev.y
                    recycleVelocityTracker()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                    return false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (!isDismissDragging && ev.pointerCount > 1) {
                        dragCanceled = true
                    }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isDismissDragging) return true
                    if (dragCanceled || ev.pointerCount != 1 || isCurrentPageZoomed() || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) {
                        return false
                    }
                    velocityTracker?.addMovement(ev)
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (abs(dx) > touchSlop && abs(dx) >= abs(dy)) {
                        dragCanceled = true
                        return false
                    }
                    if (dy > touchSlop && abs(dy) > abs(dx) * 1.3f) {
                        isDismissDragging = true
                        pager.animate().cancel()
                        backdropView.animate().cancel()
                        topBar.animate().cancel()
                        bottomBar.animate().cancel()
                        setSwipeDismissTranslucency(true)
                        pager.isUserInputEnabled = false
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!isDismissDragging) {
                        recycleVelocityTracker()
                    }
                }
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (!isDismissDragging) return super.onTouchEvent(ev)
            velocityTracker?.addMovement(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val dy = (ev.y - downY).coerceAtLeast(0f)
                    val maxDrag = (height * 0.45f).coerceAtLeast(SahlUi.dpf(context, 220f))
                    val progress = (dy / maxDrag).coerceIn(0f, 1f)
                    pager.translationY = dy
                    val scale = 1f - progress * 0.22f
                    pager.scaleX = scale
                    pager.scaleY = scale
                    backdropView.alpha = 1f - progress * 0.85f
                    if (chromeVisible) {
                        val hudAlpha = (1f - progress * 2.5f).coerceIn(0f, 1f)
                        topBar.alpha = hudAlpha
                        bottomBar.alpha = hudAlpha
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = (ev.y - downY).coerceAtLeast(0f)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    recycleVelocityTracker()
                    isDismissDragging = false
                    pager.isUserInputEnabled = true

                    val shouldDismiss = ev.actionMasked == MotionEvent.ACTION_UP &&
                        (dy > dismissDistancePx || vy > dismissVelocityPx)
                    if (shouldDismiss) {
                        pauseAllVideos()
                        val targetY = height.toFloat().coerceAtLeast(SahlUi.dpf(context, 480f))
                        pager.animate()
                            .translationY(targetY)
                            .scaleX(0.75f)
                            .scaleY(0.75f)
                            .alpha(0f)
                            .setDuration(180L)
                            .withEndAction {
                                if (!isFinishing && !isDestroyed) {
                                    finishWithoutTransition()
                                }
                            }
                            .start()
                        backdropView.animate().alpha(0f).setDuration(180L).start()
                        topBar.animate().alpha(0f).setDuration(120L).start()
                        bottomBar.animate().alpha(0f).setDuration(120L).start()
                    } else {
                        pager.animate()
                            .translationY(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(200L)
                            .start()
                        backdropView.animate()
                            .alpha(1f)
                            .setDuration(200L)
                            .withEndAction {
                                if (!isDismissDragging && !isFinishing && !isDestroyed) {
                                    setSwipeDismissTranslucency(false)
                                }
                            }
                            .start()
                        if (chromeVisible) {
                            topBar.animate().alpha(1f).setDuration(200L).start()
                            bottomBar.animate().alpha(1f).setDuration(200L).start()
                        }
                    }
                    return true
                }
            }
            return true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        SahlUi.applyEdgeToEdge(this, darkBars = true)
        favorites = MediaRepo.getFavorites(this)

        val externalUri: Uri? = intent.data
        val startIndex = intent.getIntExtra("index", 0)
        savedActiveUri = savedInstanceState?.getString(STATE_ACTIVE_URI)
        savedBucket = savedInstanceState?.getString(STATE_ACTIVE_BUCKET)
        isCameraRoll = savedInstanceState?.getBoolean(STATE_CAMERA_ROLL, false)
            ?: intent.getBooleanExtra(EXTRA_CAMERA_ROLL, false)
        sessionUris = extractSessionUris(intent, savedInstanceState)

        var asyncLoadTarget: Uri? = null
        var asyncFallbackMime: String? = null
        var asyncBucket: String? = null
        var initialIndex = startIndex

        if (pendingItems.isNotEmpty() && externalUri == null) {
            items = pendingItems.toMutableList()
            val savedUri = savedActiveUri
            if (savedUri != null) {
                val found = findIndexByUri(items, savedUri)
                if (found >= 0) initialIndex = found
            }
        } else if (externalUri != null) {
            val anchorUri = savedActiveUri?.let { Uri.parse(it) } ?: externalUri
            items = mutableListOf(MediaRepo.buildFallbackItem(this, anchorUri, intent.type))
            initialIndex = 0
            asyncLoadTarget = anchorUri
            asyncFallbackMime = intent.type
            asyncBucket = savedBucket
        } else if (savedActiveUri != null) {
            val restoredUri = Uri.parse(savedActiveUri)
            items = mutableListOf(MediaRepo.buildFallbackItem(this, restoredUri, null))
            initialIndex = 0
            asyncLoadTarget = restoredUri
            asyncBucket = savedBucket
        } else {
            finish()
            return
        }

        val dp = resources.displayMetrics.density
        val root = SwipeDismissLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        backdropView = View(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(backdropView, FrameLayout.LayoutParams(-1, -1))
        val clampedInitialIndex = initialIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        activeItemId = items.getOrNull(clampedInitialIndex)?.id

        pager = ViewPager2(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            adapter = ViewerAdapter()
            offscreenPageLimit = 1
            setPageTransformer { page, position ->
                val absPos = kotlin.math.abs(position).coerceIn(0f, 1f)
                page.alpha = 1f - absPos * 0.25f
                val s = 1f - absPos * 0.05f
                page.scaleX = s
                page.scaleY = s
            }
            setCurrentItem(clampedInitialIndex, false)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    val activeItem = items.getOrNull(position)
                    activeItemId = activeItem?.id
                    updateHeader()
                    pauseAllVideos(exceptKey = activeItem?.uriString)
                    prefetchAround(position)
                }

                override fun onPageScrollStateChanged(state: Int) {
                    if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                        pauseAllVideos()
                    }
                }
            })
        }
        root.addView(pager, FrameLayout.LayoutParams(-1, -1))

        // Top Bar with smooth gradient scrim
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(205, 0, 0, 0), Color.argb(120, 0, 0, 0), Color.TRANSPARENT)
            )
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (22 * dp).toInt())
        }
        val iconBtnSize = SahlUi.dp(this, 40f)
        val iconBtnPad = SahlUi.dp(this, 8f)
        val btnBack = ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = getString(R.string.back_cd)
            background = viewerCircleRipple()
            setPadding(iconBtnPad, iconBtnPad, iconBtnPad, iconBtnPad)
            layoutParams = LinearLayout.LayoutParams(iconBtnSize, iconBtnSize).apply {
                marginEnd = SahlUi.dp(this@ViewerActivity, 6f)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { finish() }
        }
        topBar.addView(btnBack)
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        titleText = TextView(this).apply {
            textSize = 15.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        subtitleText = TextView(this).apply {
            textSize = 12f
            SahlUi.applyFont(this, bold = false)
            setTextColor(Color.argb(210, 235, 235, 230))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(titleText)
        titleCol.addView(subtitleText)
        topBar.addView(titleCol)
        val btnMore = ImageView(this).apply {
            setImageResource(R.drawable.ic_more_vert)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = getString(R.string.more_options)
            background = viewerCircleRipple()
            setPadding(iconBtnPad, iconBtnPad, iconBtnPad, iconBtnPad)
            layoutParams = LinearLayout.LayoutParams(iconBtnSize, iconBtnSize).apply {
                marginStart = SahlUi.dp(this@ViewerActivity, 6f)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { showMoreMenu() }
        }
        topBar.addView(btnMore)
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Bottom Bar with smooth gradient scrim
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(220, 0, 0, 0), Color.argb(135, 0, 0, 0), Color.TRANSPARENT)
            )
            setPadding((8 * dp).toInt(), (22 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
        }
        val bottomIconSz = SahlUi.dp(this, 22f)
        fun actionBtn(iconRes: Int, label: String, onClick: () -> Unit): Triple<LinearLayout, ImageView, TextView> {
            val iconView = ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(bottomIconSz, bottomIconSz)
            }
            val labelView = TextView(this).apply {
                text = label
                textSize = 11f
                SahlUi.applyFont(this, bold = false)
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    topMargin = SahlUi.dp(this@ViewerActivity, 4f)
                }
            }
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = viewerRoundedRipple(12f)
                contentDescription = label
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setPadding(
                    SahlUi.dp(this@ViewerActivity, 4f),
                    SahlUi.dp(this@ViewerActivity, 6f),
                    SahlUi.dp(this@ViewerActivity, 4f),
                    SahlUi.dp(this@ViewerActivity, 6f)
                )
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                addView(iconView)
                addView(labelView)
            }
            return Triple(container, iconView, labelView)
        }

        val (favBtn, favIcon, favLabel) = actionBtn(R.drawable.ic_favorite_border, getString(R.string.action_favorite)) { toggleFav() }
        btnFavIcon = favIcon
        btnFavLabel = favLabel
        val (editBtn, _, _) = actionBtn(R.drawable.ic_edit, getString(R.string.action_edit)) { openEditor() }
        btnEdit = editBtn
        val (btnShare, _, _) = actionBtn(R.drawable.ic_share, getString(R.string.action_share)) { showShareSheet() }
        val (btnInfo, _, _) = actionBtn(R.drawable.ic_info, getString(R.string.action_info)) { showInfo() }
        val (btnDelete, _, _) = actionBtn(R.drawable.ic_trash, getString(R.string.action_delete)) { trashCurrent() }

        bottomBar.addView(favBtn)
        bottomBar.addView(btnEdit)
        bottomBar.addView(btnShare)
        bottomBar.addView(btnInfo)
        bottomBar.addView(btnDelete)
        root.addView(bottomBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        bottomBar.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val h = v.height
            if (h > 0 && h != bottomBarHeightPx) {
                bottomBarHeightPx = h
                updateVideoOverlayMargins()
            }
        }
        root.setOnApplyWindowInsetsListener { _, insets ->
            val topIns = insets.getInsets(
                android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout()
            )
            val navIns = insets.getInsets(
                android.view.WindowInsets.Type.navigationBars() or android.view.WindowInsets.Type.displayCutout()
            )
            val sideLeft = maxOf(topIns.left, navIns.left)
            val sideRight = maxOf(topIns.right, navIns.right)
            topBar.setPadding(
                (12 * dp).toInt() + sideLeft,
                (10 * dp).toInt() + topIns.top,
                (12 * dp).toInt() + sideRight,
                (22 * dp).toInt()
            )
            bottomBar.setPadding(
                (8 * dp).toInt() + sideLeft,
                (22 * dp).toInt(),
                (8 * dp).toInt() + sideRight,
                (8 * dp).toInt() + navIns.bottom
            )
            insets
        }
        root.requestApplyInsets()

        setContentView(root)
        updateHeader()
        prefetchAround(clampedInitialIndex)

        asyncLoadTarget?.let { uri ->
            loadExternalContextAsync(uri, asyncFallbackMime, isCameraRoll, sessionUris, asyncBucket)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val cur = if (::pager.isInitialized) currentItem() else null
        (cur?.uriString ?: savedActiveUri)?.let { outState.putString(STATE_ACTIVE_URI, it) }
        (cur?.bucket?.takeIf { it.isNotBlank() } ?: savedBucket)?.let { outState.putString(STATE_ACTIVE_BUCKET, it) }
        outState.putBoolean(STATE_CAMERA_ROLL, isCameraRoll)
        if (sessionUris.isNotEmpty()) {
            outState.putParcelableArrayList(STATE_SESSION_URIS, ArrayList(sessionUris))
        }
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
    }

    override fun onPause() {
        isResumed = false
        pauseAllVideos()
        super.onPause()
    }

    override fun onDestroy() {
        activeVideoViews.values.forEach { vv ->
            try { vv.stopPlayback() } catch (_: Exception) { }
        }
        activeVideoViews.clear()
        activePlayButtons.clear()
        activeVideoOverlays.clear()
        activeZoomViews.clear()
        synchronized(decodeLock) {
            inFlightDecodes.clear()
        }
        viewerExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun currentItem(): MediaItem? = items.getOrNull(pager.currentItem)

    private fun updateHeader() {
        val item = currentItem() ?: return
        titleText.text = item.name
        val posLabel = if (items.size > 1) "${pager.currentItem + 1} / ${items.size}" else ""
        val dateLabel = if (item.dateAddedSec > 0L) viewerDateFormat.format(Date(item.dateAddedSec * 1000L)) else ""
        val parts = ArrayList<String>(3)
        if (posLabel.isNotEmpty()) parts.add(posLabel)
        if (dateLabel.isNotEmpty()) parts.add(dateLabel)
        if (item.isVideo && item.durationMs > 0L) parts.add(MediaRepo.formatDuration(item.durationMs))
        subtitleText.text = parts.joinToString(" · ")
        subtitleText.visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE
        val isFav = favorites.contains(item.id)
        btnFavIcon.setImageResource(if (isFav) R.drawable.ic_favorite_filled else R.drawable.ic_favorite_border)
        val favColor = if (isFav) FAVORITE_GOLD else Color.WHITE
        btnFavIcon.setColorFilter(favColor)
        btnFavLabel.setTextColor(favColor)
        btnEdit.visibility = if (item.isVideo) View.GONE else View.VISIBLE
    }

    private fun updateVideoOverlayMargins() {
        val margin = bottomBarHeightPx.takeIf { it > 0 } ?: SahlUi.dp(this, 108f)
        activeVideoOverlays.values.forEach { ov ->
            val lp = ov.layoutParams as? FrameLayout.LayoutParams ?: return@forEach
            if (lp.bottomMargin != margin) {
                lp.bottomMargin = margin
                ov.layoutParams = lp
            }
        }
    }

    private fun toggleChrome() {
        chromeVisible = !chromeVisible
        val targetAlpha = if (chromeVisible) 1f else 0f
        val views = listOf<View>(topBar, bottomBar) + activeVideoOverlays.values
        views.forEach { v ->
            v.animate().cancel()
            if (chromeVisible) {
                v.visibility = View.VISIBLE
                v.animate().alpha(targetAlpha).setDuration(180L).start()
            } else {
                v.animate().alpha(targetAlpha).setDuration(160L).withEndAction {
                    if (!chromeVisible) v.visibility = View.GONE
                }.start()
            }
        }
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
        val opts = listOf(
            getString(R.string.share_original),
            getString(R.string.share_clean),
            getString(R.string.share_compress)
        )
        SahlUi.showBottomSheetPicker(
            c = this,
            title = getString(R.string.action_share),
            items = opts
        ) { which ->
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
        }
    }

    private fun showCompressDialog(item: MediaItem, shareAfter: Boolean) {
        val dp = resources.displayMetrics.density
        val presets = listOf(
            CompressPreset.UNDER_500KB.label,
            CompressPreset.UNDER_1MB.label,
            CompressPreset.MAX_1080P.label,
            CompressPreset.CUSTOM.label
        )
        SahlUi.showBottomSheetPicker(
            c = this,
            title = getString(R.string.compress_title),
            items = presets
        ) { which ->
            val preset = CompressPreset.entries[which]
            if (preset == CompressPreset.CUSTOM) {
                var q = 80
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
                }
                val lbl = TextView(this).apply {
                    text = "Quality: 80%"
                    textSize = 14f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(SahlUi.text(this@ViewerActivity))
                    setPadding(0, 0, 0, (8 * dp).toInt())
                }
                val sb = SeekBar(this).apply {
                    max = 90
                    progress = 70
                    thumbTintList = ColorStateList.valueOf(SahlUi.gold(this@ViewerActivity))
                    progressTintList = ColorStateList.valueOf(SahlUi.gold(this@ViewerActivity))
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
                SahlUi.sahlAlertDialog(
                    c = this,
                    title = getString(R.string.compress_title),
                    customView = box,
                    positiveLabel = getString(if (shareAfter) R.string.action_share else R.string.compress_save_copy),
                    onPositive = { runCompress(item, preset, q, !shareAfter) },
                    negativeLabel = getString(android.R.string.cancel)
                )
            } else {
                runCompress(item, preset, 85, !shareAfter)
            }
        }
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
        if (viewerExecutor.isShutdown) return
        viewerExecutor.execute {
            val details = MediaRepo.readExifDetails(this, item)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                showMediaInfoBottomSheet(item, details)
            }
        }
    }

    private fun showMediaInfoBottomSheet(item: MediaItem, details: ExifDetails) {
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val surfaceColor = Color.parseColor("#131D1A")
        val borderColor = Color.parseColor("#253732")
        val emeraldFill = Color.parseColor("#0B5D4B")
        val tonalFill = Color.parseColor("#1C2B27")
        val goldAccent = FAVORITE_GOLD
        val textPrimary = Color.parseColor("#EDEBE4")
        val textMuted = Color.parseColor("#9BA8A3")
        val dividerColor = Color.parseColor("#21322D")

        val basePadH = SahlUi.dp(this, 20f)
        val basePadTop = SahlUi.dp(this, 10f)
        val basePadBottom = SahlUi.dp(this, 20f)

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val r = SahlUi.dpf(this@ViewerActivity, 24f)
            background = GradientDrawable().apply {
                setColor(surfaceColor)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(SahlUi.dp(this@ViewerActivity, 1f).coerceAtLeast(1), borderColor)
            }
            setPadding(basePadH, basePadTop, basePadH, basePadBottom)
        }
        sheet.setOnApplyWindowInsetsListener { v, insets ->
            val navIns = insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())
            v.setPadding(
                basePadH + navIns.left,
                basePadTop,
                basePadH + navIns.right,
                basePadBottom + navIns.bottom
            )
            insets
        }

        // Drag handle pill
        sheet.addView(View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3B4E48"))
                cornerRadius = SahlUi.dpf(this@ViewerActivity, 3f)
            }
            layoutParams = LinearLayout.LayoutParams(SahlUi.dp(this@ViewerActivity, 42f), SahlUi.dp(this@ViewerActivity, 4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = SahlUi.dp(this@ViewerActivity, 14f)
            }
        })

        // Header row
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, SahlUi.dp(this@ViewerActivity, 12f))
        }
        headerRow.addView(TextView(this).apply {
            text = getString(R.string.action_info)
            textSize = 18.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        if (item.mimeType.isNotBlank()) {
            headerRow.addView(TextView(this).apply {
                text = item.mimeType.substringAfter('/').uppercase(Locale.US)
                textSize = 11f
                SahlUi.applyFont(this, bold = true)
                setTextColor(goldAccent)
                background = GradientDrawable().apply {
                    setColor(tonalFill)
                    cornerRadius = SahlUi.dpf(this@ViewerActivity, 10f)
                    setStroke(SahlUi.dp(this@ViewerActivity, 1f).coerceAtLeast(1), borderColor)
                }
                setPadding(
                    SahlUi.dp(this@ViewerActivity, 10f),
                    SahlUi.dp(this@ViewerActivity, 4f),
                    SahlUi.dp(this@ViewerActivity, 10f),
                    SahlUi.dp(this@ViewerActivity, 4f)
                )
            })
        }
        sheet.addView(headerRow)

        // Build structured rows from MediaItem + EXIF summary
        val rows = mutableListOf<Pair<String, String>>()
        rows.add(getString(R.string.info_filename) to item.name)
        if (item.bucket.isNotBlank()) {
            rows.add(getString(R.string.info_album) to item.bucket)
        }
        rows.add(getString(R.string.info_size) to MediaRepo.formatBytes(item.sizeBytes))
        val formattedDate = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            .format(Date(item.dateAddedSec * 1000L))
        rows.add(getString(R.string.info_date) to formattedDate)
        if (item.isVideo && item.durationMs > 0L) {
            rows.add(getString(R.string.info_duration) to MediaRepo.formatDuration(item.durationMs))
        }

        // Parse extra EXIF lines (Resolution, Camera, ISO/f/exp/focal, GPS)
        val lines = details.summary.lines().map { it.trim() }.filter { it.isNotEmpty() }
        for (line in lines.drop(1)) {
            when {
                line.startsWith("Album:") || line.startsWith("Size:") || line.startsWith("Date:") -> Unit
                line.startsWith("Resolution:") ->
                    rows.add(getString(R.string.info_resolution) to line.removePrefix("Resolution:").trim())
                line.startsWith("Camera:") ->
                    rows.add(getString(R.string.info_camera) to line.removePrefix("Camera:").trim())
                line.startsWith("GPS:") ->
                    rows.add(getString(R.string.info_gps) to line.removePrefix("GPS:").trim())
                else ->
                    rows.add(getString(R.string.info_exif) to line)
            }
        }

        val infoList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(tonalFill)
                cornerRadius = SahlUi.dpf(this@ViewerActivity, 16f)
                setStroke(SahlUi.dp(this@ViewerActivity, 1f).coerceAtLeast(1), borderColor)
            }
            setPadding(
                SahlUi.dp(this@ViewerActivity, 14f),
                SahlUi.dp(this@ViewerActivity, 6f),
                SahlUi.dp(this@ViewerActivity, 14f),
                SahlUi.dp(this@ViewerActivity, 6f)
            )
        }

        rows.forEachIndexed { idx, (label, value) ->
            if (idx > 0) {
                infoList.addView(View(this).apply {
                    setBackgroundColor(dividerColor)
                    layoutParams = LinearLayout.LayoutParams(-1, SahlUi.dp(this@ViewerActivity, 1f).coerceAtLeast(1))
                })
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, SahlUi.dp(this@ViewerActivity, 10f), 0, SahlUi.dp(this@ViewerActivity, 10f))
            }
            row.addView(TextView(this).apply {
                text = label
                textSize = 12.5f
                SahlUi.applyFont(this, bold = true)
                setTextColor(goldAccent)
                layoutParams = LinearLayout.LayoutParams(SahlUi.dp(this@ViewerActivity, 96f), -2).apply {
                    marginEnd = SahlUi.dp(this@ViewerActivity, 10f)
                }
            })
            row.addView(TextView(this).apply {
                text = value
                textSize = 13.5f
                SahlUi.applyFont(this, bold = false)
                setTextColor(textPrimary)
                setTextIsSelectable(true)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            infoList.addView(row)
        }

        sheet.addView(
            ScrollView(this).apply { addView(infoList) },
            LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = SahlUi.dp(this@ViewerActivity, 16f)
            }
        )

        // Action buttons row
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        fun darkSheetPill(label: String, filled: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 13.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(if (filled) Color.WHITE else textPrimary)
            gravity = Gravity.CENTER
            background = SahlUi.ripplePill(
                this@ViewerActivity,
                fillColor = if (filled) emeraldFill else tonalFill,
                strokeColor = if (filled) goldAccent else borderColor,
                radiusDp = 22f,
                rippleColor = BAR_RIPPLE_COLOR
            )
            setPadding(
                SahlUi.dp(this@ViewerActivity, 16f),
                SahlUi.dp(this@ViewerActivity, 10f),
                SahlUi.dp(this@ViewerActivity, 16f),
                SahlUi.dp(this@ViewerActivity, 10f)
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

        details.latLong?.let { ll ->
            btnRow.addView(darkSheetPill(getString(R.string.open_in_maps), filled = false) {
                try {
                    val geo = Uri.parse("geo:${ll[0]},${ll[1]}?q=${ll[0]},${ll[1]}")
                    startActivity(Intent(Intent.ACTION_VIEW, geo))
                } catch (_: Exception) { }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    marginEnd = SahlUi.dp(this@ViewerActivity, 8f)
                }
            })
        }

        btnRow.addView(darkSheetPill(getString(R.string.info_copy_details), filled = false) {
            val copyText = rows.joinToString("\n") { "${it.first}: ${it.second}" }
            getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("media_info", copyText))
            Toast.makeText(this@ViewerActivity, R.string.info_copied, Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = SahlUi.dp(this@ViewerActivity, 8f)
            }
        })

        btnRow.addView(darkSheetPill(getString(R.string.info_done), filled = true) {
            dlg.dismiss()
        })

        sheet.addView(btnRow)

        dlg.setContentView(sheet)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dlg.show()
        sheet.requestApplyInsets()
    }

    private fun trashCurrent() {
        val item = currentItem() ?: return
        trashItem(item)
    }

    private fun trashItem(item: MediaItem) {
        try {
            pendingTrashItemKey = item.uriString
            val pi = MediaStore.createTrashRequest(contentResolver, listOf(item.uri), true)
            trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        } catch (_: Exception) {
            pendingTrashItemKey = null
            pendingVaultFile?.delete()
            pendingVaultFile = null
            Toast.makeText(this, "Cannot delete this item", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pickAlbumAndTransfer(item: MediaItem, moveAfterCopy: Boolean) {
        val albums = (knownAlbumNames + listOf("SahlGallery", "Camera", "Pictures"))
            .distinct()
            .filter { it.isNotBlank() }
        val choices = albums + getString(R.string.new_album)
        SahlUi.showBottomSheetPicker(
            c = this,
            title = getString(if (moveAfterCopy) R.string.action_move_to else R.string.action_copy_to),
            items = choices
        ) { idx ->
            if (idx == choices.lastIndex) {
                val input = EditText(this).apply {
                    hint = getString(R.string.new_album_hint)
                    setTextColor(SahlUi.text(this@ViewerActivity))
                    setHintTextColor(SahlUi.sub(this@ViewerActivity))
                    SahlUi.applyFont(this)
                }
                SahlUi.sahlAlertDialog(
                    c = this,
                    title = getString(R.string.new_album),
                    customView = input,
                    positiveLabel = getString(android.R.string.ok),
                    onPositive = {
                        val name = input.text.toString().trim()
                        if (name.isNotEmpty()) executeTransfer(item, name, moveAfterCopy)
                    },
                    negativeLabel = getString(android.R.string.cancel)
                )
            } else {
                executeTransfer(item, choices[idx], moveAfterCopy)
            }
        }
    }

    private fun executeTransfer(item: MediaItem, targetAlbum: String, moveAfterCopy: Boolean) {
        Thread {
            val dest = MediaRepo.copyToAlbum(this, item, targetAlbum)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (dest != null) {
                    setResult(RESULT_OK)
                    if (moveAfterCopy) {
                        Toast.makeText(this, getString(R.string.moved_to_album, targetAlbum), Toast.LENGTH_SHORT).show()
                        trashItem(item)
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
        SahlUi.showBottomSheetPicker(
            c = this,
            title = getString(R.string.more_options),
            items = opts
        ) { which ->
            when (opts[which]) {
                getString(R.string.action_move_to) -> pickAlbumAndTransfer(item, moveAfterCopy = true)
                getString(R.string.action_copy_to) -> pickAlbumAndTransfer(item, moveAfterCopy = false)
                getString(R.string.compress_title) -> showCompressDialog(item, shareAfter = false)
                getString(R.string.action_lock) -> {
                    if (viewerExecutor.isShutdown) return@showBottomSheetPicker
                    viewerExecutor.execute {
                        val vaultFile = MediaRepo.moveToVault(this, item)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (vaultFile != null) {
                                pendingVaultFile = vaultFile
                                trashItem(item)
                            }
                        }
                    }
                }
                getString(R.string.action_wallpaper) -> showWallpaperPicker(item.uri)
            }
        }
    }

    private fun showWallpaperPicker(uri: Uri) {
        val targets = listOf(
            R.string.wallpaper_home_screen to WallpaperManager.FLAG_SYSTEM,
            R.string.wallpaper_lock_screen to WallpaperManager.FLAG_LOCK,
            R.string.wallpaper_home_and_lock_screens to (WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
        )
        SahlUi.showBottomSheetPicker(
            c = this,
            title = getString(R.string.wallpaper_choose_target),
            items = targets.map { (label, _) -> getString(label) } + getString(R.string.wallpaper_system_picker)
        ) { index ->
            if (index == targets.size) {
                launchSystemWallpaperPicker(uri)
            } else {
                setWallpaper(uri, targets[index].second)
            }
        }
    }

    private fun launchSystemWallpaperPicker(uri: Uri) {
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            val attachIntent = Intent(Intent.ACTION_ATTACH_DATA)
                .setDataAndType(uri, "image/*")
                .putExtra("mimeType", "image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                startActivity(Intent.createChooser(attachIntent, getString(R.string.wallpaper_system_picker)))
                return
            } catch (_: ActivityNotFoundException) {
                // Show the existing failure message below.
            } catch (_: SecurityException) {
                // The source URI may not allow forwarding its read grant.
            }
        }
        Toast.makeText(this, R.string.wallpaper_set_failed, Toast.LENGTH_SHORT).show()
    }

    private fun setWallpaper(uri: Uri, flags: Int) {
        lifecycleScope.launch {
            val context = applicationContext
            val success = withContext(Dispatchers.IO) {
                val bitmap = MediaRepo.decodeSampledBitmap(context, uri, 8_000_000L)
                    ?: return@withContext false
                try {
                    val manager = WallpaperManager.getInstance(context)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        manager.setBitmap(bitmap, null, true, flags) != 0
                    } else {
                        manager.setBitmap(bitmap)
                        true
                    }
                } catch (_: Exception) {
                    false
                } finally {
                    bitmap.recycle()
                }
            }
            val message = if (success) R.string.wallpaper_set else R.string.wallpaper_set_failed
            Toast.makeText(this@ViewerActivity, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showTrimDialog(item: MediaItem, durationMs: Long) {
        val totalMs = durationMs.coerceAtLeast(2000L)
        val dp = resources.displayMetrics.density
        var startMs = 0L
        var endMs = totalMs
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        }
        val infoLabel = TextView(this).apply {
            text = "${MediaRepo.formatDuration(startMs)} – ${MediaRepo.formatDuration(endMs)}"
            textSize = 15f
            SahlUi.applyFont(this, bold = true)
            setTextColor(SahlUi.gold(this@ViewerActivity))
            setPadding(0, 0, 0, (10 * dp).toInt())
        }
        val goldTint = ColorStateList.valueOf(SahlUi.gold(this))
        val sbStart = SeekBar(this).apply {
            max = (totalMs / 1000L).toInt().coerceAtLeast(1)
            progress = 0
            thumbTintList = goldTint
            progressTintList = goldTint
        }
        val sbEnd = SeekBar(this).apply {
            max = sbStart.max
            progress = sbStart.max
            thumbTintList = goldTint
            progressTintList = goldTint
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
        box.addView(TextView(this).apply {
            text = getString(R.string.video_trim_start)
            textSize = 13f
            SahlUi.applyFont(this)
            setTextColor(SahlUi.sub(this@ViewerActivity))
        })
        box.addView(sbStart)
        box.addView(TextView(this).apply {
            text = getString(R.string.video_trim_end)
            textSize = 13f
            SahlUi.applyFont(this)
            setTextColor(SahlUi.sub(this@ViewerActivity))
            setPadding(0, (8 * dp).toInt(), 0, 0)
        })
        box.addView(sbEnd)

        SahlUi.sahlAlertDialog(
            c = this,
            title = getString(R.string.video_trim_title),
            customView = box,
            positiveLabel = getString(R.string.editor_apply),
            onPositive = {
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
            },
            negativeLabel = getString(android.R.string.cancel)
        )
    }

    inner class ViewerAdapter : RecyclerView.Adapter<ViewerAdapter.VH>() {
        inner class VH(val container: FrameLayout) : RecyclerView.ViewHolder(container) {
            var hasFullBitmap: Boolean = false
            var boundKey: String? = null
            var videoView: VideoView? = null
            var zoomView: ZoomImageView? = null
            var handler: Handler? = null

            fun cleanup() {
                handler?.removeCallbacksAndMessages(null)
                handler = null
                val currentVv = videoView
                currentVv?.let { vv ->
                    try { if (vv.isPlaying) vv.pause() } catch (_: Exception) { }
                    try { vv.stopPlayback() } catch (_: Exception) { }
                }
                videoView = null
                val currentZv = zoomView
                currentZv?.animate()?.cancel()
                currentZv?.setImageDrawable(null)
                zoomView = null
                hasFullBitmap = false
                boundKey?.let { key ->
                    if (currentVv == null || activeVideoViews[key] === currentVv) {
                        activeVideoViews.remove(key)
                        activePlayButtons.remove(key)
                        activeVideoOverlays.remove(key)
                    }
                    if (currentZv == null || activeZoomViews[key] === currentZv) {
                        activeZoomViews.remove(key)
                    }
                    boundKey = null
                }
                container.removeAllViews()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val box = FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(-1, -1)
                setBackgroundColor(Color.TRANSPARENT)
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
            holder.boundKey?.let { key ->
                activePlayButtons[key]?.setImageResource(R.drawable.ic_sahl_play)
            }
            super.onViewDetachedFromWindow(holder)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.cleanup()
            val item = items[position]
            val itemKey = item.uriString
            holder.boundKey = itemKey
            holder.container.tag = itemKey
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
                activeVideoViews[itemKey] = vv
                holder.container.addView(vv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

                val videoThumb = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(Color.TRANSPARENT)
                    val cachedThumb = MediaRepo.getCachedThumbnail(item.id)
                    if (cachedThumb != null) {
                        setImageBitmap(cachedThumb)
                    } else {
                        visibility = View.GONE
                    }
                }
                holder.container.addView(videoThumb, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

                val seekToast = TextView(ctx).apply {
                    visibility = View.GONE
                    textSize = 15.5f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        setColor(Color.argb(215, 11, 93, 75))
                        cornerRadius = 18 * dp
                        setStroke((1 * dp).toInt().coerceAtLeast(1), FAVORITE_GOLD)
                    }
                    setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
                }
                holder.container.addView(seekToast, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

                val overlay = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.argb(195, 10, 16, 14))
                    setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
                    isClickable = true
                    isFocusable = true
                    alpha = if (chromeVisible) 1f else 0f
                    visibility = if (chromeVisible) View.VISIBLE else View.GONE
                }
                val seekRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val tvCur = TextView(ctx).apply {
                    text = "0:00"
                    textSize = 11.5f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(Color.WHITE)
                }
                val tvTotal = TextView(ctx).apply {
                    text = MediaRepo.formatDuration(videoDurMs)
                    textSize = 11.5f
                    SahlUi.applyFont(this, bold = false)
                    setTextColor(Color.LTGRAY)
                }
                val goldTint = ColorStateList.valueOf(FAVORITE_GOLD)
                val sb = SeekBar(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    thumbTintList = goldTint
                    progressTintList = goldTint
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

                val ctrlRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(0, (8 * dp).toInt(), 0, 0)
                }
                val pillH = (36 * dp).toInt()
                val iconSz = (18 * dp).toInt()
                fun vIconBtn(iconRes: Int, accent: Boolean = false, onClick: (ImageView) -> Unit): Pair<FrameLayout, ImageView> {
                    val iv = ImageView(ctx).apply {
                        setImageResource(iconRes)
                        setColorFilter(if (accent) FAVORITE_GOLD else Color.WHITE)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER)
                    }
                    val box = FrameLayout(ctx).apply {
                        background = SahlUi.ripplePill(
                            ctx,
                            fillColor = if (accent) 0xFF0B5D4B.toInt() else 0x2EFFFFFF,
                            strokeColor = if (accent) FAVORITE_GOLD else 0x40FFFFFF,
                            radiusDp = 18f,
                            rippleColor = BAR_RIPPLE_COLOR
                        )
                        layoutParams = LinearLayout.LayoutParams(pillH, pillH).apply {
                            val m = (4 * dp).toInt()
                            marginStart = m
                            marginEnd = m
                        }
                        isClickable = true
                        isFocusable = true
                        addView(iv)
                        setOnClickListener { onClick(iv) }
                    }
                    return box to iv
                }
                fun vTextPill(lbl: String, iconRes: Int? = null, onClick: (TextView) -> Unit): LinearLayout {
                    val tv = TextView(ctx).apply {
                        text = lbl
                        textSize = 12.5f
                        SahlUi.applyFont(this, bold = true)
                        setTextColor(Color.WHITE)
                        gravity = Gravity.CENTER
                        maxLines = 1
                    }
                    return LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        background = SahlUi.ripplePill(
                            ctx,
                            fillColor = 0x2EFFFFFF,
                            strokeColor = 0x40FFFFFF,
                            radiusDp = 18f,
                            rippleColor = BAR_RIPPLE_COLOR
                        )
                        setPadding((11 * dp).toInt(), 0, (12 * dp).toInt(), 0)
                        layoutParams = LinearLayout.LayoutParams(-2, pillH).apply {
                            val m = (4 * dp).toInt()
                            marginStart = m
                            marginEnd = m
                        }
                        if (iconRes != null) {
                            addView(ImageView(ctx).apply {
                                setImageResource(iconRes)
                                setColorFilter(Color.WHITE)
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                layoutParams = LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt()).apply {
                                    marginEnd = (6 * dp).toInt()
                                }
                            })
                        }
                        addView(tv)
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { onClick(tv) }
                    }
                }
                val (btnPlay, btnPlayIcon) = vIconBtn(R.drawable.ic_sahl_play, accent = true) { iv ->
                    if (vv.isPlaying) {
                        vv.pause()
                        iv.setImageResource(R.drawable.ic_sahl_play)
                    } else {
                        pauseAllVideos(exceptKey = itemKey)
                        vv.start()
                        videoThumb.visibility = View.GONE
                        iv.setImageResource(R.drawable.ic_sahl_pause)
                        handler.removeCallbacks(tick)
                        handler.post(tick)
                    }
                }
                activePlayButtons[itemKey] = btnPlayIcon
                val (btnMute, _) = vIconBtn(R.drawable.ic_sahl_volume_on) { iv ->
                    isMuted = !isMuted
                    val vol = if (isMuted) 0f else 1f
                    mediaPlayer?.setVolume(vol, vol)
                    iv.setImageResource(if (isMuted) R.drawable.ic_sahl_volume_off else R.drawable.ic_sahl_volume_on)
                    iv.setColorFilter(if (isMuted) FAVORITE_GOLD else Color.WHITE)
                }
                val btnSpeed = vTextPill("1×") { tv ->
                    speedIdx = (speedIdx + 1) % speeds.size
                    val sp = speeds[speedIdx]
                    tv.text = "${if (sp == 1f) "1" else sp}×"
                    try {
                        mediaPlayer?.let { mp ->
                            mp.playbackParams = mp.playbackParams.setSpeed(sp)
                        }
                    } catch (_: Exception) { }
                }
                val btnFrame = vTextPill(getString(R.string.video_save_frame), R.drawable.ic_sahl_frame) {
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
                val btnTrim = vTextPill(getString(R.string.video_trim), R.drawable.ic_sahl_trim) {
                    vv.pause()
                    btnPlayIcon.setImageResource(R.drawable.ic_sahl_play)
                    showTrimDialog(item, videoDurMs)
                }
                ctrlRow.addView(btnPlay)
                ctrlRow.addView(btnMute)
                ctrlRow.addView(btnSpeed)
                ctrlRow.addView(btnFrame)
                ctrlRow.addView(btnTrim)
                val ctrlScroll = android.widget.HorizontalScrollView(ctx).apply {
                    isHorizontalScrollBarEnabled = false
                    isFillViewport = true
                    addView(ctrlRow, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL))
                }
                overlay.addView(ctrlScroll, LinearLayout.LayoutParams(-1, -2))

                activeVideoOverlays[itemKey] = overlay
                holder.container.addView(overlay, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                    bottomMargin = bottomBarHeightPx.takeIf { it > 0 } ?: (108 * dp).toInt()
                })

                vv.setOnPreparedListener { mp ->
                    mediaPlayer = mp
                    mp.isLooping = true
                    mp.setOnInfoListener { _, what, _ ->
                        if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                            videoThumb.visibility = View.GONE
                        }
                        false
                    }
                    videoDurMs = mp.duration.toLong().coerceAtLeast(1000L)
                    sb.max = videoDurMs.toInt()
                    tvTotal.text = MediaRepo.formatDuration(videoDurMs)
                    try {
                        vv.seekTo(1)
                    } catch (_: Exception) { }
                    if (item.id == activeItemId && isResumed) {
                        pauseAllVideos(exceptKey = itemKey)
                        vv.start()
                        videoThumb.visibility = View.GONE
                        btnPlayIcon.setImageResource(R.drawable.ic_sahl_pause)
                        handler.removeCallbacks(tick)
                        handler.post(tick)
                    } else {
                        btnPlayIcon.setImageResource(R.drawable.ic_sahl_play)
                    }
                }

                val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        toggleChrome()
                        return true
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        val forward = e.x > holder.container.width / 2f
                        val delta = if (forward) 10_000 else -10_000
                        val target = (vv.currentPosition + delta).coerceIn(0, videoDurMs.toInt())
                        vv.seekTo(target)
                        seekToast.animate().cancel()
                        seekToast.text = if (forward) "+10s" else "-10s"
                        seekToast.alpha = 1f
                        seekToast.visibility = View.VISIBLE
                        seekToast.animate()
                            .alpha(0f)
                            .setStartDelay(450L)
                            .setDuration(250L)
                            .withEndAction { seekToast.visibility = View.GONE }
                            .start()
                        return true
                    }
                })
                holder.container.setOnTouchListener { _, ev ->
                    gd.onTouchEvent(ev)
                    true
                }
            } else {
                val zv = ZoomImageView(holder.container.context).apply {
                    alpha = 1f
                    onSingleTap = { toggleChrome() }
                }
                holder.zoomView = zv
                activeZoomViews[itemKey] = zv
                holder.container.addView(zv, FrameLayout.LayoutParams(-1, -1))

                val cachedFull = MediaRepo.getCachedViewerBitmap(itemKey)
                if (cachedFull != null) {
                    holder.hasFullBitmap = true
                    zv.setImageBitmap(cachedFull)
                } else {
                    val cachedThumb = MediaRepo.getCachedThumbnail(item.id)
                    if (cachedThumb != null) {
                        zv.setImageBitmap(cachedThumb)
                    } else {
                        zv.setBackgroundColor(SahlUi.thumbPlaceholder(holder.container.context))
                        MediaRepo.loadThumbnailAsync(this@ViewerActivity, item) { _, thumb ->
                            if (thumb == null) return@loadThumbnailAsync
                            runOnUiThread {
                                if (holder.container.tag == itemKey && !holder.hasFullBitmap && !isFinishing && !isDestroyed) {
                                    zv.setBackgroundColor(Color.TRANSPARENT)
                                    zv.setImageBitmap(thumb)
                                }
                            }
                        }
                    }

                    loadViewerBitmapAsync(item) { bmp ->
                        if (holder.container.tag == itemKey && !isFinishing && !isDestroyed) {
                            if (bmp != null) {
                                holder.hasFullBitmap = true
                                zv.setBackgroundColor(Color.TRANSPARENT)
                                zv.setImageBitmap(bmp)
                            } else if (zv.drawable == null) {
                                MediaRepo.getCachedThumbnail(item.id)?.let { thumb ->
                                    zv.setBackgroundColor(Color.TRANSPARENT)
                                    zv.setImageBitmap(thumb)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
