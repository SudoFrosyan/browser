package org.serenityos.ladybird

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.Toast

/** То, что просит страница: диалоги, списки, выбор файлов и меню по долгому нажатию. */
class PageDialogs(private val browser: LadybirdActivity) {
    private var filePickerTab: Tab? = null

    fun contextMenu(tab: Tab, kind: Int, url: String?) {
        val view = tab.view ?: return
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (kind == WebViewImplementation.CONTEXT_MENU_EDITABLE) {
            items.add("Вставить" to { view.impl.paste() })
            val selected = url
            if (!selected.isNullOrEmpty())
                items.add("Копировать" to { browser.copyText(selected) })
            items.add("Выделить всё" to { view.impl.selectAll() })
            if (view.autofill.canRequest)
                items.add("Автозаполнение" to { view.autofill.request() })
        } else if (url != null && kind != WebViewImplementation.CONTEXT_MENU_PAGE) {
            items.add("Открыть в новой вкладке" to { browser.openInNewTab(url, tab) })
            items.add("Открыть в приватной" to { browser.openInNewTab(url, tab, true) })
            items.add("Открыть в другом приложении" to { browser.links.openOutside(url) })
            items.add("Скачать" to { askDownload(url, "", "", tab.url) })
            items.add("Копировать ссылку" to { browser.copyText(url) })
            items.add("Поделиться" to {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                browser.startActivity(Intent.createChooser(send, null))
            })
        } else {
            return
        }
        AlertDialog.Builder(browser)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun askDownload(url: String, disposition: String, mimeType: String, referrer: String) {
        val name = Downloads.fileName(url, disposition, mimeType)
        AlertDialog.Builder(browser)
            .setTitle("Скачать $name?")
            .setPositiveButton("Скачать") { _, _ ->
                try {
                    browser.downloads.start(url, name, mimeType, WebViewImplementation.userAgent(true), referrer)
                    Toast.makeText(browser, "Загрузка началась", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(browser, "Не удалось скачать: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // Движок ждёт ответа на каждый диалог. Диалоги фоновых вкладок закрываются сразу, чтобы одна
    // страница не могла выдать свой диалог за диалог другой.

    fun pageAlert(tab: Tab, message: String) {
        if (!browser.isActive(tab)) {
            tab.view?.impl?.alertClosed()
            return
        }
        AlertDialog.Builder(browser)
            .setTitle(Store.siteOf(tab.url))
            .setMessage(message)
            .setPositiveButton("OK", null)
            .setOnDismissListener { tab.view?.impl?.alertClosed() }
            .show()
    }

    fun pageConfirm(tab: Tab, message: String) {
        if (!browser.isActive(tab)) {
            tab.view?.impl?.confirmClosed(false)
            return
        }
        var accepted = false
        AlertDialog.Builder(browser)
            .setTitle(Store.siteOf(tab.url))
            .setMessage(message)
            .setPositiveButton("OK") { _, _ -> accepted = true }
            .setNegativeButton("Отмена", null)
            .setOnDismissListener { tab.view?.impl?.confirmClosed(accepted) }
            .show()
    }

    fun pagePrompt(tab: Tab, message: String, default: String) {
        if (!browser.isActive(tab)) {
            tab.view?.impl?.promptClosed(null)
            return
        }
        askText(message, default) { tab.view?.impl?.promptClosed(it) }
    }

    private fun askText(title: String, initial: String, answer: (String?) -> Unit) {
        val input = EditText(browser).apply { setText(initial) }
        var result: String? = null
        AlertDialog.Builder(browser)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("OK") { _, _ -> result = input.text.toString() }
            .setNegativeButton("Отмена", null)
            .setOnDismissListener { answer(result) }
            .show()
    }

    fun pageSelect(tab: Tab, labels: Array<String>, ids: IntArray, enabled: BooleanArray, selectedIndex: Int) {
        var chosen = -1
        AlertDialog.Builder(browser)
            .setSingleChoiceItems(labels, selectedIndex) { dialog, which ->
                if (enabled[which]) {
                    chosen = ids[which]
                    dialog.dismiss()
                }
            }
            .setOnDismissListener { tab.view?.impl?.selectDropdownClosed(chosen) }
            .show()
    }

    fun pageColor(tab: Tab, color: Int) {
        askText("Цвет (#RRGGBB)", "#%06x".format(color and 0xffffff)) { text ->
            val picked = text?.let { runCatching { android.graphics.Color.parseColor(it.trim()) }.getOrNull() }
            tab.view?.impl?.colorPickerClosed(picked)
        }
    }

    fun pageDate(tab: Tab, type: String, value: String) {
        if (type != "date") {
            askText("Значение поля ($type)", value) { tab.view?.impl?.datePickerClosed(it) }
            return
        }
        val initial = runCatching { java.time.LocalDate.parse(value) }.getOrDefault(java.time.LocalDate.now())
        var picked: String? = null
        val dialog = DatePickerDialog(browser, { _, year, month, day ->
            picked = "%04d-%02d-%02d".format(java.util.Locale.ROOT, year, month + 1, day)
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
        dialog.setOnDismissListener { tab.view?.impl?.datePickerClosed(picked) }
        dialog.show()
    }

    fun pageFiles(tab: Tab, types: Array<String>, multiple: Boolean) {
        if (filePickerTab != null) {
            tab.view?.impl?.filePickerClosed(emptyArray(), IntArray(0))
            return
        }
        val mimeTypes = types.map {
            if (it.startsWith(".")) MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.drop(1).lowercase()) ?: "*/*" else it
        }.distinct()
        val intent = Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
        intent.type = if (mimeTypes.size == 1) mimeTypes[0] else "*/*"
        if (mimeTypes.size > 1)
            intent.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
        filePickerTab = tab
        try {
            browser.startActivityForResult(intent, PICK_FILES)
        } catch (e: ActivityNotFoundException) {
            filePickerTab = null
            tab.view?.impl?.filePickerClosed(emptyArray(), IntArray(0))
        }
    }

    fun onFilesPicked(resultCode: Int, data: Intent?) {
        val tab = filePickerTab ?: return
        filePickerTab = null
        val uris = mutableListOf<Uri>()
        if (resultCode == Activity.RESULT_OK && data != null) {
            val clip = data.clipData
            if (clip != null)
                (0 until clip.itemCount).mapNotNullTo(uris) { clip.getItemAt(it).uri }
            else
                data.data?.let { uris.add(it) }
        }
        val names = mutableListOf<String>()
        val descriptors = mutableListOf<Int>()
        for (uri in uris) {
            val descriptor = runCatching { browser.contentResolver.openFileDescriptor(uri, "r")?.detachFd() }.getOrNull() ?: continue
            names.add(fileNameOf(uri))
            descriptors.add(descriptor)
        }
        val impl = tab.view?.impl
        if (impl == null)
            descriptors.forEach { ParcelFileDescriptor.adoptFd(it).close() }
        else
            impl.filePickerClosed(names.toTypedArray(), descriptors.toIntArray())
    }

    private fun fileNameOf(uri: Uri): String {
        val name = runCatching {
            browser.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        return name ?: "file"
    }

    companion object {
        const val PICK_FILES = 1
    }
}
