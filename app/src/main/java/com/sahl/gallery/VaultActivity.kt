package com.sahl.gallery

import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

class VaultActivity : Activity() {
    private lateinit var recycler: RecyclerView
    private lateinit var emptyText: TextView
    private var unlocked = false
    private val files = mutableListOf<File>()
    private val vaultExecutor = Executors.newFixedThreadPool(2)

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

    override fun onDestroy() {
        vaultExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun authenticate() {
        val bm = getSystemService(BiometricManager::class.java)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (bm.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            unlocked = true
            loadVault()
            return
        }
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(getString(R.string.vault_title))
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                unlocked = true
                loadVault()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                finish()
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
        } else {
            emptyText.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            recycler.adapter = VaultAdapter()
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

    inner class VaultAdapter : RecyclerView.Adapter<VaultAdapter.VH>() {
        inner class VH(val img: ImageView) : RecyclerView.ViewHolder(img)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val size = resources.displayMetrics.widthPixels / 3
            val iv = ImageView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(size, size)
                scaleType = ImageView.ScaleType.CENTER_CROP
                setPadding(2, 2, 2, 2)
                setBackgroundColor(Color.DKGRAY)
            }
            return VH(iv)
        }

        override fun getItemCount(): Int = files.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val f = files[position]
            val path = f.absolutePath
            holder.img.tag = path
            holder.img.setImageBitmap(null)
            if (!vaultExecutor.isShutdown) {
                vaultExecutor.execute {
                    val thumb = decodeSampledFile(path, 320)
                    holder.img.post {
                        if (holder.img.tag == path) {
                            holder.img.setImageBitmap(thumb)
                        } else {
                            thumb?.recycle()
                        }
                    }
                }
            }
            holder.img.setOnClickListener {
                if (vaultExecutor.isShutdown) return@setOnClickListener
                vaultExecutor.execute {
                    val bmp = decodeSampledFile(path, 1920)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) {
                            bmp?.recycle()
                            return@runOnUiThread
                        }
                        val preview = ImageView(this@VaultActivity).apply {
                            setImageBitmap(bmp)
                            adjustViewBounds = true
                        }
                        AlertDialog.Builder(this@VaultActivity)
                            .setView(preview)
                            .setPositiveButton(R.string.trash_restore) { _, _ ->
                                if (!vaultExecutor.isShutdown) {
                                    vaultExecutor.execute {
                                        MediaRepo.restoreFromVault(this@VaultActivity, f)
                                        runOnUiThread {
                                            Toast.makeText(this@VaultActivity, R.string.vault_restored, Toast.LENGTH_SHORT).show()
                                            loadVault()
                                        }
                                    }
                                }
                            }
                            .setNegativeButton(R.string.vault_delete) { _, _ ->
                                f.delete()
                                loadVault()
                            }
                            .setNeutralButton(android.R.string.cancel, null)
                            .setOnDismissListener {
                                preview.setImageDrawable(null)
                                bmp?.recycle()
                            }
                            .show()
                    }
                }
            }
        }
    }
}
