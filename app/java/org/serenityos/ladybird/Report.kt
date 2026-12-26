package org.serenityos.ladybird

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.TextView
import java.io.File

fun Activity.copyText(text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", text))
}

/** Отчёт о неполадке: без root чужие логи не прочитать, поэтому приложение показывает свои. */
fun Activity.showReport(title: String, finishAfter: Boolean = false) {
    val report = StringBuilder()
    report.appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}")

    // Отчёты о падениях, которые пишет сам движок: сначала самые свежие.
    val crashes = listOf(filesDir, cacheDir).asSequence()
        .flatMap { it.walkTopDown() }
        .filter { it.isFile && it.path.contains("CrashReports") }
        .sortedByDescending { it.lastModified() }
        .take(2)
    for (file in crashes) {
        report.appendLine("\n== ${file.name}")
        report.appendLine(runCatching { file.readText().take(20000) }.getOrElse { it.toString() })
    }
    report.appendLine("\n== ladybird.log")
    report.appendLine(runCatching { File(cacheDir, "ladybird.log").tail(20000) }.getOrElse { it.toString() })

    val text = TextView(this).apply {
        this.text = report
        textSize = 11f
        setTextIsSelectable(true)
        setPadding(dp(16), dp(8), dp(16), dp(8))
    }
    AlertDialog.Builder(this)
        .setTitle(title)
        .setView(android.widget.ScrollView(this).apply { addView(text) })
        .setPositiveButton("Скопировать") { _, _ -> copyText(report.toString()) }
        .setNegativeButton("Закрыть", null)
        .setOnDismissListener { if (finishAfter) finish() }
        .show()
}

/** Конец файла, не читая целиком: подробный лог бывает большим. */
private fun File.tail(bytes: Int): String = java.io.RandomAccessFile(this, "r").use { input ->
    val start = (input.length() - bytes).coerceAtLeast(0)
    val data = ByteArray((input.length() - start).toInt())
    input.seek(start)
    input.readFully(data)
    String(data)
}
