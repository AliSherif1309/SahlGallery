package com.sahl.gallery

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.Executors

/** Release metadata is untrusted input. Only the repository's release assets are accepted. */
object Updater {
    private const val REPO = "AliSherif1309/SahlGallery"
    private const val ENDPOINT = "https://api.github.com/repos/$REPO/releases/latest"
    private const val LIMIT = 100L * 1024 * 1024
    const val INTERVAL = 24L * 60 * 60 * 1000
    private val worker = Executors.newSingleThreadExecutor()

    data class Release(val tag: String, val apk: String, val page: String, val notes: String)

    private fun ar(c: Context) = c.resources.configuration.locales[0].language == "ar"
    fun tr(c: Context, en: String, arText: String) = if (ar(c)) arText else en

    fun compareVersions(left: String, right: String): Int? {
        fun parse(s: String): List<Int>? {
            if (!s.matches(Regex("[vV]?[0-9]+(?:\\.[0-9]+)*"))) return null
            return s.removePrefix("v").removePrefix("V").split('.').map { it.toIntOrNull() ?: return null }
        }
        val a = parse(left) ?: return null
        val b = parse(right) ?: return null
        for (i in 0 until maxOf(a.size, b.size)) {
            val c = (a.getOrElse(i) { 0 }).compareTo(b.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    fun validAsset(value: String): Boolean = try {
        val u = URI(value)
        u.scheme == "https" && u.host == "github.com" && u.port == -1 && u.userInfo == null &&
            u.query == null && u.fragment == null && u.rawPath.startsWith("/$REPO/releases/download/") &&
            !u.rawPath.contains('%') && !u.rawPath.contains('\\') && u.rawPath.split('/').none { it == "." || it == ".." }
    } catch (_: Exception) {
        false
    }

    fun allowedRedirect(url: String): Boolean = try {
        val u = URI(url)
        u.scheme == "https" && u.port == -1 && u.userInfo == null && u.fragment == null &&
            (u.host == "release-assets.githubusercontent.com" || u.host == "github.com")
    } catch (_: Exception) {
        false
    }

    fun parseRelease(json: String): Release {
        val o = JSONObject(json)
        val tag = o.getString("tag_name")
        require(compareVersions(tag, tag) != null && !o.optBoolean("draft") && !o.optBoolean("prerelease"))
        val assets = o.getJSONArray("assets")
        val expected = "SahlGallery-v${tag.removePrefix("v").removePrefix("V")}.apk"
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull {
            it.optString("name") == expected && it.optString("state", "uploaded") == "uploaded" && validAsset(it.optString("browser_download_url"))
        }?.getString("browser_download_url") ?: throw IOException("No signed release asset")
        require(URI(apk).rawPath == "/$REPO/releases/download/$tag/$expected")
        val notes = o.optString("body").lineSequence().firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") }?.trim()?.take(400) ?: ""
        return Release(tag, apk, "https://github.com/$REPO/releases/tag/$tag", notes)
    }

    fun due(now: Long, last: Long): Boolean = last <= 0 || now < last || now - last >= INTERVAL
    private fun prefs(c: Context) = c.getSharedPreferences("sahl_updates", Context.MODE_PRIVATE)
    fun automatic(c: Context) = prefs(c).getBoolean("automatic", true)
    fun setAutomatic(c: Context, value: Boolean) { prefs(c).edit().putBoolean("automatic", value).apply() }

    private fun connection(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 8000
        readTimeout = 8000
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("User-Agent", "SahlGallery-Android")
    }

    private fun fetch(): Release {
        val c = connection(ENDPOINT)
        try {
            if (c.responseCode != 200) throw IOException("Release check failed")
            val bytes = c.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val b = ByteArray(8192)
                while (true) {
                    val n = input.read(b)
                    if (n < 0) break
                    if (out.size() + n > 1024 * 1024) throw IOException("Response too large")
                    out.write(b, 0, n)
                }
                out.toByteArray()
            }
            return parseRelease(String(bytes, Charsets.UTF_8))
        } finally {
            c.disconnect()
        }
    }

    fun check(activity: Activity, manual: Boolean, callback: (Result<Release?>) -> Unit) {
        val p = prefs(activity)
        val now = System.currentTimeMillis()
        if (!manual && (!automatic(activity) || !due(now, p.getLong("last", 0)))) return
        p.edit().putLong("last", now).apply()
        worker.execute {
            val result = runCatching {
                fetch().let { r -> if ((compareVersions(r.tag, BuildConfig.VERSION_NAME) ?: 0) > 0) r else null }
            }
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) callback(result)
            }
        }
    }

    fun clean(c: Context) {
        val cutoff = System.currentTimeMillis() - INTERVAL
        File(c.cacheDir, "updates").listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    fun download(activity: Activity, release: Release, progress: (Int) -> Unit, done: (Boolean) -> Unit) {
        worker.execute {
            val success = runCatching {
                require(validAsset(release.apk))
                val dir = File(activity.cacheDir, "updates")
                dir.mkdirs()
                val temp = File(dir, "update.tmp")
                val apk = File(dir, "update.apk")
                temp.delete()
                apk.delete()
                try {
                    var url = release.apk
                    var conn: HttpURLConnection? = null
                    for (i in 0..5) {
                        val c = connection(url)
                        if (c.responseCode in 300..399) {
                            val next = URI(url).resolve(c.getHeaderField("Location") ?: throw IOException("Missing redirect")).toString()
                            c.disconnect()
                            if (!allowedRedirect(next)) throw IOException("Unsafe redirect")
                            url = next
                        } else {
                            conn = c
                            break
                        }
                    }
                    val c = conn ?: throw IOException("Too many redirects")
                    try {
                        if (c.responseCode != 200 || c.contentLengthLong > LIMIT) throw IOException("Download failed")
                        val size = c.contentLengthLong
                        c.inputStream.use { input ->
                            temp.outputStream().use { output ->
                                val b = ByteArray(32768)
                                var total = 0L
                                var last = -1
                                while (true) {
                                    val n = input.read(b)
                                    if (n < 0) break
                                    total += n
                                    if (total > LIMIT) throw IOException("APK too large")
                                    output.write(b, 0, n)
                                    if (size > 0) {
                                        val percent = (total * 100 / size).toInt()
                                        if (percent != last) {
                                            last = percent
                                            activity.runOnUiThread { progress(percent) }
                                        }
                                    }
                                }
                                if (total == 0L || (size > 0 && total != size)) throw IOException("Incomplete download")
                            }
                        }
                    } finally {
                        c.disconnect()
                    }
                    if (!validPackage(activity, temp, release) || !temp.renameTo(apk)) throw IOException("APK verification failed")
                } finally {
                    temp.delete()
                }
                true
            }.getOrDefault(false)
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) done(success)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun validPackage(c: Context, file: File, release: Release): Boolean {
        val pm = c.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(file.path, flags) ?: return false
        val installed = pm.getPackageInfo(c.packageName, flags)
        val archiveSigners = if (Build.VERSION.SDK_INT >= 28) archive.signingInfo?.apkContentsSigners else archive.signatures
        val installedSigners = if (Build.VERSION.SDK_INT >= 28) installed.signingInfo?.apkContentsSigners else installed.signatures
        val a = archiveSigners?.map { it.toCharsString() }?.toSet().orEmpty()
        val b = installedSigners?.map { it.toCharsString() }?.toSet().orEmpty()
        val archiveCode = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        val installedCode = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        return archive.packageName == c.packageName && archiveCode > installedCode &&
            compareVersions(archive.versionName ?: "", release.tag) == 0 && a.isNotEmpty() && a == b
    }

    fun install(activity: Activity): Boolean = runCatching {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
        } else {
            val uri = Uri.parse("content://${activity.packageName}.updates/update.apk")
            activity.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }
    }.isSuccess

    fun openPage(activity: Activity, release: Release) {
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.page))) }
    }
}

/** Only the one verified update file may be opened, and only for reading. */
class UpdateProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/vnd.android.package-archive"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r" || uri.path != "/update.apk") throw FileNotFoundException()
        return ParcelFileDescriptor.open(File(requireNotNull(context).cacheDir, "updates/update.apk"), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
}
