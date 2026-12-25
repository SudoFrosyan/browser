package org.serenityos.ladybird

import android.content.Context
import android.os.Build

/** Настройки приложения. Всё, кроме экономии памяти, движок читает только при запуске. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** JIT ускоряет JavaScript и WebAssembly, но это самая частая мишень эксплойтов. */
    var jit: Boolean
        get() = prefs.getBoolean("jit", false)
        set(value) = save("jit", value)

    /** На Android 11 и старше отрисовка через GPU ещё не проверена, поэтому там по умолчанию процессор. */
    var cpuPainting: Boolean
        get() = prefs.getBoolean("cpuPainting", Build.VERSION.SDK_INT <= Build.VERSION_CODES.R)
        set(value) = save("cpuPainting", value)

    /** Запасной вариант, если GPU не работает в песочнице. Тогда взлом процесса отрисовки открывает данные браузера. */
    var unsandboxedGpu: Boolean
        get() = prefs.getBoolean("unsandboxedGpu", false)
        set(value) = save("unsandboxedGpu", value)

    var webgl: Boolean
        get() = prefs.getBoolean("webgl", true)
        set(value) = save("webgl", value)

    /** AV1 телефоны без аппаратного декодера считают на процессоре. */
    var av1: Boolean
        get() = prefs.getBoolean("av1", false)
        set(value) = save("av1", value)

    var saveMemory: Boolean
        get() = prefs.getBoolean("saveMemory", false)
        set(value) = save("saveMemory", value)

    var debugLog: Boolean
        get() = prefs.getBoolean("debugLog", true)
        set(value) = save("debugLog", value)

    var devTools: Boolean
        get() = prefs.getBoolean("devTools", false)
        set(value) = save("devTools", value)

    // commit(), а не apply(): сразу после настройки приложение могут перезапустить.
    private fun save(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).commit()
    }
}
