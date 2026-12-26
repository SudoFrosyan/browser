package org.serenityos.ladybird

import android.app.Activity
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class FindBar(private val activity: Activity, private val page: () -> WebViewImplementation?) {
    private val palette = Palette(activity.isNight)
    private val count: TextView = activity.label("", 13f, palette.muted)
    private val field = EditText(activity)

    val view = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(10), activity.dp(6), activity.dp(4), activity.dp(8))
        visibility = View.GONE
    }

    val isOpen: Boolean get() = view.visibility == View.VISIBLE

    init {
        field.apply {
            hint = "Найти на странице"
            textSize = 16f
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            background = activity.rounded(palette.field, 22)
            setPadding(activity.dp(18), 0, activity.dp(18), 0)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (!isOpen)
                        return
                    page()?.findInPage(s?.toString().orEmpty())
                    if (s.isNullOrEmpty())
                        this@FindBar.count.text = ""
                }
            })
            setOnEditorActionListener { _, _, _ ->
                page()?.findInPageNext()
                true
            }
        }
        view.addView(field, LinearLayout.LayoutParams(0, activity.dp(44), 1f))
        view.addView(count.apply { setPadding(activity.dp(8), 0, 0, 0) })
        view.addView(activity.symbol("↑", palette) { page()?.findInPagePrevious() })
        view.addView(activity.symbol("↓", palette) { page()?.findInPageNext() })
        view.addView(activity.symbol("✕", palette) { close() })
    }

    fun open() {
        view.visibility = View.VISIBLE
        field.setText("")
        count.text = ""
        field.requestFocus()
        field.post { keyboard().showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) }
    }

    fun close() {
        if (!isOpen)
            return
        view.visibility = View.GONE
        page()?.findInPage("")
        keyboard().hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
        onClose()
    }

    var onClose: () -> Unit = {}

    fun result(current: Int, total: Int) {
        count.text = when {
            field.text.isEmpty() -> ""
            total == 0 -> "0/0"
            total < 0 -> "${current + 1}"
            else -> "${current + 1}/$total"
        }
    }

    private fun keyboard() = activity.getSystemService(InputMethodManager::class.java)
}
