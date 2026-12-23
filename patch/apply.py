#!/usr/bin/env python3
"""Накладывает минималистичный интерфейс на порт Ladybird: apply.py <каталог движка>."""

import re
import sys
from pathlib import Path

from prune import prune

ROOT = Path(sys.argv[1])
MAIN = ROOT / "UI/Android/src/main"
ACTIVITY = MAIN / "java/org/serenityos/ladybird/LadybirdActivity.kt"
KOTLIN = Path(__file__).with_name("kotlin")


def replace(path, old, new, count=1):
    text = path.read_text()
    found = text.count(old)
    if found != count:
        sys.exit(f"{path.name}: ожидалось {count} совпадений, найдено {found}: {old!r}")
    path.write_text(text.replace(old, new))


def cut(path, start, end, new):
    """Заменяет кусок от start до end (end остаётся)."""
    text = path.read_text()
    a, b = text.find(start), text.find(end)
    if a < 0 or b < a:
        sys.exit(f"{path.name}: не найден блок {start!r}")
    path.write_text(text[:a] + new + text[b:])


# --- Название и идентификатор ---
for strings in MAIN.glob("res/values*/strings.xml"):
    text = strings.read_text()
    text = re.sub(r'(<string name="app_name"[^>]*>)[^<]*<', r"\1Браузер<", text)
    text = re.sub(r'(<string name="app_label"[^>]*>)[^<]*<', r"\1Браузер<", text)
    strings.write_text(text)

replace(ROOT / "UI/Android/build.gradle.kts",
        'applicationId = "org.unllock.ladybird"', 'applicationId = "io.github.frosyan.browser"')

# --- Спокойные цвета панели вместо фирменного индиго ---
COLORS = {"toolbar_bg": "@color/page_bg", "chrome_fg": "@color/text_primary",
          "chrome_hint": "@color/text_secondary", "chrome_omnibox": "@color/subtle_bg",
          "chrome_omnibox_focused": "@color/subtle_bg", "chrome_focus_ring": "@color/border",
          "chrome_progress": "@color/accent"}
for colors in MAIN.glob("res/values*/colors.xml"):
    text = colors.read_text()
    for name, value in COLORS.items():
        text = re.sub(rf'(<color name="{name}">)[^<]*<', rf"\g<1>{value}<", text)
    colors.write_text(text)

# --- Панель снизу ---
layout = MAIN / "res/layout/activity_main.xml"
text = layout.read_text()
start = text.index("        <!-- Extends under the status bar")
middle = text.index('        <FrameLayout\n            android:id="@+id/content"')
end = text.index("    </LinearLayout>\n\n    <include\n        android:id=\"@+id/tab_switcher\"")
toolbar, content = text[start:middle], text[middle:end]
toolbar = toolbar.replace('android:layout_gravity="bottom"', 'android:layout_gravity="top"')
layout.write_text(text[:start] + content + "\n" + toolbar + text[end:])

replace(layout, 'android:id="@+id/security_icon"\n',
        'android:id="@+id/security_icon"\n                        android:visibility="gone"\n')
replace(layout, 'android:paddingStart="2dp"\n', 'android:paddingStart="16dp"\n')
replace(layout, 'android:id="@+id/new_tab_button"\n',
        'android:id="@+id/new_tab_button"\n                    android:visibility="gone"\n')

# --- Пустая новая вкладка ---
(MAIN / "res/layout/view_new_tab_page.xml").write_text("""<?xml version="1.0" encoding="utf-8"?>
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="@color/page_bg">

    <View
        android:id="@+id/ntp_search"
        android:layout_width="match_parent"
        android:layout_height="match_parent" />

    <TextView
        android:id="@+id/ntp_tiles_label"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:visibility="gone" />

    <GridLayout
        android:id="@+id/ntp_tiles"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:visibility="gone" />
</FrameLayout>
""")

A = ACTIVITY

# Отступ под статус-бар теперь у страницы, а не у панели.
replace(A, "binding.toolbarContainer.setPadding(0, bars.top, 0, 0)",
        "binding.content.setPadding(0, if (fullscreenTab != null) 0 else bars.top, 0, 0)")
replace(A, "themeColor != null -> {", "themeColor != null && customTab != null -> {")
replace(A, "isAppearanceLightStatusBars = if (switcherVisible) !isNight else lightBars",
        "isAppearanceLightStatusBars = !isNight")

# Никаких плиток на новой вкладке и кнопки «+» в панели (она есть в списке вкладок).
replace(A, "val entries = store.mostVisited(8)", "val entries = emptyList<HistoryEntry>()")
replace(A, "binding.newTabButton.isVisible = !editing && activeTab?.let { it.webApp == null && it.customTab == null } == true",
        "binding.newTabButton.isVisible = false")
replace(A, "binding.newTabButton.isVisible = !hasOwnBar && !isEditingUrl", "binding.newTabButton.isVisible = false")
replace(A, "switcher.switcherSegments.isVisible = group == null", "switcher.switcherSegments.isVisible = false")

# Без инкогнито: вернуться из него без переключателя было бы нельзя.
replace(A, """            item(R.drawable.ic_incognito, getString(R.string.ctx_open_incognito)) {
                createTab(url, activate = true, incognito = true)
            }
""", "")
replace(A, "        IncognitoTabs.addShortcuts(this)\n", "")

# Без вопросов «сделать браузером по умолчанию» и сообщения о переименовании.
cut(A, "        reportDefaultBrowserStatus()\n        // Someone who updates",
    "    override fun onNewIntent(intent: Intent) {",
    "        reportDefaultBrowserStatus()\n    }\n\n")

# Поиск только через noai.duckduckgo.com.
replace(A, "WebViewImplementation.sanitizeURL(link ?: text.trim().take(MAX_SHARED_SEARCH_LENGTH), store.searchEngine)",
        "Search.resolve(link ?: text.trim().take(MAX_SHARED_SEARCH_LENGTH))")
replace(A, "WebViewImplementation.sanitizeURL(text, store.searchEngine)", "Search.resolve(text)")
replace(A, "WebViewImplementation.searchURL(query, store.searchEngine)", "Search.url(query)")
replace(A, "WebViewImplementation.searchURL(text.take(500), store.searchEngine)", "Search.url(text.take(500))")
replace(A, "getString(R.string.search_with, store.searchEngine)", "getString(R.string.search_with, Search.NAME)", 2)

# Куки, адблок.
replace(A, "        setDarkMode(isNight)\n        // The volume keys",
        "        setDarkMode(isNight)\n        applyFixedSettings()\n        // The volume keys")

# Меню: история и удаление данных.
cut(A, "    private fun showMenu() {", "    /**\n     * Shows the menu over its button.",
    (KOTLIN / "Menu.kt.part").read_text() + "\n")
replace(A, "}, { refresh -> showClearBrowsingData(onCleared = refresh) })",
        "}, { refresh -> showDeleteData(refresh) })")
replace(A, "showListScreen(getString(R.string.history), getString(R.string.clear_data),",
        'showListScreen(getString(R.string.history), "Удалить данные",')

(ACTIVITY.parent / "Search.kt").write_text((KOTLIN / "Search.kt").read_text())

# --- Удаление данных одного сайта (в движке такой операции нет) ---
# Идёт через уже существующее сообщение о разрешениях сайта, чтобы не менять протокол и JNI.
operations = ROOT / "Services/Hub/OperationsAndroid.cpp"
replace(operations, "#include <LibURL/Parser.h>\n", """#include <LibURL/Parser.h>
#include <LibURL/Site.h>
#include <LibWebCommon/StorageAPI/StorageKey.h>
#include <LibWebView/CookieJar.h>
#include <LibWebView/FileSystemStore.h>
#include <LibWebView/IndexedDBRegistry.h>
#include <LibWebView/ServiceWorkerRegistry.h>
#include <LibWebView/StorageJar.h>
""")
replace(operations, "void hub_set_site_permission_decision(Arguments::SetSitePermissionDecision& arguments)\n",
        (KOTLIN / "clear_site.cpp.part").read_text() +
        "\nvoid hub_set_site_permission_decision(Arguments::SetSitePermissionDecision& arguments)\n")
replace(operations, """    auto url = URL::Parser::basic_parse(origin);
    auto name = Web::Permissions::permission_name_from_string(permission);""",
        """    auto url = URL::Parser::basic_parse(origin);
    if (url.has_value() && permission == "clear-site-data"sv) {
        clear_data_of_site(*url);
        return;
    }
    auto name = Web::Permissions::permission_name_from_string(permission);""")

# --- Загрузки: в списке видны и идущие, крестик их отменяет ---
replace(A, "    private fun onDownloadChanged(",
        """    private class HubDownload(val url: String, val name: String, val downloaded: Long, val total: Long, val paused: Boolean)

    /** Файлы, которые сейчас качает сам движок: DownloadManager о них не знает. */
    private val activeHubDownloads = LinkedHashMap<Long, HubDownload>()

    private fun onDownloadChanged(""")
replace(A, "        if (status != 1)\n            hubDownloadsPausedByError.remove(id)\n",
        """        if (status == 0 || status == 1)
            activeHubDownloads[id] = HubDownload(url, File(destination).name, downloaded, total, status == 1)
        else
            activeHubDownloads.remove(id)
        if (status != 1)
            hubDownloadsPausedByError.remove(id)
""")
replace(A, "            downloads.entries.map { entry ->\n",
        """            activeHubDownloads.map { (id, d) ->
                val done = Downloads.formatBytes(d.downloaded)
                val size = if (d.total > 0) getString(R.string.download_progress, done, Downloads.formatBytes(d.total)) else done
                ListEntry(
                    title = d.name,
                    url = d.url,
                    subtitle = if (d.paused) "Пауза, нажми чтобы продолжить · $size" else size,
                    icon = R.drawable.ic_file,
                    progress = if (d.total > 0) d.downloaded.toFloat() / d.total else -1f,
                    onOpen = { if (d.paused) nativeResumeDownload(id) },
                ) {
                    nativeCancelDownload(id)
                    activeHubDownloads.remove(id)
                }
            } + downloads.entries.map { entry ->
""")
# Незаконченную загрузку крестик отменяет сразу, готовый файл удаляет после вопроса.
replace(A, "removeConfirmation = getString(R.string.delete_file_title, entry.fileName),",
        "removeConfirmation = if (status == null || status.state == Downloads.State.Done)\n"
        "                        getString(R.string.delete_file_title, entry.fileName) else null,")
replace(A, "        val count = downloads.entries.size\n", "        val count = downloads.entries.size + activeHubDownloads.size\n")
replace(A, "                downloads.deleteAll()\n",
        "                activeHubDownloads.keys.forEach { nativeCancelDownload(it) }\n"
        "                activeHubDownloads.clear()\n"
        "                downloads.deleteAll()\n")
replace(A, "    private external fun nativeResumeDownload(id: Long)\n",
        "    private external fun nativeResumeDownload(id: Long)\n    private external fun nativeCancelDownload(id: Long)\n")

jni = MAIN / "cpp/LadybirdActivity.cpp"
replace(jni, """extern "C" JNIEXPORT void JNICALL
Java_org_serenityos_ladybird_LadybirdActivity_nativeResumeDownload(""",
        """extern "C" JNIEXPORT void JNICALL Java_org_serenityos_ladybird_LadybirdActivity_nativeCancelDownload(JNIEnv*, jobject, jlong);
extern "C" JNIEXPORT void JNICALL
Java_org_serenityos_ladybird_LadybirdActivity_nativeCancelDownload(JNIEnv*, jobject, jlong id)
{
    if (s_hub_connection)
        s_hub_connection->async_cancel_download(static_cast<u64>(id));
}

extern "C" JNIEXPORT void JNICALL
Java_org_serenityos_ladybird_LadybirdActivity_nativeResumeDownload(""")

# --- Мёртвый код ---
# Кнопка меню в списке вкладок скрыта, а она вела в настройки, инкогнито и прочее.
cut(A, "        switcher.switcherMenu.setOnClickListener", "        ItemTouchHelper(SwitcherTouchCallback())", "")
switcher = MAIN / "res/layout/view_tab_switcher.xml"
text, n = re.subn(r'\n        <ImageButton\n            android:id="@\+id/switcher_menu".*?/>\n', "", switcher.read_text(), flags=re.S)
if n != 1:
    sys.exit("view_tab_switcher.xml: не найдена кнопка меню")
switcher.write_text(text)
prune(MAIN)

print("Изменения наложены")
