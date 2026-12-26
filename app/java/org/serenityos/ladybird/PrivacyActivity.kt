package org.serenityos.ladybird

import android.app.AlertDialog
import android.widget.EditText
import android.widget.Toast

class PrivacyActivity : ScreenActivity() {
    override val heading = "Приватность"
    override val footer = "Перезапустить и применить"

    override fun onFooter() = browser.restart()

    override fun rows(): List<Row> {
        val settings = browser.settings
        return listOf(
            toggle("Шум в canvas", settings.noiseCanvas, "Незаметно меняет пиксели, которые читает сайт") {
                settings.noiseCanvas = !settings.noiseCanvas
            },
            toggle("Шум в WebGL", settings.noiseWebgl, "То же для 3D-картинки") {
                settings.noiseWebgl = !settings.noiseWebgl
            },
            toggle("Шум в звуке", settings.noiseAudio, "Неслышимо меняет отпечаток аудио") {
                settings.noiseAudio = !settings.noiseAudio
            },
            toggle("Без меток в ссылках", settings.stripTracking, "Убирает utm, fbclid, yclid и прочие") {
                settings.stripTracking = !settings.stripTracking
            },
            toggle("Без сторонних куки", settings.blockThirdPartyCookies,
                "Свои входы на сайтах остаются. Встроенные окна входа могут не работать") {
                settings.blockThirdPartyCookies = !settings.blockThirdPartyCookies
            },
            toggle("Только HTTPS", settings.httpsOnly, "Сайты без шифрования открываются после предупреждения") {
                settings.httpsOnly = !settings.httpsOnly
            },
            toggle("Случайный User-Agent", settings.randomUserAgent,
                "У каждого сайта свой, после перезапуска другой. Больше капч и возможны разлогины") {
                settings.randomUserAgent = !settings.randomUserAgent
            },
            toggle("Скрыть видеочип", settings.hideGpu, "Вместо модели GPU сайт получает общее название") {
                settings.hideGpu = !settings.hideGpu
            },
            Row("WebRTC: ${settings.webrtc.title}", settings.webrtc.about, open = {
                settings.webrtc = WebRtc.entries[(settings.webrtc.ordinal + 1) % WebRtc.entries.size]
                redraw()
            }, remove = null),
        ) + Fingerprint.entries.map { field ->
            val value = settings.fingerprint(field)
            Row("${field.title}: ${if (value.isEmpty()) "настоящее" else "своё"}", value.ifEmpty { "Нажми, чтобы задать" },
                open = { editFingerprint(field) }, remove = null)
        }
    }

    private fun editFingerprint(field: Fingerprint) {
        val input = EditText(this).apply {
            setText(browser.settings.fingerprint(field))
            hint = field.example
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle(field.title)
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isEmpty() || field.accepts(value)) {
                    browser.settings.setFingerprint(field, value)
                    redraw()
                } else {
                    Toast.makeText(this, "Не подходит. Пример: ${field.example}", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("Настоящее") { _, _ ->
                browser.settings.setFingerprint(field, "")
                redraw()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
}
