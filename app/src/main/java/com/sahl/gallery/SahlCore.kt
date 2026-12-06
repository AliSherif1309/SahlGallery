package com.sahl.gallery

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

object SahlCore {
    const val UNION = "com.sahl.permission.UNION"

    fun catchCrashes(c: Context) {
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, prev))
    }

    private class Handler(val app: Context, val prev: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try {
                val v = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName } catch (_: Exception) { "?" }
                val log = "${app.packageName} v$v\n" + android.util.Log.getStackTraceString(e).take(6000)
                app.startActivity(
                    Intent(app, SahlCrashActivity::class.java)
                        .putExtra("log", log)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
                android.os.Process.killProcess(android.os.Process.myPid())
                System.exit(10)
            } catch (_: Exception) {
                prev?.uncaughtException(t, e)
            }
        }
    }

    fun chime(c: Context): Uri = Uri.parse("android.resource://${c.packageName}/raw/sahl_chime")

    fun applySafeInsets(view: View, includeIme: Boolean = false) {
        val l = view.paddingLeft
        val t = view.paddingTop
        val r = view.paddingRight
        val b = view.paddingBottom
        view.setOnApplyWindowInsetsListener { v, insets ->
            val mask = WindowInsets.Type.statusBars() or
                WindowInsets.Type.navigationBars() or
                WindowInsets.Type.displayCutout() or
                (if (includeIme) WindowInsets.Type.ime() else 0)
            val ins = insets.getInsets(mask)
            v.setPadding(l + ins.left, t + ins.top, r + ins.right, b + ins.bottom)
            insets
        }
        if (view.isAttachedToWindow) {
            view.requestApplyInsets()
        } else {
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    v.requestApplyInsets()
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
    }

    fun chimeChannel(c: Context, id: String, name: String, importance: Int = NotificationManager.IMPORTANCE_HIGH) =
        NotificationChannel(id, name, importance).apply {
            setSound(
                chime(c),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }
}

class SahlCrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SahlUi.applyEdgeToEdge(this)
        val log = intent.getStringExtra("log") ?: getString(R.string.crash_no_report)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(SahlUi.bg(this@SahlCrashActivity))
            val p = SahlUi.dp(this@SahlCrashActivity, 20f)
            setPadding(p, SahlUi.dp(this@SahlCrashActivity, 16f), p, p)
        }
        SahlCore.applySafeInsets(box)
        box.addView(TextView(this).apply {
            text = getString(R.string.crash_report_title)
            textSize = 20f
            SahlUi.applyFont(this, bold = true)
            setTextColor(SahlUi.text(this@SahlCrashActivity))
            setPadding(0, 0, 0, SahlUi.dp(this@SahlCrashActivity, 12f))
        })
        box.addView(SahlUi.pillButton(this, getString(R.string.crash_copy_report), filled = true) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("crash", log))
            Toast.makeText(this@SahlCrashActivity, R.string.crash_copied, Toast.LENGTH_SHORT).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                bottomMargin = SahlUi.dp(this@SahlCrashActivity, 12f)
            }
        })
        box.addView(
            ScrollView(this).apply {
                addView(TextView(this@SahlCrashActivity).apply {
                    text = log
                    textSize = 11f
                    setTextColor(SahlUi.sub(this@SahlCrashActivity))
                    setTextIsSelectable(true)
                })
            },
            LinearLayout.LayoutParams(-1, 0, 1f)
        )
        setContentView(box)
    }
}
