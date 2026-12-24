package org.serenityos.ladybird

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Visit(val url: String, val title: String, val time: Long)

class SavedTab(val url: String, val title: String)

/** История и открытые вкладки в JSON-файлах приватного каталога приложения. */
class Store(context: Context) {
    private val dir = context.filesDir
    val history = mutableListOf<Visit>()

    init {
        for (o in read("history.json"))
            history.add(Visit(o.optString("url"), o.optString("title"), o.optLong("time")))
    }

    fun visit(url: String, title: String) {
        if (!isWeb(url))
            return
        history.removeAll { it.url == url }
        history.add(0, Visit(url, title, System.currentTimeMillis()))
        while (history.size > MAX_HISTORY)
            history.removeAt(history.size - 1)
        saveHistory()
    }

    fun forget(matches: (Visit) -> Boolean) {
        if (history.removeAll(matches))
            saveHistory()
    }

    fun loadTabs(): Pair<List<SavedTab>, Int> {
        var active = 0
        val tabs = read("tabs.json").mapIndexed { index, o ->
            if (o.optBoolean("active"))
                active = index
            SavedTab(o.optString("url"), o.optString("title"))
        }
        return Pair(tabs, active)
    }

    fun saveTabs(tabs: List<SavedTab>, active: Int) {
        write("tabs.json", tabs.mapIndexed { index, tab ->
            JSONObject().put("url", tab.url).put("title", tab.title).put("active", index == active)
        })
    }

    private fun saveHistory() {
        write("history.json", history.map { JSONObject().put("url", it.url).put("title", it.title).put("time", it.time) })
    }

    private fun read(name: String): List<JSONObject> = try {
        val array = JSONArray(File(dir, name).readText())
        (0 until array.length()).map { array.getJSONObject(it) }
    } catch (e: Exception) {
        emptyList()
    }

    private fun write(name: String, items: List<JSONObject>) {
        val array = JSONArray()
        items.forEach { array.put(it) }
        val temporary = File(dir, "$name.tmp")
        temporary.writeText(array.toString())
        temporary.renameTo(File(dir, name))
    }

    companion object {
        private const val MAX_HISTORY = 2000

        fun isWeb(url: String): Boolean = url.startsWith("http://") || url.startsWith("https://")

        /** Сайт адреса без www, или null, если это не веб-страница. */
        fun siteOf(url: String): String? =
            if (isWeb(url)) Uri.parse(url).host?.lowercase()?.removePrefix("www.") else null
    }
}
