package org.serenityos.ladybird

import android.text.format.DateUtils

class HistoryActivity : ScreenActivity() {
    override val heading = "История"
    override val footer = "Очистить историю"

    override fun onFooter() = confirm("Очистить всю историю?") {
        browser.store.forget { true }
        redraw()
    }

    override fun rows(): List<Row> = browser.store.history.map { visit ->
        Row(
            visit.title.ifBlank { visit.url },
            "${Store.siteOf(visit.url).orEmpty()} · ${DateUtils.getRelativeTimeSpanString(visit.time)}",
            open = {
                browser.openHere(visit.url)
                finish()
            },
            remove = { browser.store.forget { it === visit } },
        )
    }
}
