package org.serenityos.ladybird

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.net.URLDecoder

/** Готовые и идущие через DownloadManager загрузки. */
class Downloads(private val context: Context) {
    class Entry(
        /** ID в DownloadManager или -1, если файл записан самим браузером. */
        val id: Long,
        val name: String,
        val contentUri: String,
        val mimeType: String,
    )

    class State(val done: Boolean, val failed: Boolean, val bytes: Long, val total: Long)

    private val manager = context.getSystemService(DownloadManager::class.java)
    private val file = File(context.filesDir, "downloads.json")
    val entries = mutableListOf<Entry>()

    init {
        try {
            val array = JSONArray(file.readText())
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                entries.add(Entry(o.getLong("id"), o.getString("name"), o.optString("uri"), o.optString("type")))
            }
        } catch (e: Exception) {
            entries.clear()
        }
    }

    fun start(url: String, name: String, mimeType: String, userAgent: String, referrer: String) {
        if (url.startsWith("data:", ignoreCase = true)) {
            val comma = url.indexOf(',')
            require(comma > 0) { "Неверный data: адрес" }
            val header = url.substring(5, comma)
            val payload = url.substring(comma + 1)
            val bytes = if (header.endsWith(";base64", ignoreCase = true))
                Base64.decode(payload, Base64.DEFAULT)
            else
                URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8").toByteArray()
            write(name, mimeType) { it.write(bytes) }
            return
        }
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            .addRequestHeader("User-Agent", userAgent)
        if (mimeType.isNotEmpty())
            request.setMimeType(mimeType)
        if (Store.isWeb(referrer)) {
            // Только источник, без пути: так ведут себя браузеры по умолчанию для чужих сайтов.
            val from = Uri.parse(referrer)
            request.addRequestHeader("Referer", "${from.scheme}://${from.encodedAuthority}/")
        }
        add(Entry(manager.enqueue(request), name, "", mimeType))
    }

    /** Переносит файл, скачанный самим движком, в общую папку «Загрузки». */
    fun importFile(source: File) {
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(source.extension.lowercase()) ?: ""
        write(source.name, type) { output -> source.inputStream().use { it.copyTo(output) } }
        source.delete()
    }

    private fun write(name: String, mimeType: String, fill: (OutputStream) -> Unit) {
        val values = ContentValues()
        values.put(MediaStore.Downloads.DISPLAY_NAME, name)
        if (mimeType.isNotEmpty())
            values.put(MediaStore.Downloads.MIME_TYPE, mimeType)
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Не удалось создать файл")
        val output = resolver.openOutputStream(uri) ?: error("Не удалось записать файл")
        output.use(fill)
        add(Entry(-1, name, uri.toString(), mimeType))
    }

    fun state(entry: Entry): State? {
        if (entry.id < 0)
            return State(done = true, failed = false, bytes = 0, total = 0)
        manager.query(DownloadManager.Query().setFilterById(entry.id)).use { cursor ->
            if (!cursor.moveToFirst())
                return null
            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            return State(
                done = status == DownloadManager.STATUS_SUCCESSFUL,
                failed = status == DownloadManager.STATUS_FAILED,
                bytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
            )
        }
    }

    fun open(entry: Entry): Boolean {
        val uri = if (entry.id >= 0) manager.getUriForDownloadedFile(entry.id) else Uri.parse(entry.contentUri)
        if (uri == null)
            return false
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, entry.mimeType.ifEmpty { "*/*" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    /** Отменяет загрузку или удаляет готовый файл. */
    fun delete(entry: Entry) {
        runCatching {
            if (entry.id >= 0)
                manager.remove(entry.id)
            else
                context.contentResolver.delete(Uri.parse(entry.contentUri), null, null)
        }
        entries.remove(entry)
        save()
    }

    private fun add(entry: Entry) {
        entries.add(0, entry)
        save()
    }

    private fun save() {
        val array = JSONArray()
        entries.forEach { array.put(JSONObject().put("id", it.id).put("name", it.name).put("uri", it.contentUri).put("type", it.mimeType)) }
        file.writeText(array.toString())
    }

    companion object {
        fun fileName(url: String, contentDisposition: String, mimeType: String): String {
            val given = Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)", RegexOption.IGNORE_CASE)
                .find(contentDisposition)?.groupValues?.get(1)
                ?.let { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it) }
            val name = given
                ?: if (url.startsWith("data:", ignoreCase = true))
                    "download." + (MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin")
                else
                    URLUtil.guessFileName(url, null, mimeType.ifEmpty { null })
            return name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").trim().ifEmpty { "download" }.take(120)
        }

        fun size(bytes: Long): String = when {
            bytes >= 1L shl 30 -> "%.1f ГБ".format(bytes.toDouble() / (1L shl 30))
            bytes >= 1L shl 20 -> "%.1f МБ".format(bytes.toDouble() / (1L shl 20))
            else -> "${bytes / 1024} КБ"
        }
    }
}
