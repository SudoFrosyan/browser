package org.serenityos.ladybird

import android.widget.Toast

class DownloadsActivity : ScreenActivity() {
    override val heading = "Загрузки"
    override val refreshMillis = 1000L

    override fun rows(): List<Row> {
        val running = browser.engineDownloads.map { (id, d) ->
            val done = Downloads.size(d.bytes)
            val size = if (d.total > 0) "$done из ${Downloads.size(d.total)}" else done
            Row(
                d.name,
                if (d.paused) "Пауза, нажми чтобы продолжить · $size" else size,
                open = { if (d.paused) browser.resumeDownload(id) },
                remove = {
                    browser.cancelDownload(id)
                },
            )
        }
        val others = browser.downloads.entries.map { entry ->
            val state = browser.downloads.state(entry)
            val subtitle = when {
                state == null -> "Файл удалён"
                state.failed -> "Ошибка загрузки"
                state.done -> "Готово"
                state.total > 0 -> "${Downloads.size(state.bytes)} из ${Downloads.size(state.total)}"
                else -> Downloads.size(state.bytes)
            }
            Row(
                entry.name,
                subtitle,
                open = {
                    if (state?.done == true && !browser.downloads.open(entry))
                        Toast.makeText(this, "Нечем открыть файл", Toast.LENGTH_SHORT).show()
                },
                remove = {
                    // Идущую отменяем сразу, готовый файл удаляем только после вопроса.
                    if (state?.done == true)
                        confirm("Удалить файл ${entry.name}?") { browser.downloads.delete(entry) }
                    else
                        browser.downloads.delete(entry)
                },
            )
        }
        return running + others
    }
}
