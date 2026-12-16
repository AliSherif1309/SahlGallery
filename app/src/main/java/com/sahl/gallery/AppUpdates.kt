package com.sahl.gallery

import android.app.Activity
import android.widget.TextView

/** Keeps update prompts and permission-return handling bound to the current activity. */
class AppUpdates(private val activity: Activity) {
    private var resumed = false
    private var busy = false
    private var waitingForPermission = false
    private var offer: Updater.Release? = null
    var onStatus: ((String) -> Unit)? = null

    fun onResume() {
        resumed = true
        if (waitingForPermission) {
            waitingForPermission = false
            if (activity.packageManager.canRequestPackageInstalls()) {
                if (!Updater.install(activity)) offer?.let { Updater.openPage(activity, it) }
            } else {
                offer?.let { Updater.openPage(activity, it) }
            }
        }
    }

    fun onPause() {
        resumed = false
    }

    fun check(manual: Boolean) {
        if (busy) return
        if (manual) {
            busy = true
            onStatus?.invoke(activity.getString(R.string.update_checking))
        }
        Updater.check(activity, manual) { result ->
            busy = false
            result.fold({ release ->
                offer = release
                onStatus?.invoke(
                    if (release == null) activity.getString(R.string.update_current)
                    else activity.getString(R.string.update_available, release.tag)
                )
                if (release != null && resumed) showOffer(release)
            }, {
                if (manual) onStatus?.invoke(activity.getString(R.string.update_error))
            })
        }
    }

    private fun showOffer(release: Updater.Release) {
        SahlUi.sahlAlertDialog(
            c = activity,
            title = activity.getString(R.string.update_available, release.tag),
            message = release.notes.ifBlank { null },
            negativeLabel = activity.getString(R.string.update_later),
            positiveLabel = activity.getString(R.string.update_now),
            onPositive = { download(release) }
        )
    }

    private fun download(release: Updater.Release) {
        val progress = TextView(activity).apply {
            text = activity.getString(R.string.update_downloading)
            textSize = 15f
            SahlUi.applyFont(this)
            setTextColor(SahlUi.sub(activity))
        }
        val dialog = SahlUi.sahlAlertDialog(
            c = activity,
            title = activity.getString(R.string.update_now),
            customView = progress
        )
        dialog.setCancelable(false)
        Updater.download(activity, release, { percent ->
            progress.text = activity.getString(R.string.update_progress, percent)
        }, { success ->
            dialog.dismiss()
            if (!success) {
                SahlUi.sahlAlertDialog(
                    c = activity,
                    title = activity.getString(R.string.update_error),
                    message = activity.getString(R.string.update_open_browser),
                    negativeLabel = activity.getString(R.string.update_later),
                    positiveLabel = activity.getString(R.string.update_browser),
                    onPositive = { Updater.openPage(activity, release) }
                )
            } else {
                waitingForPermission = !activity.packageManager.canRequestPackageInstalls()
                if (!Updater.install(activity)) {
                    waitingForPermission = false
                    Updater.openPage(activity, release)
                }
            }
        })
    }
}
