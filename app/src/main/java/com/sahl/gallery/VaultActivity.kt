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
    private lateinit var emptyText: TextView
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
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val bg = if (dark) Color.parseColor("#111315") else Color.parseColor("#F5F6F5")
        val textPrimary = if (dark) Color.WHITE else Color.parseColor("#14171A")
        val dp = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        SahlCore.applySafeInsets(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
        }
        header.addView(TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(textPrimary)
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = getString(R.string.vault_title)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
        })
        root.addView(header)

        emptyText = TextView(this).apply {
            text = getString(R.string.vault_empty)
            textSize = 15f
            setTextColor(Color.GRAY)
            gravity = Gravity.CENTER
            setPadding((24 * dp).toInt(), (48 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt())
            visibility = View.GONE
        }
        root.addView(emptyText)

        recycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@VaultActivity, 3)
            visibility = View.GONE
        }
        root.addView(recycler, LinearLayout.LayoutParams(-1, 0, 1f))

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
        if (::emptyText.isInitialized) {
            emptyText.visibility = View.GONE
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
                "Set a device screen lock (PIN, pattern, password, or biometrics) to use Private Vault",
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
                val msg = errString?.toString()?.takeIf { it.isNotBlank() } ?: "Authentication required to open Private Vault"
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
            emptyText.visibility = View.VISIBLE
            recycler.visibility = View.GONE
            recycler.adapter = null
        } else {
            emptyText.visibility = View.GONE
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
                    Toast.makeText(this@VaultActivity, "Restore failed. File kept safely in Vault.", Toast.LENGTH_SHORT).show()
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
        val statusBadge = TextView(this).apply {
            text = "▶"
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(0x88000000.toInt())
                cornerRadius = 24 * dp
            }
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        }
        container.addView(vv, FrameLayout.LayoutParams(-1, (360 * dp).toInt(), Gravity.CENTER))
        container.addView(statusBadge, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        vv.setOnPreparedListener { mp ->
            mp.isLooping = true
            vv.start()
            statusBadge.visibility = View.GONE
        }
        vv.setOnErrorListener { _, _, _ ->
            Toast.makeText(this@VaultActivity, "Cannot play this video", Toast.LENGTH_SHORT).show()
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
            val videoBadge: TextView
        ) : RecyclerView.ViewHolder(container) {
            var loadFuture: Future<*>? = null
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val size = resources.displayMetrics.widthPixels / 3
            val dp = resources.displayMetrics.density
            val box = FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(size, size)
                setPadding(2, 2, 2, 2)
            }
            val iv = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.DKGRAY)
            }
            val badge = TextView(parent.context).apply {
                text = "▶"
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    setColor(0xAA000000.toInt())
                    cornerRadius = 6 * dp
                }
                setPadding((6 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
                visibility = View.GONE
            }
            box.addView(iv, FrameLayout.LayoutParams(-1, -1))
            box.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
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
