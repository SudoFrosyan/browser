package org.serenityos.ladybird

import android.app.Activity
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Цвета светлой и тёмной темы. */
class Palette(val dark: Boolean) {
    val background = if (dark) 0xff111113.toInt() else 0xffffffff.toInt()
    val field = if (dark) 0xff232327.toInt() else 0xfff0f0f3.toInt()
    val text = if (dark) 0xffececef.toInt() else 0xff111113.toInt()
    val muted = if (dark) 0xff94949c.toInt() else 0xff6b6b73.toInt()
}

val Activity.isNight: Boolean
    get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

fun Activity.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

fun Activity.rounded(fill: Int, radius: Int, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(fill)
    if (stroke != null)
        setStroke(dp(2), stroke)
}

fun Activity.label(value: String, size: Float, color: Int): TextView = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(color)
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

/** Квадратная кнопка с одним символом. */
fun Activity.symbol(value: String, palette: Palette, action: () -> Unit): TextView = label(value, 20f, palette.text).apply {
    gravity = Gravity.CENTER
    minWidth = dp(44)
    minHeight = dp(44)
    isClickable = true
    setOnClickListener { action() }
}

class Row(
    val title: String,
    val subtitle: String,
    val open: () -> Unit,
    /** Крестик справа; без него, если null. */
    val remove: (() -> Unit)?,
)

/** Заголовок, прокручиваемый список и кнопка внизу. [fill] перечитывает строки. */
class ListView(val root: View, val fill: () -> Unit)

fun Activity.listView(title: String, rows: () -> List<Row>, footer: String? = null, onFooter: (() -> Unit)? = null): ListView {
    val palette = Palette(isNight)
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(palette.background)
    }
    root.setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        WindowInsets.CONSUMED
    }
    root.addView(label(title, 20f, palette.text).apply { setPadding(dp(20), dp(16), dp(20), dp(12)) })
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

    fun fill() {
        list.removeAllViews()
        val items = rows()
        if (items.isEmpty())
            list.addView(label("Пусто", 15f, palette.muted).apply { setPadding(dp(20), dp(12), dp(20), dp(12)) })
        for (item in items) {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(8), dp(8), dp(8))
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                setOnClickListener { item.open() }
                addView(label(item.title, 16f, palette.text))
                if (item.subtitle.isNotEmpty())
                    addView(label(item.subtitle, 13f, palette.muted).apply { maxLines = 3 })
            }
            line.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val remove = item.remove
            if (remove != null)
                line.addView(symbol("✕", palette) {
                    remove()
                    fill()
                })
            list.addView(line)
        }
    }
    fill()

    if (footer != null && onFooter != null) {
        val button = label(footer, 16f, palette.text).apply {
            gravity = Gravity.CENTER
            background = rounded(palette.field, 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            setOnClickListener { onFooter() }
        }
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.setMargins(dp(16), dp(8), dp(16), dp(12))
        root.addView(button, params)
    }

    return ListView(root, ::fill)
}

/** Список поверх браузера: вкладки и расширения. Если задан [refreshMillis], перечитывается по таймеру. */
fun Activity.listScreen(
    title: String,
    rows: () -> List<Row>,
    footer: String? = null,
    onFooter: (() -> Unit)? = null,
    refreshMillis: Long = 0,
): Dialog {
    val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_DayNight)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val list = listView(title, rows, footer, onFooter)
    dialog.setContentView(list.root)
    dialog.window?.setDecorFitsSystemWindows(false)
    if (refreshMillis > 0)
        dialog.setOnShowListener { refreshEvery(list, refreshMillis) { dialog.isShowing } }
    dialog.show()
    return dialog
}

fun refreshEvery(list: ListView, millis: Long, visible: () -> Boolean) {
    list.root.postDelayed({
        if (visible()) {
            list.fill()
            refreshEvery(list, millis, visible)
        }
    }, millis)
}
