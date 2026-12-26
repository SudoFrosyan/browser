package org.serenityos.ladybird

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.WindowInsetsController

/**
 * Основа экранов меню: список с заголовком. Движок живёт в LadybirdActivity под ними, поэтому без неё
 * (Android пересоздал процесс) экран сразу закрывается.
 */
abstract class ScreenActivity : Activity() {
    protected abstract val heading: String
    protected open val footer: String? = null
    /** Как часто перечитывать список; 0 — только после действий. */
    protected open val refreshMillis: Long = 0

    private var list: ListView? = null
    private var visible = false

    protected lateinit var browser: LadybirdActivity
        private set

    protected abstract fun rows(): List<Row>
    protected open fun onFooter() {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val running = LadybirdActivity.current
        if (running == null) {
            finish()
            return
        }
        browser = running
        val view = listView(heading, ::rows, footer, ::onFooter)
        list = view
        window.setDecorFitsSystemWindows(false)
        setContentView(view.root)
        val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (isNight) 0 else bars, bars)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        val view = list ?: return
        view.fill()
        if (refreshMillis > 0)
            refreshEvery(view, refreshMillis) { visible }
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    protected fun redraw() {
        list?.fill()
    }

    protected fun confirm(question: String, button: String = "Удалить", action: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(question)
            .setPositiveButton(button) { _, _ -> action() }
            .setNegativeButton("Отмена", null)
            .show()
    }

    protected fun toggle(title: String, on: Boolean, about: String, change: () -> Unit) =
        Row("$title: ${if (on) "вкл" else "выкл"}", about, open = {
            change()
            redraw()
        }, remove = null)
}
