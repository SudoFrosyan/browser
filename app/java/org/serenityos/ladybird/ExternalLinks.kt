package org.serenityos.ladybird

import android.content.Intent
import android.net.Uri
import android.widget.Toast

class ExternalLinks(private val browser: LadybirdActivity) {
    private val handlers = HashMap<Long, Intent>()
    private var nextHandler = 1L

    fun resolve(url: String): Long {
        val intent = intentFor(url) ?: return -1
        handlers[nextHandler] = intent
        return nextHandler++
    }

    fun launch(handler: Long, url: String): Boolean {
        val intent = handlers[handler] ?: intentFor(url) ?: return false
        return start(intent)
    }

    fun release(handler: Long) {
        handlers.remove(handler)
    }

    fun openOutside(url: String) {
        start(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(url)), null))
    }

    private fun start(intent: Intent): Boolean {
        val started = runCatching { browser.startActivity(intent) }.isSuccess
        if (!started)
            Toast.makeText(browser, "Нечем открыть ссылку", Toast.LENGTH_SHORT).show()
        return started
    }

    private fun intentFor(url: String): Intent? {
        val scheme = Uri.parse(url).scheme?.lowercase() ?: return null
        if (scheme in setOf("http", "https", "file", "content", "data", "javascript", "about"))
            return null
        val intent = if (scheme == "intent")
            runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return null
        else
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        return intent
    }
}
