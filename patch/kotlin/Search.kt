package org.serenityos.ladybird

import android.net.Uri

/** Единственный поиск: noai.duckduckgo.com. */
object Search {
    const val NAME = "DuckDuckGo"
    private const val TEMPLATE = "https://noai.duckduckgo.com/?ia=web&q=%s"

    fun url(query: String): String = TEMPLATE.replace("%s", Uri.encode(query))

    /** Адрес остаётся адресом, всё остальное уходит в поиск. */
    fun resolve(text: String): String? {
        val input = text.trim()
        if (input.isEmpty())
            return null
        val sanitized = WebViewImplementation.sanitizeURL(input, NAME) ?: return url(input)
        return if (sanitized == WebViewImplementation.searchURL(input, NAME)) url(input) else sanitized
    }
}
