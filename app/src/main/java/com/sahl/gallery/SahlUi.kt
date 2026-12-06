package com.sahl.gallery

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat

object SahlUi {
    @Volatile
    private var cachedRegular: Typeface? = null
    @Volatile
    private var cachedBold: Typeface? = null
    @Volatile
    private var fontLoadAttempted = false

    fun isDark(c: Context): Boolean =
        (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun dp(c: Context, value: Float): Int = (value * c.resources.displayMetrics.density).toInt()
    fun dpf(c: Context, value: Float): Float = value * c.resources.displayMetrics.density

    fun emerald(c: Context): Int = ContextCompat.getColor(c, R.color.emerald)
    fun emeraldDark(c: Context): Int = ContextCompat.getColor(c, R.color.emerald_dark)
    fun gold(c: Context): Int = ContextCompat.getColor(c, R.color.gold)
    fun bg(c: Context): Int = ContextCompat.getColor(c, R.color.bg)
    fun card(c: Context): Int = ContextCompat.getColor(c, R.color.card)
    fun tonal(c: Context): Int = ContextCompat.getColor(c, R.color.tonal)
    fun line(c: Context): Int = ContextCompat.getColor(c, R.color.line)
    fun text(c: Context): Int = ContextCompat.getColor(c, R.color.text)
    fun sub(c: Context): Int = ContextCompat.getColor(c, R.color.sub)
    fun scrim(c: Context): Int = ContextCompat.getColor(c, R.color.scrim)
    fun ripple(c: Context): Int = ContextCompat.getColor(c, R.color.ripple)
    fun danger(c: Context): Int = ContextCompat.getColor(c, R.color.danger)
    fun dangerBg(c: Context): Int = ContextCompat.getColor(c, R.color.danger_bg)
    fun dangerFg(c: Context): Int = ContextCompat.getColor(c, R.color.danger_fg)
    fun ok(c: Context): Int = ContextCompat.getColor(c, R.color.ok)
    fun warnBg(c: Context): Int = ContextCompat.getColor(c, R.color.warn_bg)
    fun warnFg(c: Context): Int = ContextCompat.getColor(c, R.color.warn_fg)
    fun thumbPlaceholder(c: Context): Int = ContextCompat.getColor(c, R.color.thumb_placeholder)

    fun applyEdgeToEdge(activity: Activity, darkBars: Boolean? = null) {
        val window = activity.window ?: return
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val lightIcons = darkBars ?: isDark(activity)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !lightIcons
        controller.isAppearanceLightNavigationBars = !lightIcons
    }

    fun loadFont(c: Context, bold: Boolean = false): Typeface {
        if (!fontLoadAttempted) {
            synchronized(this) {
                if (!fontLoadAttempted) {
                    val base = try {
                        ResourcesCompat.getFont(c.applicationContext ?: c, R.font.thmanyah)
                    } catch (_: Exception) {
                        null
                    }
                    if (base != null) {
                        cachedRegular = Typeface.create(base, Typeface.NORMAL)
                        cachedBold = Typeface.create(base, Typeface.BOLD)
                    }
                    fontLoadAttempted = true
                }
            }
        }
        return if (bold) {
            cachedBold ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        } else {
            cachedRegular ?: Typeface.SANS_SERIF
        }
    }

    fun applyFont(tv: TextView, bold: Boolean = false) {
        tv.typeface = loadFont(tv.context, bold)
    }

    fun ripplePill(
        c: Context,
        fillColor: Int,
        strokeColor: Int? = null,
        strokeDp: Float = 1f,
        radiusDp: Float = 24f,
        rippleColor: Int = ripple(c)
    ): Drawable {
        val radius = dpf(c, radiusDp)
        val content = GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = radius
            if (strokeColor != null) setStroke(dp(c, strokeDp).coerceAtLeast(1), strokeColor)
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radius
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    fun rippleCircle(c: Context, fillColor: Int = Color.TRANSPARENT): Drawable {
        val content = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        return RippleDrawable(ColorStateList.valueOf(ripple(c)), content, mask)
    }

    fun pillButton(
        c: Context,
        label: String,
        filled: Boolean = true,
        danger: Boolean = false,
        compact: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        val fillColor = when {
            danger && filled -> danger(c)
            danger -> dangerBg(c)
            filled -> emerald(c)
            else -> tonal(c)
        }
        val textColor = when {
            filled -> Color.WHITE
            danger -> dangerFg(c)
            else -> emerald(c)
        }
        val strokeColor = if (filled) null else if (danger) danger(c) else line(c)
        val padH = dp(c, if (compact) 14f else 20f)
        val padV = dp(c, if (compact) 8f else 11f)
        return TextView(c).apply {
            text = label
            textSize = if (compact) 13f else 14f
            applyFont(this, bold = true)
            setTextColor(textColor)
            gravity = Gravity.CENTER
            background = ripplePill(c, fillColor, strokeColor = strokeColor, radiusDp = 24f)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun backButton(
        c: Context,
        tintColor: Int = text(c),
        onClick: () -> Unit
    ): ImageView {
        val sz = dp(c, 40f)
        val pad = dp(c, 8f)
        return ImageView(c).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(tintColor)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = c.getString(R.string.back_cd)
            background = rippleCircle(c)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                marginEnd = dp(c, 6f)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun iconButton(
        c: Context,
        iconRes: Int,
        tintColor: Int = text(c),
        contentDescription: String? = null,
        onClick: () -> Unit
    ): ImageView {
        val sz = dp(c, 38f)
        val pad = dp(c, 8f)
        return ImageView(c).apply {
            setImageResource(iconRes)
            setColorFilter(tintColor)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            this.contentDescription = contentDescription
            background = rippleCircle(c)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun borderedCard(c: Context, radiusDp: Float = 20f): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(card(c))
            cornerRadius = dpf(c, radiusDp)
            setStroke(dp(c, 1f).coerceAtLeast(1), line(c))
        }
        val padH = dp(c, 16f)
        val padV = dp(c, 6f)
        setPadding(padH, padV, padH, padV)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(c, 14f)
        }
    }

    fun divider(c: Context): View = View(c).apply {
        setBackgroundColor(line(c))
        layoutParams = LinearLayout.LayoutParams(-1, dp(c, 1f).coerceAtLeast(1))
    }

    fun sectionHeader(c: Context, title: String): TextView = TextView(c).apply {
        text = title
        textSize = 12.5f
        applyFont(this, bold = true)
        setTextColor(gold(c))
        setPadding(dp(c, 6f), dp(c, 6f), dp(c, 6f), dp(c, 6f))
    }

    fun toggleRow(
        c: Context,
        title: String,
        subtitle: String? = null,
        initialChecked: Boolean,
        onChanged: (Boolean) -> Unit
    ): LinearLayout {
        var checked = initialChecked
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(c, 12f), 0, dp(c, 12f))
            isClickable = true
            isFocusable = true
        }
        val textCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginEnd = dp(c, 12f)
            }
        }
        textCol.addView(TextView(c).apply {
            text = title
            textSize = 15.5f
            applyFont(this, bold = false)
            setTextColor(text(c))
        })
        if (!subtitle.isNullOrBlank()) {
            textCol.addView(TextView(c).apply {
                text = subtitle
                textSize = 12.5f
                applyFont(this, bold = false)
                setTextColor(sub(c))
                setPadding(0, dp(c, 2f), 0, 0)
            })
        }

        val trackW = dp(c, 50f)
        val trackH = dp(c, 28f)
        val thumbSz = dp(c, 22f)
        val thumbPad = dp(c, 3f)

        val trackBg = GradientDrawable().apply {
            cornerRadius = trackH / 2f
        }
        val thumbBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }
        val thumbView = View(c).apply {
            background = thumbBg
        }
        val switchBox = FrameLayout(c).apply {
            background = trackBg
            layoutParams = LinearLayout.LayoutParams(trackW, trackH)
        }
        val thumbLp = FrameLayout.LayoutParams(thumbSz, thumbSz, Gravity.CENTER_VERTICAL)
        switchBox.addView(thumbView, thumbLp)

        fun renderState() {
            if (checked) {
                trackBg.setColor(emerald(c))
                trackBg.setStroke(dp(c, 1f).coerceAtLeast(1), gold(c))
                thumbBg.setColor(gold(c))
                thumbLp.gravity = Gravity.CENTER_VERTICAL or Gravity.END
                thumbLp.marginStart = 0
                thumbLp.marginEnd = thumbPad
            } else {
                trackBg.setColor(tonal(c))
                trackBg.setStroke(dp(c, 1f).coerceAtLeast(1), line(c))
                thumbBg.setColor(sub(c))
                thumbLp.gravity = Gravity.CENTER_VERTICAL or Gravity.START
                thumbLp.marginStart = thumbPad
                thumbLp.marginEnd = 0
            }
            thumbView.layoutParams = thumbLp
            row.isSelected = checked
        }
        renderState()

        row.setOnClickListener {
            checked = !checked
            renderState()
            onChanged(checked)
        }
        row.addView(textCol)
        row.addView(switchBox)
        return row
    }

    fun showBottomSheetPicker(
        c: Context,
        title: String,
        items: List<String>,
        selectedIndex: Int = -1,
        onSelected: (Int) -> Unit
    ): Dialog {
        val dlg = Dialog(c)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val sheet = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            val r = dpf(c, 24f)
            background = GradientDrawable().apply {
                setColor(card(c))
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(dp(c, 1f).coerceAtLeast(1), line(c))
            }
            setPadding(dp(c, 18f), dp(c, 10f), dp(c, 18f), dp(c, 18f))
        }

        // Drag handle pill
        sheet.addView(View(c).apply {
            background = GradientDrawable().apply {
                setColor(line(c))
                cornerRadius = dpf(c, 3f)
            }
            layoutParams = LinearLayout.LayoutParams(dp(c, 40f), dp(c, 4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(c, 12f)
            }
        })

        sheet.addView(TextView(c).apply {
            text = title
            textSize = 17f
            applyFont(this, bold = true)
            setTextColor(text(c))
            setPadding(dp(c, 4f), dp(c, 2f), dp(c, 4f), dp(c, 12f))
        })

        val listCol = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        items.forEachIndexed { idx, label ->
            val isSel = idx == selectedIndex
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ripplePill(
                    c,
                    fillColor = if (isSel) tonal(c) else Color.TRANSPARENT,
                    strokeColor = if (isSel) emerald(c) else null,
                    radiusDp = 14f
                )
                setPadding(dp(c, 14f), dp(c, 12f), dp(c, 14f), dp(c, 12f))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(c, 4f)
                }
                setOnClickListener {
                    dlg.dismiss()
                    onSelected(idx)
                }
            }
            row.addView(TextView(c).apply {
                text = label
                textSize = 15f
                applyFont(this, bold = isSel)
                setTextColor(if (isSel) emerald(c) else text(c))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            if (isSel) {
                row.addView(TextView(c).apply {
                    text = "✓"
                    textSize = 15f
                    applyFont(this, bold = true)
                    setTextColor(gold(c))
                })
            }
            listCol.addView(row)
        }
        sheet.addView(ScrollView(c).apply {
            addView(listCol)
        }, LinearLayout.LayoutParams(-1, -2))

        dlg.setContentView(sheet)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dlg.show()
        return dlg
    }

    fun sahlAlertDialog(
        c: Context,
        title: String,
        message: String? = null,
        customView: View? = null,
        positiveLabel: String? = null,
        onPositive: (() -> Unit)? = null,
        neutralLabel: String? = null,
        onNeutral: (() -> Unit)? = null,
        negativeLabel: String? = null,
        onNegative: (() -> Unit)? = null,
        dangerPositive: Boolean = false
    ): Dialog {
        val dlg = Dialog(c)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val wrap = FrameLayout(c).apply {
            val m = dp(c, 20f)
            setPadding(m, m, m, m)
        }
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(card(c))
                cornerRadius = dpf(c, 22f)
                setStroke(dp(c, 1f).coerceAtLeast(1), line(c))
            }
            val p = dp(c, 20f)
            setPadding(p, p, p, dp(c, 16f))
        }
        box.addView(TextView(c).apply {
            text = title
            textSize = 18f
            applyFont(this, bold = true)
            setTextColor(text(c))
            setPadding(0, 0, 0, dp(c, 10f))
        })
        if (!message.isNullOrBlank()) {
            box.addView(TextView(c).apply {
                text = message
                textSize = 14.5f
                applyFont(this, bold = false)
                setTextColor(sub(c))
                setPadding(0, 0, 0, dp(c, 14f))
            })
        }
        if (customView != null) {
            box.addView(customView, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(c, 14f)
            })
        }

        val btnRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        if (negativeLabel != null) {
            btnRow.addView(pillButton(c, negativeLabel, filled = false, compact = true) {
                dlg.dismiss()
                onNegative?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(c, 8f) }
            })
        }
        if (neutralLabel != null) {
            btnRow.addView(pillButton(c, neutralLabel, filled = false, compact = true) {
                dlg.dismiss()
                onNeutral?.invoke()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(c, 8f) }
            })
        }
        if (positiveLabel != null) {
            btnRow.addView(pillButton(c, positiveLabel, filled = true, danger = dangerPositive, compact = true) {
                dlg.dismiss()
                onPositive?.invoke()
            })
        }
        if (btnRow.childCount > 0) {
            box.addView(btnRow)
        }
        wrap.addView(box, FrameLayout.LayoutParams(-1, -2))
        dlg.setContentView(wrap)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dlg.show()
        return dlg
    }
}
