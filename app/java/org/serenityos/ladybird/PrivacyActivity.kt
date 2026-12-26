package org.serenityos.ladybird

import android.app.AlertDialog
import android.app.KeyguardManager
import android.net.Uri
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
            toggle("Только стандартные шрифты", settings.hideFonts,
                "Сайт не узнает шрифты производителя телефона. Шрифты самих сайтов работают") {
                settings.hideFonts = !settings.hideFonts
            },
            toggle("Замок", settings.lock,
                "Отпечаток или пароль телефона при открытии. Скриншоты браузера при этом запрещены") {
                if (!settings.lock && getSystemService(KeyguardManager::class.java).isDeviceSecure.not())
                    Toast.makeText(this, "Сначала включи блокировку экрана в настройках телефона", Toast.LENGTH_LONG).show()
                else
                    settings.lock = !settings.lock
                Unit
            },
            Row("Очистка при выходе: ${settings.clearOnExit.title}",
                "Куки, данные сайтов, история и вкладки стираются при следующем запуске или через «Выйти» в меню",
                open = {
                    settings.clearOnExit = ClearOnExit.entries[(settings.clearOnExit.ordinal + 1) % ClearOnExit.entries.size]
                    redraw()
                }, remove = null),
            Row("Не очищать сайты", settings.keepSites.ifBlank { "Для режима «кроме выбранных»: нажми и впиши через запятую" },
                open = ::editKeptSites, remove = null),
            Row("DNS: ${dnsTitle(settings.dns)}", "DNS over HTTPS: провайдер не видит, какие адреса ты ищешь",
                open = ::chooseDns, remove = null),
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

    private fun dnsTitle(url: String) =
        if (url.isEmpty()) "телефона" else DNS_SERVERS.firstOrNull { it.second == url }?.first ?: url

    private fun chooseDns() {
        val names = listOf("DNS телефона") + DNS_SERVERS.map { it.first } + "Свой адрес"
        AlertDialog.Builder(this)
            .setTitle("DNS")
            .setItems(names.toTypedArray()) { _, which ->
                when (which) {
                    0 -> browser.settings.dns = ""
                    names.size - 1 -> ask("Свой DNS over HTTPS", browser.settings.dns, "https://example.com/dns-query") {
                        if (it.startsWith("https://") && Uri.parse(it).host != null)
                            browser.settings.dns = it
                        else
                            Toast.makeText(this, "Нужен адрес вида https://…/dns-query", Toast.LENGTH_LONG).show()
                        Unit
                    }
                    else -> browser.settings.dns = DNS_SERVERS[which - 1].second
                }
                redraw()
            }
            .show()
    }

    private fun editKeptSites() =
        ask("Не очищать сайты", browser.settings.keepSites, "example.com, github.com") { browser.settings.keepSites = it }

    private fun ask(title: String, current: String, example: String, save: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(current)
            hint = example
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                save(input.text.toString().trim())
                redraw()
            }
            .setNegativeButton("Отмена", null)
            .show()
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

    private companion object {
        val DNS_SERVERS = listOf(
            "AdGuard" to "https://dns.adguard-dns.com/dns-query",
            "Cloudflare" to "https://cloudflare-dns.com/dns-query",
            "Quad9" to "https://dns.quad9.net/dns-query",
            "Google" to "https://dns.google/dns-query",
        )
    }
}
