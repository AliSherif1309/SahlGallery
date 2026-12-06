package com.sahl.gallery

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlCore.catchCrashes(this)
        SahlUi.applyEdgeToEdge(this)

        val sp = getSharedPreferences("sahl_gallery_prefs", MODE_PRIVATE)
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

        // Display Card
        content.addView(SahlUi.sectionHeader(this, getString(R.string.settings_section_display)))
        val displayCard = SahlUi.borderedCard(this)

        val colRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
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
        colRow.addView(colTitle)
        colRow.addView(colVal)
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
        val vaultRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
            setOnClickListener { startActivity(Intent(this@SettingsActivity, VaultActivity::class.java)) }
        }
        vaultRow.addView(TextView(this).apply {
            text = getString(R.string.vault_title)
            textSize = 15.5f
            SahlUi.applyFont(this)
            setTextColor(textPrimary)
        })
        vaultRow.addView(TextView(this).apply {
            text = getString(R.string.vault_unlock)
            textSize = 13f
            SahlUi.applyFont(this, bold = true)
            setTextColor(accent)
            setPadding(0, (2 * dp).toInt(), 0, 0)
        })
        privacyCard.addView(vaultRow)
        content.addView(privacyCard)

        // Updates Card
        content.addView(SahlUi.sectionHeader(this, getString(R.string.settings_section_updates)))
        val updatesCard = SahlUi.borderedCard(this)
        val updateRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
        }
        updateRow.addView(TextView(this).apply {
            text = Updater.checkText(this@SettingsActivity)
            textSize = 15.5f
            SahlUi.applyFont(this)
            setTextColor(textPrimary)
        })
        val updateSub = TextView(this).apply {
            text = getString(R.string.version_label, BuildConfig.VERSION_NAME)
            textSize = 13f
            SahlUi.applyFont(this)
            setTextColor(textSecondary)
            setPadding(0, (2 * dp).toInt(), 0, 0)
        }
        updateRow.addView(updateSub)
        updateRow.setOnClickListener {
            updateSub.text = Updater.checkingText(this)
            Thread {
                val rel = Updater.fetchNewer()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (rel != null) {
                        updateSub.text = Updater.availableText(this, rel)
                        SahlUi.sahlAlertDialog(
                            c = this,
                            title = Updater.availableText(this, rel),
                            message = rel.notes.ifBlank { Updater.updateNowText(this) },
                            positiveLabel = Updater.updateNowText(this),
                            onPositive = { Updater.downloadAndInstall(this, rel) },
                            negativeLabel = getString(android.R.string.cancel)
                        )
                    } else {
                        updateSub.text = Updater.upToDateText(this)
                        Toast.makeText(this, Updater.upToDateText(this), Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }
        updatesCard.addView(updateRow)
        content.addView(updatesCard)

        // Sahl Union Card
        content.addView(SahlUi.sectionHeader(this, getString(R.string.settings_sahl_union)))
        val cardUnion = SahlUi.borderedCard(this)
        cardUnion.addView(SahlUnionApps.strip(this, textSecondary))
        content.addView(cardUnion)

        root.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }
}
