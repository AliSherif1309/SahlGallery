package com.sahl.gallery

import android.app.Activity
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Bundle
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future

class VaultActivity : Activity() {
    private lateinit var recycler: RecyclerView
    private lateinit var emptyContainer: LinearLayout
    private lateinit var subtitleText: TextView
    private var unlocked = false
    private var authInProgress = false
    private var activeDialog: Dialog? = null
    private val files = mutableListOf<File>()
    private val vaultExecutor = Executors.newFixedThreadPool(2)
    private val thumbCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 16).toInt().coerceIn(4096, 32768)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlUi.applyEdgeToEdge(this)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        val bg = SahlUi.bg(this)
        val textPrimary = SahlUi.text(this)
        val textSecondary = SahlUi.sub(this)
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
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.vault_title)
            textSize = 20f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
        })
        subtitleText = TextView(this).apply {
            textSize = 12f
            SahlUi.applyFont(this)
            setTextColor(textSecondary)
            visibility = View.GONE
        }
        titleCol.addView(subtitleText)
        header.addView(titleCol)
        root.addView(header)

        emptyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding((32 * dp).toInt(), (48 * dp).toInt(), (32 * dp).toInt(), (48 * dp).toInt())
        }
        emptyContainer.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_sahl_vault)
            setColorFilter(SahlUi.gold(this@VaultActivity))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(SahlUi.emeraldDark(this@VaultActivity))
                setStroke((1.5f * dp).toInt().coerceAtLeast(1), SahlUi.gold(this@VaultActivity))
            }
            val p = (18 * dp).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams((72 * dp).toInt(), (72 * dp).toInt()).apply {
                bottomMargin = (14 * dp).toInt()
            }
        })
        emptyContainer.addView(TextView(this).apply {
            text = getString(R.string.vault_title)
            textSize = 16.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
        })
        emptyContainer.addView(TextView(this).apply {
            text = getString(R.string.vault_empty)
            textSize = 13.5f
            SahlUi.applyFont(this)
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            setPadding(0, (6 * dp).toInt(), 0, 0)
        })

        recycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@VaultActivity, 3)
            visibility = View.GONE
        }
        val listWrap = FrameLayout(this)
        listWrap.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        listWrap.addView(emptyContainer, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.addView(listWrap, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
        authenticate()
    }

    override fun onStop() {
        unlocked = false
        hideVaultContent()
        super.onStop()
    }

    override fun onRestart() {
        super.onRestart()
        if (!unlocked && !authInProgress && !isFinishing && !isDestroyed) {
            authenticate()
        }
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        vaultExecutor.shutdownNow()
        thumbCache.evictAll()
        super.onDestroy()
    }

    private fun hideVaultContent() {
        activeDialog?.dismiss()
        activeDialog = null
        files.clear()
        if (::recycler.isInitialized) {
            recycler.adapter = null
            recycler.visibility = View.GONE
        }
        if (::emptyContainer.isInitialized) {
            emptyContainer.visibility = View.GONE
        }
        if (::subtitleText.isInitialized) {
            subtitleText.visibility = View.GONE
        }
    }

    private fun authenticate() {
        unlocked = false
        hideVaultContent()
        val bm = getSystemService(BiometricManager::class.java)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (bm == null || bm.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            authInProgress = false
            Toast.makeText(
                this,
                R.string.vault_lock_required,
                Toast.LENGTH_LONG
            ).show()
            finish()
            return
        }
        authInProgress = true
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(getString(R.string.vault_title))
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                authInProgress = false
                if (isFinishing || isDestroyed) return
                unlocked = true
                loadVault()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                authInProgress = false
                unlocked = false
                hideVaultContent()
                val msg = errString?.toString()?.takeIf { it.isNotBlank() } ?: getString(R.string.vault_auth_required)
                Toast.makeText(this@VaultActivity, msg, Toast.LENGTH_SHORT).show()
                finish()
            }

            override fun onAuthenticationFailed() {
                unlocked = false
            }
        })
    }

    private fun loadVault() {
        if (!unlocked) return
        files.clear()
        files.addAll(MediaRepo.listVaultFiles(this))
        if (files.isEmpty()) {
            emptyContainer.visibility = View.VISIBLE
            subtitleText.visibility = View.GONE
            recycler.visibility = View.GONE
            recycler.adapter = null
        } else {
            emptyContainer.visibility = View.GONE
            subtitleText.text = getString(R.string.items_count, files.size)
            subtitleText.visibility = View.VISIBLE
            recycler.visibility = View.VISIBLE
            recycler.adapter = VaultAdapter()
        }
    }

    private fun decodeVideoThumbnail(file: File, maxEdgePx: Int): Bitmap? {
        try {
            val bmp = ThumbnailUtils.createVideoThumbnail(file, Size(maxEdgePx, maxEdgePx), null)
            if (bmp != null) return bmp
        } catch (_: Exception) { }
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            mmr.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxEdgePx, maxEdgePx)
                ?: mmr.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: mmr.getFrameAtTime(-1L)
        } catch (_: Exception) {
            null
        } finally {
            try { mmr.release() } catch (_: Exception) { }
        }
    }

    private fun decodeSampledFile(path: String, maxEdgePx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            if (maxDim <= 0) return null
            var sample = 1
            while (maxDim / sample > maxEdgePx) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeFile(path, opts) ?: return null
            val rot = try {
                when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } catch (_: Exception) { 0f }
            if (rot == 0f) return bmp
            val m = Matrix().apply { postRotate(rot) }
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also {
                if (it !== bmp) bmp.recycle()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun restoreVaultFile(f: File) {
        if (vaultExecutor.isShutdown) return
        vaultExecutor.execute {
            val ok = MediaRepo.restoreFromVault(this@VaultActivity, f)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (ok) {
                    thumbCache.remove(f.absolutePath)
                    Toast.makeText(this@VaultActivity, R.string.vault_restored, Toast.LENGTH_SHORT).show()
                    loadVault()
                } else {
                    Toast.makeText(this@VaultActivity, R.string.vault_restore_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun openVideoPreview(f: File) {
        if (!unlocked || isFinishing || isDestroyed) return
        val dp = resources.displayMetrics.density
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(-1, (360 * dp).toInt())
        }
        val vv = VideoView(this).apply {
            setVideoPath(f.absolutePath)
        }
        val statusBadge = ImageView(this).apply {
            setImageResource(R.drawable.ic_sahl_play)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
            }
            val p = (14 * dp).toInt()
            setPadding(p, p, p, p)
        }
        container.addView(vv, FrameLayout.LayoutParams(-1, (360 * dp).toInt(), Gravity.CENTER))
        container.addView(statusBadge, FrameLayout.LayoutParams((56 * dp).toInt(), (56 * dp).toInt(), Gravity.CENTER))

        vv.setOnPreparedListener { mp ->
            mp.isLooping = true
            vv.start()
            statusBadge.visibility = View.GONE
        }
        vv.setOnErrorListener { _, _, _ ->
            Toast.makeText(this@VaultActivity, R.string.vault_video_error, Toast.LENGTH_SHORT).show()
            true
        }
        container.setOnClickListener {
            if (vv.isPlaying) {
                vv.pause()
                statusBadge.visibility = View.VISIBLE
            } else {
                vv.start()
                statusBadge.visibility = View.GONE
            }
        }

        val dlg = SahlUi.sahlAlertDialog(
            c = this,
            title = f.name,
            customView = container,
            positiveLabel = getString(R.string.trash_restore),
            onPositive = { restoreVaultFile(f) },
            neutralLabel = getString(R.string.vault_delete),
            onNeutral = {
                thumbCache.remove(f.absolutePath)
                f.delete()
                loadVault()
            },
            negativeLabel = getString(android.R.string.cancel)
        )
        dlg.setOnDismissListener {
            try { vv.stopPlayback() } catch (_: Exception) { }
            if (activeDialog === it) activeDialog = null
        }
        activeDialog = dlg
    }

    inner class VaultAdapter : RecyclerView.Adapter<VaultAdapter.VH>() {
        inner class VH(
            val container: FrameLayout,
            val img: ImageView,
            val videoBadge: ImageView
        ) : RecyclerView.ViewHolder(container) {
            var loadFuture: Future<*>? = null
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val size = resources.displayMetrics.widthPixels / 3
            val dp = resources.displayMetrics.density
            val box = FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(size, size)
                setPadding(2, 2, 2, 2)
                foreground = SahlUi.ripplePill(parent.context, Color.TRANSPARENT, radiusDp = 2f)
            }
            val iv = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(SahlUi.thumbPlaceholder(parent.context))
            }
            val badge = ImageView(parent.context).apply {
                setImageResource(R.drawable.ic_sahl_play)
                setColorFilter(Color.WHITE)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xB8000000.toInt())
                }
                val p = (5 * dp).toInt()
                setPadding(p, p, p, p)
                visibility = View.GONE
            }
            box.addView(iv, FrameLayout.LayoutParams(-1, -1))
            box.addView(badge, FrameLayout.LayoutParams((24 * dp).toInt(), (24 * dp).toInt(), Gravity.BOTTOM or Gravity.END).apply {
                val m = (6 * dp).toInt()
                setMargins(m, m, m, m)
            })
            return VH(box, iv, badge)
        }

        override fun getItemCount(): Int = files.size

        override fun onViewRecycled(holder: VH) {
            holder.loadFuture?.cancel(true)
            holder.loadFuture = null
            holder.img.tag = null
            holder.img.setImageDrawable(null)
            holder.videoBadge.visibility = View.GONE
            super.onViewRecycled(holder)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.loadFuture?.cancel(true)
            holder.loadFuture = null

            val f = files[position]
            val path = f.absolutePath
            val isVideo = MediaRepo.isVaultVideoFile(f)
            holder.img.tag = path
            holder.videoBadge.visibility = if (isVideo) View.VISIBLE else View.GONE

            val cached = thumbCache.get(path)
            if (cached != null && !cached.isRecycled) {
                holder.img.setImageBitmap(cached)
            } else {
                holder.img.setImageDrawable(null)
                if (!vaultExecutor.isShutdown) {
                    holder.loadFuture = vaultExecutor.submit {
                        if (Thread.currentThread().isInterrupted) return@submit
                        val thumb = if (isVideo) decodeVideoThumbnail(f, 320) else decodeSampledFile(path, 320)
                        if (thumb != null) {
                            thumbCache.put(path, thumb)
                        }
                        holder.img.post {
                            if (holder.img.tag == path && !isFinishing && !isDestroyed) {
                                holder.img.setImageBitmap(thumb)
                            }
                        }
                    }
                }
            }

            holder.container.setOnClickListener {
                if (!unlocked || vaultExecutor.isShutdown) return@setOnClickListener
                if (isVideo) {
                    openVideoPreview(f)
                    return@setOnClickListener
                }
                vaultExecutor.execute {
                    val bmp = decodeSampledFile(path, 1920)
                    runOnUiThread {
                        if (!unlocked || isFinishing || isDestroyed) {
                            bmp?.recycle()
                            return@runOnUiThread
                        }
                        val preview = ImageView(this@VaultActivity).apply {
                            setImageBitmap(bmp)
                            adjustViewBounds = true
                        }
                        val dlg = SahlUi.sahlAlertDialog(
                            c = this@VaultActivity,
                            title = f.name,
                            customView = preview,
                            positiveLabel = getString(R.string.trash_restore),
                            onPositive = { restoreVaultFile(f) },
                            neutralLabel = getString(R.string.vault_delete),
                            onNeutral = {
                                thumbCache.remove(f.absolutePath)
                                f.delete()
                                loadVault()
                            },
                            negativeLabel = getString(android.R.string.cancel)
                        )
                        dlg.setOnDismissListener {
                            preview.setImageDrawable(null)
                            bmp?.recycle()
                            if (activeDialog === it) activeDialog = null
                        }
                        activeDialog = dlg
                    }
                }
            }
        }
    }
}
