package org.serenityos.ladybird

import android.content.Intent
import android.os.Build

class SettingsActivity : ScreenActivity() {
    override val heading = "Настройки"
    override val footer = "Перезапустить и применить"

    override fun onFooter() = browser.restart()

    override fun rows(): List<Row> {
        val settings = browser.settings
        val gpuWarning = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) " На этом Android GPU может давать серый экран." else ""
        return listOfNotNull(
            Row("Приватность и отпечаток", "Шум в canvas, WebGL и звуке, WebRTC, свои значения", open = {
                startActivity(Intent(this, PrivacyActivity::class.java))
            }, remove = null),
            Row("Отрисовка: ${if (settings.cpuPainting) "процессор" else "GPU"}", "Нажми, чтобы сменить.$gpuWarning", open = {
                settings.cpuPainting = !settings.cpuPainting
                redraw()
            }, remove = null),
            if (settings.cpuPainting) null else toggle("GPU без песочницы", settings.unsandboxedGpu,
                "Только если GPU даёт серый экран. Вредный сайт сможет добраться до куки и паролей") {
                settings.unsandboxedGpu = !settings.unsandboxedGpu
            },
            toggle("JIT", settings.jit, "Быстрее JavaScript, но слабее защита от вредных сайтов") {
                settings.jit = !settings.jit
            },
            toggle("WebGL", settings.webgl, "3D в браузере. Без него тяжёлые сайты могут быть легче") {
                settings.webgl = !settings.webgl
            },
            toggle("Видео AV1", settings.av1, "Выключено: сайты отдают VP9 или H.264, которые декодирует сам телефон") {
                settings.av1 = !settings.av1
            },
            toggle("Экономить память", settings.saveMemory, "Выгружать фоновые вкладки. Действует сразу") {
                settings.saveMemory = !settings.saveMemory
            },
            toggle("Подробный лог", settings.debugLog, "Без него движок чуть быстрее") {
                settings.debugLog = !settings.debugLog
            },
            toggle("DevTools", settings.devTools,
                "Сервер Firefox DevTools на порту 6000. Пока включён, к нему может подключиться любое приложение на телефоне") {
                settings.devTools = !settings.devTools
            },
        )
    }
}
