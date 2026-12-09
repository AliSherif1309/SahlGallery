package com.sahl.gallery

import android.content.Context
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import java.text.Collator
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Discovers registered Union activities and retains legacy install shortcuts. */
object SahlUnionApps {
    private const val ACTION = "com.sahl.action.UNION_APP"
    private data class UnionApp(val pkgs: List<String>, val en: String, val ar: String, val repo: String, val order: Int)
    private data class Entry(val pkg: String, val label: String, val order: Int, val intent: Intent?, val legacy: UnionApp?)
    private val apps = listOf(
        UnionApp(listOf("com.sahl.phone"), "Phone", "الهاتف", "SahlPhone", 10),
        UnionApp(listOf("com.sahl.contacts"), "Contacts", "الجهات", "SahlContacts", 20),
        UnionApp(listOf("com.sahl.messages"), "Messages", "الرسائل", "SahlMessages", 30),
        UnionApp(listOf("com.sahl.camera"), "Camera", "الكاميرا", "SahlCamera", 35),
        UnionApp(listOf("com.sahl.gallery"), "Gallery", "المعرض", "SahlGallery", 40),
        UnionApp(listOf("com.sahl.adhan"), "Adhan", "الأذان", "SahlAdhan", 50),
        UnionApp(listOf("com.sahl.tasks"), "Tasks", "المهام", "SahlTasks", 60),
        UnionApp(listOf("com.sahl.voice"), "Voice", "الصوت", "SahlVoice", 70),
        UnionApp(listOf("com.sahl.tools"), "Tools", "الأدوات", "SahlTools", 80),
        UnionApp(listOf("com.sahl.pdf", "com.aly.sahlpdf"), "PDF", "PDF", "SahlPDF", 90),
        UnionApp(listOf("com.sahl.files"), "Files", "الملفات", "SahlFiles", 100),
        UnionApp(listOf("com.sahl.qibla", "com.aly.trueqibla"), "Qibla", "القبلة", "SahlQibla", 110),
        UnionApp(listOf("com.aly.sahlsync"), "Sync", "المزامنة", "SahlSync", 120),
        UnionApp(listOf("com.sahl.home"), "Theme", "الثيم", "SahlHome", 130)
    )

    @Suppress("DEPRECATION")
    private fun discover(c: Context): List<Entry> {
        val pm = c.packageManager
        val locale = c.resources.configuration.locales[0]
        val ar = locale.language == "ar"
        val entries = linkedMapOf<String, Entry>()
        val query = Intent(ACTION).addCategory(Intent.CATEGORY_DEFAULT)
        val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_DEFAULT_ONLY
        val matches = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        } else pm.queryIntentActivities(query, flags)
        for (match in matches.sortedBy { it.activityInfo.name }) {
            val ai = match.activityInfo
            val pkg = ai.packageName
            if (pkg == c.packageName || !ai.exported || !ai.enabled || entries.containsKey(pkg)) continue
            val legacy = apps.firstOrNull { pkg in it.pkgs }
            val resource = ai.metaData?.getInt("com.sahl.union.short_label", 0) ?: 0
            val label = if (legacy != null) {
                if (ar) legacy.ar else legacy.en
            } else {
                val localized = if (resource != 0) runCatching {
                    val res = pm.getResourcesForApplication(ai.applicationInfo)
                    val config = android.content.res.Configuration(res.configuration)
                    config.setLocale(locale)
                    c.createPackageContext(pkg, 0).createConfigurationContext(config).resources.getString(resource)
                }.getOrNull() else null
                localized?.takeIf { it.isNotBlank() } ?: match.loadLabel(pm).toString().removePrefix("Sahl ").removePrefix("سهل ")
            }
            entries[pkg] = Entry(pkg, label,
                ai.metaData?.getInt("com.sahl.union.order", legacy?.order ?: Int.MAX_VALUE) ?: (legacy?.order ?: Int.MAX_VALUE),
                Intent(ACTION).setComponent(ComponentName(pkg, ai.name)), legacy)
        }
        for (app in apps) {
            if (c.packageName in app.pkgs || app.pkgs.any { entries.containsKey(it) }) continue
            val pkg = app.pkgs.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
            val key = pkg ?: app.pkgs.first()
            entries[key] = Entry(key, if (ar) app.ar else app.en, app.order,
                pkg?.let { pm.getLaunchIntentForPackage(it) }, app)
        }
        val collator = Collator.getInstance(locale)
        return entries.values.sortedWith(compareBy<Entry> { it.order }
            .thenComparator { a, b -> collator.compare(a.label, b.label) }.thenBy { it.pkg })
    }

    fun strip(c: Context, textColor: Int): View {
        val pm = c.packageManager
        val d = c.resources.displayMetrics.density
        fun px(v: Float) = (v * d + 0.5f).toInt()
        val ar = c.resources.configuration.locales[0].language == "ar"
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(10f), 0, px(4f))
        }
        for (entry in discover(c)) {
            val item = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                minimumWidth = px(72f)
                setPadding(px(6f), px(4f), px(6f), px(4f))
                isFocusable = true
                setOnClickListener {
                    if (entry.intent != null) {
                        try { c.startActivity(entry.intent) } catch (_: Exception) { }
                    } else entry.legacy?.let { openLatestApk(c, it, ar) }
                }
            }
            val tile = FrameLayout(c).apply {
                background = GradientDrawable().apply {
                    setColor(0xFF0E4D3B.toInt())
                    cornerRadius = 14f * d
                    setStroke(px(1.5f).coerceAtLeast(1), 0xFFD4A359.toInt())
                }
                val icon = ImageView(c).apply {
                    if (entry.intent != null) {
                        setImageDrawable(runCatching { pm.getApplicationIcon(entry.pkg) }.getOrNull())
                    } else {
                        setImageResource(R.drawable.ic_sahl_download)
                        setColorFilter(0xFFD4A359.toInt())
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                addView(icon, FrameLayout.LayoutParams(px(36f), px(36f), Gravity.CENTER))
            }
            item.addView(tile, LinearLayout.LayoutParams(px(56f), px(56f)))
            item.addView(TextView(c).apply {
                text = entry.label
                textSize = 12f
                SahlUi.applyFont(this)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                setPadding(0, px(4f), 0, 0)
            }, LinearLayout.LayoutParams(-2, -2))
            row.addView(item)
        }
        return HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun openLatestApk(c: Context, app: UnionApp, ar: Boolean) {
        val appCtx = c.applicationContext
        val displayName = if (ar) app.ar else app.en
        Toast.makeText(
            appCtx,
            appCtx.getString(R.string.sahl_union_downloading, displayName),
            Toast.LENGTH_SHORT
        ).show()

        Thread {
            val fallback = "https://github.com/AliSherif1309/${app.repo}/releases/latest"
            var con: HttpURLConnection? = null
            val target = try {
                con = (URL("https://api.github.com/repos/AliSherif1309/${app.repo}/releases/latest").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("User-Agent", "SahlUnion")
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                if (con.responseCode in 200..299) {
                    val body = con.inputStream.bufferedReader().use { it.readText() }
                    val assets = JSONObject(body).optJSONArray("assets")
                    var apkUrl: String? = null
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.getJSONObject(i)
                            val name = a.optString("name", "")
                            if (name.endsWith(".apk", ignoreCase = true)) {
                                apkUrl = a.optString("browser_download_url", "").takeIf { it.isNotEmpty() }
                                break
                            }
                        }
                    }
                    apkUrl ?: fallback
                } else fallback
            } catch (_: Exception) {
                fallback
            } finally {
                con?.disconnect()
            }

            Handler(Looper.getMainLooper()).post {
                try {
                    appCtx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) { }
            }
        }.start()
    }
}
