package org.serenityos.ladybird

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Куки по сайтам: посмотреть, изменить, удалить, сохранить в файл и загрузить из файла. */
class CookiesActivity : ScreenActivity() {
    override val heading = "Куки"
    override val footer = "Экспорт и импорт"

    private var cookies = emptyList<JSONObject>()
    /** Открытый сайт; null — список сайтов. */
    private var site: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isFinishing)
            reload()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (site == null) {
            finish()
        } else {
            site = null
            redraw()
        }
    }

    private fun domainOf(cookie: JSONObject) = cookie.optString("domain").removePrefix(".")

    override fun rows(): List<Row> {
        val open = site ?: return cookies.groupBy { domainOf(it) }.toSortedMap().map { (domain, list) ->
            Row(domain, "Куки: ${list.size}", open = {
                site = domain
                redraw()
            }, remove = { confirm("Удалить куки $domain?") { delete(list) } })
        }
        val back = Row("← Все сайты", open, open = {
            site = null
            redraw()
        }, remove = null)
        return listOf(back) + cookies.filter { domainOf(it) == open }.sortedBy { it.optString("name") }.map { cookie ->
            Row(cookie.optString("name"), cookie.optString("value").take(200), open = { edit(cookie) },
                remove = { delete(listOf(cookie)) })
        }
    }

    private fun edit(cookie: JSONObject) {
        val input = EditText(this).apply { setText(cookie.optString("value")) }
        AlertDialog.Builder(this)
            .setTitle(cookie.optString("name"))
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                send(listOf(JSONObject(cookie.toString()).put("value", input.text.toString())))
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Кука с прошедшим сроком удаляется. */
    private fun delete(list: List<JSONObject>) =
        send(list.map { JSONObject(it.toString()).put("expirationDate", 0) })

    private fun send(list: List<JSONObject>) {
        val array = JSONArray()
        list.forEach { array.put(it) }
        upload(array.toString())
    }

    private fun upload(json: String) {
        // Движок читает файл не сразу, поэтому у каждой отправки свой; читает он по порядку.
        val file = File(cacheDir, "cookies-in-${System.nanoTime()}.json")
        file.writeText(json)
        browser.importCookies(file)
        reload { file.delete() }
    }

    /** Просит движок записать все куки в файл и отдаёт его содержимое, когда оно готово. */
    private fun dump(ready: (String) -> Unit) {
        val file = File(cacheDir, "cookies-out-${System.nanoTime()}.json")
        browser.exportCookies(file)
        await(file, 50, ready)
    }

    private fun await(file: File, attempts: Int, ready: (String) -> Unit) {
        window.decorView.postDelayed({
            if (file.exists()) {
                val text = file.readText()
                file.delete()
                ready(text)
            } else if (attempts > 0) {
                await(file, attempts - 1, ready)
            } else {
                Toast.makeText(this, "Движок не ответил", Toast.LENGTH_LONG).show()
            }
        }, 100)
    }

    private fun reload(then: () -> Unit = {}) {
        dump { text ->
            val array = JSONArray(text)
            cookies = (0 until array.length()).map { array.getJSONObject(it) }
            then()
            redraw()
        }
    }

    override fun onFooter() {
        AlertDialog.Builder(this)
            .setTitle("Куки")
            .setItems(arrayOf("Сохранить все в файл", "Загрузить из файла")) { _, which ->
                if (which == 0)
                    confirm("В файле будут все твои входы на сайты: кто получит файл, войдёт в аккаунты.", "Сохранить") {
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/json").putExtra(Intent.EXTRA_TITLE, "cookies.json")
                        runCatching { startActivityForResult(intent, SAVE) }
                    }
                else
                    runCatching {
                        startActivityForResult(
                            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), LOAD)
                    }
            }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data?.takeIf { resultCode == RESULT_OK } ?: return
        if (requestCode == SAVE)
            save(uri)
        else if (requestCode == LOAD)
            load(uri)
    }

    private fun save(uri: Uri) = dump { text ->
        val saved = runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }.isSuccess
        Toast.makeText(this, if (saved) "Сохранено" else "Не удалось сохранить", Toast.LENGTH_SHORT).show()
    }

    private fun load(uri: Uri) {
        val text = runCatching {
            contentResolver.openInputStream(uri)!!.use { String(it.readBytes()) }
        }.getOrNull()
        val count = runCatching { JSONArray(text!!).length() }.getOrNull()
        if (text == null || count == null) {
            Toast.makeText(this, "Это не файл куки в JSON", Toast.LENGTH_LONG).show()
            return
        }
        confirm("Загрузить куки: $count? Одноимённые заменятся.", "Загрузить") { upload(text) }
    }

    private companion object {
        const val SAVE = 1
        const val LOAD = 2
    }
}
