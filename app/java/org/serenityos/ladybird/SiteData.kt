package org.serenityos.ladybird

import android.app.AlertDialog
import android.net.Uri
import android.widget.Toast

class SiteData(private val browser: LadybirdActivity) {
    fun ask() {
        AlertDialog.Builder(browser)
            .setTitle("Удалить данные")
            .setItems(arrayOf("Текущего сайта", "Выбрать сайт", "Вообще все")) { _, which ->
                when (which) {
                    0 -> {
                        val site = browser.activeTab?.let { Store.siteOf(it.url) }
                        if (site == null)
                            Toast.makeText(browser, "Сайт не открыт", Toast.LENGTH_SHORT).show()
                        else
                            confirm("Удалить данные $site?") { deleteSite(site) }
                    }
                    1 -> chooseSite()
                    else -> confirm("Удалить всё: куки, данные сайтов, кэш и историю?") { deleteEverything() }
                }
            }
            .show()
    }

    private fun knownUrls(): List<String> = browser.store.history.map { it.url } + browser.openTabs.map { it.url }

    private fun chooseSite() {
        val sites = knownUrls().mapNotNull { Store.siteOf(it) }.distinct().sorted()
        if (sites.isEmpty()) {
            Toast.makeText(browser, "Список сайтов пуст", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(browser)
            .setTitle("Выбрать сайт")
            .setItems(sites.toTypedArray()) { _, i -> confirm("Удалить данные ${sites[i]}?") { deleteSite(sites[i]) } }
            .show()
    }

    private fun deleteSite(site: String) {
        fun matches(url: String): Boolean {
            val other = Store.siteOf(url) ?: return false
            return other == site || other.endsWith(".$site")
        }
        val origins = mutableSetOf("https://$site", "https://www.$site", "http://$site", "http://www.$site")
        knownUrls().filter { matches(it) }.forEach {
            val uri = Uri.parse(it)
            origins.add("${uri.scheme}://${uri.encodedAuthority}")
        }
        origins.forEach { browser.setSitePermission(it, "clear-site-data", "") }
        browser.sitePermissionDecisions().filter { Store.siteOf(it.origin) == site }
            .forEach { browser.setSitePermission(it.origin, it.permission, "") }
        browser.store.forget { matches(it.url) }
        browser.openTabs.filter { matches(it.url) }.forEach { it.view?.impl?.reload() }
    }

    fun deleteAllExcept(kept: List<String>) {
        fun isKept(site: String) = kept.any { site == it || site.endsWith(".$it") || it.endsWith(".$site") }
        val (saved, index) = browser.store.loadTabs()
        val urls = browser.store.history.map { it.url } + saved.map { it.url }
        urls.mapNotNull { Store.siteOf(it) }.distinct().filterNot(::isKept).forEach { deleteSite(it) }
        browser.clearCookiesExcept(kept)
        browser.clearCache()
        browser.sitePermissionDecisions().filter { Store.siteOf(it.origin)?.let(::isKept) != true }
            .forEach { browser.setSitePermission(it.origin, it.permission, "") }
        browser.store.forget { Store.siteOf(it.url)?.let(::isKept) != true }
        val tabs = saved.filter { tab -> Store.siteOf(tab.url)?.let(::isKept) == true }
        browser.store.saveTabs(tabs, tabs.indexOf(saved.getOrNull(index)))
    }

    private fun deleteEverything() {
        browser.clearBrowsingData()
        browser.sitePermissionDecisions().forEach { browser.setSitePermission(it.origin, it.permission, "") }
        browser.store.forget { true }
        browser.activeTab?.view?.impl?.reload()
    }

    private fun confirm(question: String, action: () -> Unit) {
        AlertDialog.Builder(browser)
            .setTitle(question)
            .setPositiveButton("Удалить") { _, _ -> action() }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
