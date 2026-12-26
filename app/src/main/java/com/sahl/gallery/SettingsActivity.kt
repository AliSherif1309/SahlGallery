package com.sahl.gallery

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class SettingsActivity : Activity() {
    companion object {
        private const val REQ_EXPORT_BACKUP = 4101
        private const val REQ_IMPORT_BACKUP = 4102
        private const val REQ_MEDIA_PERMS = 4103
        private const val REQ_NOTIF_PERMS = 4104
        private const val MAX_BACKUP_BYTES = 1024 * 1024
    }

    private lateinit var updates: AppUpdates
    private var healthSheet: SetupHealthSheet? = null
    private var lastPermRequestAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlUi.applyEdgeToEdge(this)
        updates = AppUpdates(this)

        val sp = getSharedPreferences(GalleryBackup.PREFS_NAME, MODE_PRIVATE)
        val bg = SahlUi.bg(this)
        val textPrimary = SahlUi.text(this)
        val textSecondary = SahlUi.sub(this)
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
            text = getString(R.string.settings_title)
            textSize = 20f
            SahlUi.applyFont(this, bold = true)
            setTextColor(textPrimary)
        })
        root.addView(header)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt())
        }

        fun leadingBadge(iconRes: Int, tint: Int = accent): ImageView = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(tint)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(SahlUi.tonal(this@SettingsActivity))
            }
            val p = (8 * dp).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()).apply {
                marginEnd = (12 * dp).toInt()
            }
        }

        fun actionRow(iconRes: Int, title: String, subtitle: String, accentSub: Boolean = false, onClick: () -> Unit): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = SahlUi.ripplePill(this@SettingsActivity, android.graphics.Color.TRANSPARENT, radiusDp = 12f)
                setPadding((8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                addView(leadingBadge(iconRes))
                val textCol = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                textCol.addView(TextView(this@SettingsActivity).apply {
                    text = title
                    textSize = 15.5f
                    SahlUi.applyFont(this)
                    setTextColor(textPrimary)
                })
                textCol.addView(TextView(this@SettingsActivity).apply {
                    text = subtitle
                    textSize = 13f
                    SahlUi.applyFont(this, bold = accentSub)
                    setTextColor(if (accentSub) accent else textSecondary)
                    setPadding(0, (2 * dp).toInt(), 0, 0)
                })
                addView(textCol)
            }
        }

        // Display Card
        content.addView(SahlUi.sectionHeader(this, getString(R.string.settings_section_display)))
        val displayCard = SahlUi.borderedCard(this)

        val colRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SahlUi.ripplePill(this@SettingsActivity, android.graphics.Color.TRANSPARENT, radiusDp = 12f)
            setPadding((8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt())
            isClickable = true
            isFocusable = true
        }
        val colTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val colTitle = TextView(this).apply {
            text = getString(R.string.setting_columns)
            textSize = 15.5f
            SahlUi.applyFont(this)
            setTextColor(textPrimary)
        }
        val colVal = TextView(this).apply {
            text = sp.getInt("grid_cols", 3).toString()
            textSize = 13f
            SahlUi.applyFont(this, bold = true)
            setTextColor(accent)
            setPadding(0, (2 * dp).toInt(), 0, 0)
        }
        colTextCol.addView(colTitle)
        colTextCol.addView(colVal)
        colRow.addView(leadingBadge(R.drawable.ic_sahl_frame))
        colRow.addView(colTextCol)
        colRow.setOnClickListener {
            val opts = listOf("2", "3", "4", "5")
            val cur = (sp.getInt("grid_cols", 3) - 2).coerceIn(0, opts.lastIndex)
            SahlUi.showBottomSheetPicker(this, getString(R.string.setting_columns), opts, cur) { which ->
                val cols = which + 2
                sp.edit().putInt("grid_cols", cols).apply()
                colVal.text = cols.toString()
            }
        }
        displayCard.addView(colRow)
        displayCard.addView(SahlUi.divider(this))

        val hiddenRow = SahlUi.toggleRow(
            c = this,
            title = getString(R.string.setting_show_hidden),
            initialChecked = sp.getBoolean("show_hidden", false)
        ) { checked ->
            sp.edit().putBoolean("show_hidden", checked).apply()
        }
        displayCard.addView(hiddenRow)
        content.addView(displayCard)

        // Privacy Card
        content.addView(SahlUi.sectionHeader(this, getString(R.string.settings_section_privacy)))
        val privacyCard = SahlUi.borderedCard(this)
        privacyCard.addView(actionRow(
            iconRes = R.drawable.ic_sahl_vault,
            title = getString(R.string.vault_title),
            subtitle = getString(R.string.vault_unlock),
            accentSub = true
        ) {
            startActivity(Intent(this@SettingsActivity, VaultActivity::class.java))
        })
        content.addView(privacyCard)

        // Setup & Backup Card
        content.addView(SahlUi.sectionHeader(this, Updater.tr(this, "Setup & Backup", "الإعداد والنسخ الاحتياطي")))
        val toolsCard = SahlUi.borderedCard(this)
        toolsCard.addView(actionRow(
            iconRes = R.drawable.ic_sahl_settings,
            title = Updater.tr(this, "Setup & Permissions", "الإعداد والأذونات"),
            subtitle = Updater.tr(
                this,
                "Check gallery access, notifications, vault lock, and Sahl Camera",
                "تحقق من صلاحيات المعرض والإشعارات وقفل الخزنة وكاميرا سهل"
            ),
            accentSub = true
        ) {
            openSetupHealthSheet()
        })
        toolsCard.addView(SahlUi.divider(this))
        toolsCard.addView(actionRow(
            iconRes = R.drawable.ic_sahl_send,
            title = Updater.tr(this, "Export Settings (JSON)", "تصدير الإعدادات (JSON)"),
            subtitle = Updater.tr(
                this,
                "Save gallery layout, sort, pinned and hidden album preferences",
                "حفظ تفضيلات الشبكة والفرز والألبومات المثبتة والمخفية"
            )
        ) {
            launchExportBackup()
        })
        toolsCard.addView(SahlUi.divider(this))
        toolsCard.addView(actionRow(
            iconRes = R.drawable.ic_sahl_download,
            title = Updater.tr(this, "Import Settings (JSON)", "استيراد الإعدادات (JSON)"),
            subtitle = Updater.tr(
                this,
                "Restore gallery preferences from a JSON backup file",
                "استعادة إعدادات المعرض من ملف نسخ احتياطي JSON"
            )
        ) {
            launchImportBackup()
        })
        content.addView(toolsCard)

        // Updates Card
        content.addView(SahlUi.sectionHeader(this, getString(R.string.update_section)))
        val updatesCard = SahlUi.borderedCard(this)
        updatesCard.addView(TextView(this).apply {
            text = getString(R.string.update_version, BuildConfig.VERSION_NAME)
            textSize = 13f
            SahlUi.applyFont(this)
            setTextColor(textSecondary)
            setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
        })
        val updateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SahlUi.ripplePill(this@SettingsActivity, android.graphics.Color.TRANSPARENT, radiusDp = 12f)
            setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener { updates.check(true) }
        }
        val updateTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        updateTextCol.addView(TextView(this).apply {
            text = getString(R.string.update_check)
            textSize = 15.5f
            SahlUi.applyFont(this)
            setTextColor(textPrimary)
        })
        val updateStatus = TextView(this).apply {
            text = getString(R.string.update_check_prompt)
            textSize = 13f
            SahlUi.applyFont(this)
            setTextColor(textSecondary)
            setPadding(0, (2 * dp).toInt(), 0, 0)
        }
        updateTextCol.addView(updateStatus)
        updateRow.addView(leadingBadge(R.drawable.ic_sahl_refresh))
        updateRow.addView(updateTextCol)
        updates.onStatus = { updateStatus.text = it }
        updatesCard.addView(updateRow)
        updatesCard.addView(SahlUi.divider(this))
        updatesCard.addView(
            SahlUi.toggleRow(
                c = this,
                title = getString(R.string.update_auto),
                initialChecked = Updater.automatic(this)
            ) { checked ->
                Updater.setAutomatic(this, checked)
            }
        )
        content.addView(updatesCard)

        // Sahl Union Card
        content.addView(SahlUi.sectionHeader(this, getString(R.string.settings_sahl_union)))
        val cardUnion = SahlUi.borderedCard(this)
        cardUnion.addView(SahlUnionApps.strip(this, textSecondary))
        content.addView(cardUnion)

        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        updates.onResume()
        val sheet = healthSheet
        if (sheet != null && sheet.dialog.isShowing) {
            sheet.refresh()
        }
    }

    override fun onPause() {
        updates.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        healthSheet?.dialog?.dismiss()
        healthSheet = null
        super.onDestroy()
    }

    private fun openSetupHealthSheet() {
        healthSheet?.dialog?.dismiss()
        val sheet = GalleryToolsHub.showSetupHealthSheet(
            activity = this,
            onRequestMediaPermission = {
                lastPermRequestAt = System.currentTimeMillis()
                requestPermissions(GalleryToolsHub.mediaPermissionsToRequest(), REQ_MEDIA_PERMS)
            },
            onRequestNotificationPermission = {
                if (Build.VERSION.SDK_INT >= 33) {
                    lastPermRequestAt = System.currentTimeMillis()
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF_PERMS)
                } else {
                    GalleryToolsHub.openNotificationSettings(this)
                }
            }
        )
        sheet.dialog.setOnDismissListener {
            if (healthSheet === sheet) healthSheet = null
        }
        healthSheet = sheet
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val elapsed = System.currentTimeMillis() - lastPermRequestAt
        when (requestCode) {
            REQ_MEDIA_PERMS -> {
                if (GalleryToolsHub.checkMediaAccessState(this) != MediaAccessState.FULL) {
                    val suppressed = elapsed < 400L ||
                        permissions.none { shouldShowRequestPermissionRationale(it) }
                    if (suppressed) {
                        GalleryToolsHub.openAppDetailsSettings(this)
                    }
                }
                val sheet = healthSheet
                if (sheet != null && sheet.dialog.isShowing) sheet.refresh()
            }
            REQ_NOTIF_PERMS -> {
                if (!GalleryToolsHub.areUpdateNotificationsReady(this)) {
                    val suppressed = elapsed < 400L ||
                        (Build.VERSION.SDK_INT >= 33 && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
                    if (suppressed) {
                        GalleryToolsHub.openNotificationSettings(this)
                    }
                }
                val sheet = healthSheet
                if (sheet != null && sheet.dialog.isShowing) sheet.refresh()
            }
        }
    }

    private fun launchExportBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, GalleryBackup.DEFAULT_BACKUP_FILENAME)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_EXPORT_BACKUP)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                Updater.tr(this, "No document picker available", "لا يوجد منتقي ملفات متاح"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun launchImportBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "*/*"))
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_IMPORT_BACKUP)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                Updater.tr(this, "No document picker available", "لا يوجد منتقي ملفات متاح"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_EXPORT_BACKUP -> exportBackupToUri(uri)
            REQ_IMPORT_BACKUP -> importBackupFromUri(uri)
        }
    }

    private fun exportBackupToUri(uri: Uri) {
        Thread {
            val ok = try {
                val json = GalleryBackup.exportPrefs(applicationContext)
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                } != null
            } catch (_: Exception) {
                false
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val msg = if (ok) {
                    Updater.tr(this, "Settings exported", "تم تصدير الإعدادات")
                } else {
                    Updater.tr(this, "Failed to export settings", "فشل تصدير الإعدادات")
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun importBackupFromUri(uri: Uri) {
        Thread {
            val raw = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_BACKUP_BYTES) {
                            return@use null
                        }
                        baos.write(buf, 0, n)
                    }
                    baos.toString(StandardCharsets.UTF_8.name())
                }
            } catch (_: Exception) {
                null
            }

            if (raw == null) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(
                        this,
                        Updater.tr(this, "Could not read backup file", "تعذر قراءة ملف النسخ الاحتياطي"),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                return@Thread
            }

            val parsed = GalleryBackup.parseBackupJson(raw)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (parsed) {
                    is GalleryBackup.RestoreResult.Error -> {
                        Toast.makeText(
                            this,
                            Updater.tr(
                                this,
                                "Invalid backup: ${parsed.reason}",
                                "نسخة احتياطية غير صالحة: ${parsed.reason}"
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    is GalleryBackup.RestoreResult.Success -> {
                        val count = parsed.entries.size
                        SahlUi.sahlAlertDialog(
                            c = this,
                            title = Updater.tr(this, "Import Settings", "استيراد الإعدادات"),
                            message = Updater.tr(
                                this,
                                "Restore $count gallery settings from this backup file?",
                                "هل تريد استعادة $count من إعدادات المعرض من هذا الملف؟"
                            ),
                            positiveLabel = Updater.tr(this, "Restore", "استعادة"),
                            onPositive = {
                                val sp = getSharedPreferences(GalleryBackup.PREFS_NAME, MODE_PRIVATE)
                                val restoredCount = GalleryBackup.applyRestoredEntries(sp, parsed.entries)
                                Toast.makeText(
                                    this,
                                    Updater.tr(
                                        this,
                                        "Restored $restoredCount settings",
                                        "تمت استعادة $restoredCount إعدادات"
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                                recreate()
                            },
                            negativeLabel = getString(android.R.string.cancel)
                        )
                    }
                }
            }
        }.start()
    }
}
