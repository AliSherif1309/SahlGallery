package com.sahl.gallery

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.Locale

object GalleryBackup {
    const val SCHEMA_VERSION = 1
    const val APP_ID = "com.sahl.gallery"
    const val PREFS_NAME = "sahl_gallery_prefs"
    const val DEFAULT_BACKUP_FILENAME = "sahl-gallery-backup.json"

    private const val TYPE_BOOLEAN = "boolean"
    private const val TYPE_INT = "int"
    private const val TYPE_LONG = "long"
    private const val TYPE_FLOAT = "float"
    private const val TYPE_STRING = "string"
    private const val TYPE_STRING_SET = "string_set"

    private val exactVolatileKeys = setOf(
        "lastupdatecheck",
        "notifiedcode",
        "last_update_check",
        "notified_code",
        "cached_count",
        "last_scan_time",
        "tree_uri"
    )

    private val volatilePrefixes = listOf(
        "cached_",
        "cache_",
        "temp_",
        "tmp_",
        "saf_",
        "tree_uri",
        "last_check",
        "update_check"
    )

    private val volatileSuffixes = listOf(
        "_uri",
        "_uris",
        "_tree_uri",
        "_timestamp",
        "_ts",
        "_cached_count",
        "_cache"
    )

    sealed class RestoreResult {
        data class Success(
            val entries: Map<String, Any>,
            val skippedVolatileCount: Int = 0
        ) : RestoreResult()

        data class Error(val reason: String) : RestoreResult()
    }

    fun isVolatileKey(key: String): Boolean {
        val lower = key.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return true
        if (lower in exactVolatileKeys) return true
        if (volatilePrefixes.any { lower.startsWith(it) }) return true
        if (volatileSuffixes.any { lower.endsWith(it) }) return true
        return false
    }

    fun exportToJson(
        entries: Map<String, *>,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val prefsJson = JSONObject()
        for (key in entries.keys.sorted()) {
            if (isVolatileKey(key)) continue
            val value = entries[key] ?: continue
            val encoded = encodePrefValue(value) ?: continue
            prefsJson.put(key, encoded)
        }
        val root = JSONObject().apply {
            put("appId", APP_ID)
            put("schemaVersion", SCHEMA_VERSION)
            put("exportedAt", exportedAtMs)
            put("prefs", prefsJson)
        }
        return root.toString(2)
    }

    fun exportPrefs(context: Context): String {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return exportToJson(sp.all)
    }

    fun parseBackupJson(raw: String): RestoreResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return RestoreResult.Error("Backup file is empty")
        }
        val root = try {
            JSONObject(trimmed)
        } catch (_: JSONException) {
            return RestoreResult.Error("Invalid JSON format")
        } catch (_: Exception) {
            return RestoreResult.Error("Invalid JSON format")
        }

        val appId = root.optString("appId", "")
        if (appId != APP_ID) {
            return RestoreResult.Error("Backup is not for Sahl Gallery")
        }

        val rawVersion = if (root.has("schemaVersion")) root.opt("schemaVersion") else null
        val version = parseStrictInt(rawVersion)
            ?: return RestoreResult.Error("Missing or invalid backup schema version")
        if (version != SCHEMA_VERSION) {
            return RestoreResult.Error("Unsupported backup schema version: $version")
        }

        val prefsObj = root.optJSONObject("prefs")
            ?: return RestoreResult.Error("Backup is missing settings payload")
        if (prefsObj.length() == 0) {
            return RestoreResult.Error("Backup contains no settings")
        }

        val restored = LinkedHashMap<String, Any>()
        var skippedVolatile = 0
        val keys = prefsObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (isVolatileKey(key)) {
                skippedVolatile++
                continue
            }
            val entryObj = prefsObj.optJSONObject(key)
                ?: return RestoreResult.Error("Invalid setting entry for '$key'")
            val type = entryObj.optString("type", "")
            if (!entryObj.has("value") || entryObj.isNull("value")) {
                return RestoreResult.Error("Missing value for '$key'")
            }
            val rawVal = entryObj.get("value")
            val parsed: Any = when (type) {
                TYPE_BOOLEAN -> {
                    if (rawVal !is Boolean) {
                        return RestoreResult.Error("Invalid boolean value for '$key'")
                    }
                    rawVal
                }
                TYPE_INT -> {
                    parseStrictInt(rawVal)
                        ?: return RestoreResult.Error("Invalid integer value for '$key'")
                }
                TYPE_LONG -> {
                    parseStrictLong(rawVal)
                        ?: return RestoreResult.Error("Invalid long value for '$key'")
                }
                TYPE_FLOAT -> {
                    if (rawVal !is Number || rawVal is Boolean) {
                        return RestoreResult.Error("Invalid float value for '$key'")
                    }
                    val f = rawVal.toFloat()
                    if (!f.isFinite()) {
                        return RestoreResult.Error("Non-finite float value for '$key'")
                    }
                    f
                }
                TYPE_STRING -> {
                    if (rawVal !is String) {
                        return RestoreResult.Error("Invalid string value for '$key'")
                    }
                    rawVal
                }
                TYPE_STRING_SET -> {
                    if (rawVal !is JSONArray) {
                        return RestoreResult.Error("Invalid string set for '$key'")
                    }
                    val set = LinkedHashSet<String>(rawVal.length())
                    for (i in 0 until rawVal.length()) {
                        val el = rawVal.opt(i)
                        if (el !is String) {
                            return RestoreResult.Error("Invalid string set item for '$key'")
                        }
                        set.add(el)
                    }
                    set
                }
                else -> return RestoreResult.Error("Unsupported setting type '$type' for '$key'")
            }
            restored[key] = parsed
        }

        if (restored.isEmpty()) {
            return RestoreResult.Error("Backup contains no restorable settings")
        }
        return RestoreResult.Success(restored, skippedVolatile)
    }

    fun applyRestoredEntries(prefs: SharedPreferences, entries: Map<String, Any>): Int {
        if (entries.isEmpty()) return 0
        val editor = prefs.edit()
        var count = 0
        for ((key, value) in entries) {
            if (isVolatileKey(key)) continue
            when (value) {
                is Boolean -> {
                    editor.putBoolean(key, value)
                    count++
                }
                is Int -> {
                    editor.putInt(key, value)
                    count++
                }
                is Long -> {
                    editor.putLong(key, value)
                    count++
                }
                is Float -> {
                    editor.putFloat(key, value)
                    count++
                }
                is String -> {
                    editor.putString(key, value)
                    count++
                }
                is Set<*> -> {
                    val strSet = LinkedHashSet<String>()
                    for (item in value) {
                        if (item is String) strSet.add(item)
                    }
                    editor.putStringSet(key, strSet)
                    count++
                }
            }
        }
        editor.apply()
        return count
    }

    fun restoreFromJson(prefs: SharedPreferences, raw: String): RestoreResult {
        val parsed = parseBackupJson(raw)
        if (parsed is RestoreResult.Success) {
            applyRestoredEntries(prefs, parsed.entries)
        }
        return parsed
    }

    private fun encodePrefValue(value: Any): JSONObject? {
        return when (value) {
            is Boolean -> JSONObject().apply {
                put("type", TYPE_BOOLEAN)
                put("value", value)
            }
            is Int -> JSONObject().apply {
                put("type", TYPE_INT)
                put("value", value)
            }
            is Long -> JSONObject().apply {
                put("type", TYPE_LONG)
                put("value", value)
            }
            is Float -> {
                if (!value.isFinite()) return null
                JSONObject().apply {
                    put("type", TYPE_FLOAT)
                    put("value", value.toDouble())
                }
            }
            is String -> JSONObject().apply {
                put("type", TYPE_STRING)
                put("value", value)
            }
            is Set<*> -> {
                val arr = JSONArray()
                val strings = value.mapNotNull { it as? String }.sorted()
                for (s in strings) arr.put(s)
                JSONObject().apply {
                    put("type", TYPE_STRING_SET)
                    put("value", arr)
                }
            }
            else -> null
        }
    }

    private fun parseStrictInt(raw: Any?): Int? {
        return when (raw) {
            is Int -> raw
            is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
            else -> null
        }
    }

    private fun parseStrictLong(raw: Any?): Long? {
        return when (raw) {
            is Long -> raw
            is Int -> raw.toLong()
            else -> null
        }
    }
}

enum class MediaAccessState {
    FULL,
    PARTIAL,
    DENIED
}

enum class HealthTone {
    READY,
    WARN,
    NEUTRAL
}

class SetupHealthSheet(
    val dialog: Dialog,
    val refresh: () -> Unit
)

object GalleryToolsHub {
    const val SAHL_CAMERA_PACKAGE = "com.sahl.camera"

    fun evaluateMediaAccessState(
        sdkInt: Int,
        hasImages: Boolean,
        hasVideo: Boolean,
        hasVisualUserSelected: Boolean,
        hasReadExternal: Boolean
    ): MediaAccessState {
        return if (sdkInt >= 33) {
            when {
                hasImages && hasVideo -> MediaAccessState.FULL
                sdkInt >= 34 && hasVisualUserSelected -> MediaAccessState.PARTIAL
                else -> MediaAccessState.DENIED
            }
        } else {
            if (hasReadExternal) MediaAccessState.FULL else MediaAccessState.DENIED
        }
    }

    fun checkMediaAccessState(context: Context): MediaAccessState {
        val sdk = Build.VERSION.SDK_INT
        val hasImages = sdk >= 33 && ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_MEDIA_IMAGES
        ) == PackageManager.PERMISSION_GRANTED
        val hasVideo = sdk >= 33 && ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_MEDIA_VIDEO
        ) == PackageManager.PERMISSION_GRANTED
        val hasVisualUserSelected = sdk >= 34 && ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        ) == PackageManager.PERMISSION_GRANTED
        val hasReadExternal = sdk < 33 && ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        return evaluateMediaAccessState(
            sdkInt = sdk,
            hasImages = hasImages,
            hasVideo = hasVideo,
            hasVisualUserSelected = hasVisualUserSelected,
            hasReadExternal = hasReadExternal
        )
    }

    fun mediaPermissionsToRequest(sdkInt: Int = Build.VERSION.SDK_INT): Array<String> {
        return if (sdkInt >= 33) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    fun areUpdateNotificationsReady(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() ?: true
        }
    }

    fun isVaultSecurityReady(context: Context): Boolean {
        val bm = context.getSystemService(BiometricManager::class.java) ?: return false
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        return try {
            bm.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
        } catch (_: Exception) {
            false
        }
    }

    fun isSahlCameraInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(SAHL_CAMERA_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun vaultRestoreRelativePath(file: File): String =
        if (MediaRepo.isVaultVideoFile(file)) "Movies/SahlGallery" else "Pictures/SahlGallery"

    fun openAppDetailsSettings(activity: Activity) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", activity.packageName, null)
        }
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) { }
    }

    fun openNotificationSettings(activity: Activity) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
        }
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            openAppDetailsSettings(activity)
        }
    }

    fun openSecuritySettings(activity: Activity) {
        try {
            activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            try {
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: ActivityNotFoundException) { }
        }
    }

    fun showSetupHealthSheet(
        activity: Activity,
        onRequestMediaPermission: () -> Unit,
        onRequestNotificationPermission: () -> Unit
    ): SetupHealthSheet {
        val dlg = Dialog(activity)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val r = SahlUi.dpf(activity, 24f)
            background = GradientDrawable().apply {
                setColor(SahlUi.card(activity))
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(SahlUi.dp(activity, 1f).coerceAtLeast(1), SahlUi.line(activity))
            }
            setPadding(
                SahlUi.dp(activity, 18f),
                SahlUi.dp(activity, 10f),
                SahlUi.dp(activity, 18f),
                SahlUi.dp(activity, 14f)
            )
        }

        // Drag handle pill
        sheet.addView(View(activity).apply {
            background = GradientDrawable().apply {
                setColor(SahlUi.line(activity))
                cornerRadius = SahlUi.dpf(activity, 3f)
            }
            layoutParams = LinearLayout.LayoutParams(
                SahlUi.dp(activity, 40f),
                SahlUi.dp(activity, 4f)
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = SahlUi.dp(activity, 12f)
            }
        })

        sheet.addView(TextView(activity).apply {
            text = Updater.tr(activity, "Setup & Permissions", "الإعداد والأذونات")
            textSize = 18f
            SahlUi.applyFont(this, bold = true)
            setTextColor(SahlUi.text(activity))
            setPadding(SahlUi.dp(activity, 4f), 0, SahlUi.dp(activity, 4f), SahlUi.dp(activity, 4f))
        })

        sheet.addView(TextView(activity).apply {
            text = Updater.tr(
                activity,
                "Check gallery access, notifications, vault lock, and Sahl Camera link.",
                "تحقق من صلاحيات المعرض والإشعارات وقفل الخزنة وربط كاميرا سهل."
            )
            textSize = 13f
            SahlUi.applyFont(this, bold = false)
            setTextColor(SahlUi.sub(activity))
            setPadding(SahlUi.dp(activity, 4f), 0, SahlUi.dp(activity, 4f), SahlUi.dp(activity, 12f))
        })

        val rowsContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        val scroll = ScrollView(activity).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(rowsContainer, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        val baseBottomPad = SahlUi.dp(activity, 12f)
        scroll.setPadding(0, 0, 0, baseBottomPad)
        scroll.clipToPadding = false
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            v.setPadding(0, 0, 0, baseBottomPad + navBottom)
            insets
        }
        scroll.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                v.requestApplyInsets()
            }
            override fun onViewDetachedFromWindow(v: View) = Unit
        })

        sheet.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        fun buildStatusPill(label: String, tone: HealthTone): TextView {
            val fillColor = when (tone) {
                HealthTone.READY -> SahlUi.tonal(activity)
                HealthTone.WARN -> SahlUi.warnBg(activity)
                HealthTone.NEUTRAL -> SahlUi.tonal(activity)
            }
            val textColor = when (tone) {
                HealthTone.READY -> SahlUi.ok(activity)
                HealthTone.WARN -> SahlUi.warnFg(activity)
                HealthTone.NEUTRAL -> SahlUi.sub(activity)
            }
            val strokeColor = when (tone) {
                HealthTone.READY -> SahlUi.ok(activity)
                HealthTone.WARN -> SahlUi.warnFg(activity)
                HealthTone.NEUTRAL -> SahlUi.line(activity)
            }
            return TextView(activity).apply {
                text = label
                textSize = 12f
                SahlUi.applyFont(this, bold = true)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                isSingleLine = true
                maxLines = 1
                ellipsize = null
                background = GradientDrawable().apply {
                    setColor(fillColor)
                    cornerRadius = SahlUi.dpf(activity, 14f)
                    setStroke(SahlUi.dp(activity, 1f).coerceAtLeast(1), strokeColor)
                }
                setPadding(
                    SahlUi.dp(activity, 10f),
                    SahlUi.dp(activity, 4f),
                    SahlUi.dp(activity, 10f),
                    SahlUi.dp(activity, 4f)
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        }

        fun buildActionPill(label: String, onClick: () -> Unit): TextView {
            return TextView(activity).apply {
                text = label
                textSize = 12.5f
                SahlUi.applyFont(this, bold = true)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                isSingleLine = true
                maxLines = 1
                ellipsize = null
                background = SahlUi.ripplePill(activity, SahlUi.emerald(activity), radiusDp = 16f)
                setPadding(
                    SahlUi.dp(activity, 12f),
                    SahlUi.dp(activity, 5f),
                    SahlUi.dp(activity, 12f),
                    SahlUi.dp(activity, 5f)
                )
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = SahlUi.dp(activity, 6f)
                }
            }
        }

        fun buildHealthRow(
            title: String,
            subtitle: String,
            statusLabel: String,
            tone: HealthTone,
            actionLabel: String? = null,
            onAction: (() -> Unit)? = null
        ): LinearLayout {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, SahlUi.dp(activity, 12f), 0, SahlUi.dp(activity, 12f))
            }

            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginEnd = SahlUi.dp(activity, 10f)
                }
            }
            textCol.addView(TextView(activity).apply {
                text = title
                textSize = 15f
                SahlUi.applyFont(this, bold = true)
                setTextColor(SahlUi.text(activity))
            })
            textCol.addView(TextView(activity).apply {
                text = subtitle
                textSize = 12.5f
                SahlUi.applyFont(this, bold = false)
                setTextColor(SahlUi.sub(activity))
                setPadding(0, SahlUi.dp(activity, 2f), 0, 0)
            })

            val rightCol = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            rightCol.addView(buildStatusPill(statusLabel, tone))
            if (actionLabel != null && onAction != null) {
                rightCol.addView(buildActionPill(actionLabel, onAction))
            }

            row.addView(textCol)
            row.addView(rightCol)
            return row
        }

        fun refreshRows() {
            if (activity.isFinishing || activity.isDestroyed) return
            rowsContainer.removeAllViews()
            val card = SahlUi.borderedCard(activity)

            // 1. Photos & Videos Access
            when (checkMediaAccessState(activity)) {
                MediaAccessState.FULL -> {
                    card.addView(buildHealthRow(
                        title = Updater.tr(activity, "Photos & Videos Access", "الوصول للصور والفيديو"),
                        subtitle = Updater.tr(
                            activity,
                            "Full access to device photos and videos",
                            "وصول كامل لصور وفيديوهات الجهاز"
                        ),
                        statusLabel = Updater.tr(activity, "Ready", "جاهز"),
                        tone = HealthTone.READY
                    ))
                }
                MediaAccessState.PARTIAL -> {
                    card.addView(buildHealthRow(
                        title = Updater.tr(activity, "Photos & Videos Access", "الوصول للصور والفيديو"),
                        subtitle = Updater.tr(
                            activity,
                            "Selected media only — expand for full library",
                            "وسائط محددة فقط — وسّع الصلاحية للمكتبة كاملة"
                        ),
                        statusLabel = Updater.tr(activity, "Partial", "جزئي"),
                        tone = HealthTone.WARN,
                        actionLabel = Updater.tr(activity, "Manage", "إدارة"),
                        onAction = onRequestMediaPermission
                    ))
                }
                MediaAccessState.DENIED -> {
                    card.addView(buildHealthRow(
                        title = Updater.tr(activity, "Photos & Videos Access", "الوصول للصور والفيديو"),
                        subtitle = Updater.tr(
                            activity,
                            "Required to browse and organize your gallery",
                            "مطلوب لتصفح وتنظيم المعرض"
                        ),
                        statusLabel = Updater.tr(activity, "Setup", "إعداد"),
                        tone = HealthTone.WARN,
                        actionLabel = Updater.tr(activity, "Fix", "إصلاح"),
                        onAction = onRequestMediaPermission
                    ))
                }
            }

            card.addView(SahlUi.divider(activity))

            // 2. Update Notifications
            if (areUpdateNotificationsReady(activity)) {
                card.addView(buildHealthRow(
                    title = Updater.tr(activity, "Update Notifications", "إشعارات التحديثات"),
                    subtitle = Updater.tr(
                        activity,
                        "Notifies you when a new Sahl Gallery release is ready",
                        "ينبهك عند توفر إصدار جديد من معرض سهل"
                    ),
                    statusLabel = Updater.tr(activity, "Ready", "جاهز"),
                    tone = HealthTone.READY
                ))
            } else {
                card.addView(buildHealthRow(
                    title = Updater.tr(activity, "Update Notifications", "إشعارات التحديثات"),
                    subtitle = Updater.tr(
                        activity,
                        "Optional alerts for daily update checks",
                        "تنبيهات اختيارية للفحص اليومي للتحديثات"
                    ),
                    statusLabel = Updater.tr(activity, "Optional", "اختياري"),
                    tone = HealthTone.NEUTRAL,
                    actionLabel = Updater.tr(activity, "Fix", "إصلاح"),
                    onAction = onRequestNotificationPermission
                ))
            }

            card.addView(SahlUi.divider(activity))

            // 3. Private Vault Security
            if (isVaultSecurityReady(activity)) {
                card.addView(buildHealthRow(
                    title = Updater.tr(activity, "Private Vault Security", "أمان الخزنة الخاصة"),
                    subtitle = Updater.tr(
                        activity,
                        "Biometrics or device screen lock active",
                        "قفل الشاشة أو البصمة مفعّل"
                    ),
                    statusLabel = Updater.tr(activity, "Ready", "جاهز"),
                    tone = HealthTone.READY
                ))
            } else {
                card.addView(buildHealthRow(
                    title = Updater.tr(activity, "Private Vault Security", "أمان الخزنة الخاصة"),
                    subtitle = Updater.tr(
                        activity,
                        "Set a screen lock or biometrics to unlock Private Vault",
                        "فعّل قفل الشاشة أو البصمة لاستخدام الخزنة الخاصة"
                    ),
                    statusLabel = Updater.tr(activity, "Setup", "إعداد"),
                    tone = HealthTone.WARN,
                    actionLabel = Updater.tr(activity, "Fix", "إصلاح"),
                    onAction = { openSecuritySettings(activity) }
                ))
            }

            card.addView(SahlUi.divider(activity))

            // 4. Sahl Camera Link
            if (isSahlCameraInstalled(activity)) {
                card.addView(buildHealthRow(
                    title = Updater.tr(activity, "Sahl Camera Link", "ربط كاميرا سهل"),
                    subtitle = Updater.tr(
                        activity,
                        "Direct swipeable camera-roll handoff active",
                        "الانتقال السلس من كاميرا سهل مفعّل"
                    ),
                    statusLabel = Updater.tr(activity, "Ready", "جاهز"),
                    tone = HealthTone.READY
                ))
            } else {
                card.addView(buildHealthRow(
                    title = Updater.tr(activity, "Sahl Camera Link", "ربط كاميرا سهل"),
                    subtitle = Updater.tr(activity, "Not installed", "غير مثبّت"),
                    statusLabel = Updater.tr(activity, "Info", "معلومة"),
                    tone = HealthTone.NEUTRAL
                ))
            }

            rowsContainer.addView(card)

            val closeRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, SahlUi.dp(activity, 2f), 0, SahlUi.dp(activity, 4f))
            }
            closeRow.addView(SahlUi.pillButton(
                c = activity,
                label = Updater.tr(activity, "Done", "تم"),
                filled = false,
                compact = true
            ) { dlg.dismiss() }.apply {
                isSingleLine = true
                maxLines = 1
                ellipsize = null
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            rowsContainer.addView(closeRow)
        }

        refreshRows()

        dlg.setContentView(sheet)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dlg.show()
        return SetupHealthSheet(dlg, ::refreshRows)
    }
}
