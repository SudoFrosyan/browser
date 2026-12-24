package org.serenityos.ladybird

import android.net.Uri

/** Единственный поиск: noai.duckduckgo.com. */
object Search {
    private const val ENGINE = "DuckDuckGo"
    private const val TEMPLATE = "https://noai.duckduckgo.com/?ia=web&q=%s"

    fun url(query: String): String = TEMPLATE.replace("%s", Uri.encode(query))

    /** Адрес остаётся адресом, всё остальное уходит в поиск. */
    fun resolve(text: String): String? {
        val input = text.trim()
        if (input.isEmpty())
            return null
        val sanitized = WebViewImplementation.sanitizeURL(input, ENGINE) ?: return url(input)
        return if (sanitized == WebViewImplementation.searchURL(input, ENGINE)) url(input) else sanitized
    }
}
