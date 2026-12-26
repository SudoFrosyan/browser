package org.serenityos.ladybird

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Locale
import java.util.zip.ZipFile

/** Всё, что движок получает перед запуском и сразу после: ресурсы, переменные окружения, постоянные настройки. */
class EngineConfig(private val context: Context, private val settings: Settings) {
    /** Постоянные настройки. Движок хранит их сам и принимает изменения как JSON. */
    fun applySettings(update: (String) -> Unit) {
        val lists = JSONArray()
        for ((name, number) in listOf("adguardRussian" to 1, "adguardMobile" to 11)) {
            lists.put(JSONObject().put("identifier", name).put("enabled", true)
                .put("url", "https://filters.adtidy.org/extension/ublock/filters/$number.txt"))
        }
        if (settings.stripTracking)
            lists.put(JSONObject().put("identifier", "adguardTracking").put("enabled", true)
                .put("url", "https://filters.adtidy.org/extension/ublock/filters/17.txt"))
        val blockers = JSONObject()
            .put("enabled", true)
            .put("builtInLists", JSONObject().put("easyList", true).put("easyPrivacy", true))
            .put("customSubscriptions", lists)
        fun background(updates: Boolean) = JSONObject()
            .put("enabled", true)
            .put("features", JSONObject().put("contentBlockerSubscriptionUpdates", updates))
        update(JSONObject()
            // Без этого движок при каждом запуске стирает сессионные куки и сайты разлогинивают.
            .put("restorePreviousSession", true)
            .put("globalPrivacyControl", true)
            // Движок хранит языки сам, поэтому без своего значения отправляем системные, иначе останутся старые.
            .put("languages", JSONArray(browserLanguages()))
            .put("contentBlockers", blockers)
            .put("backgroundNetworking", background(false))
            .toString())
        // Движок ищет списки для скачивания, когда обновления включаются.
        update(JSONObject().put("backgroundNetworking", background(true)).toString())
    }

    private fun browserLanguages(): List<String> =
        settings.fingerprint(Fingerprint.LANGUAGES).split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty {
            val system = Locale.getDefault()
            listOf(system.toLanguageTag(), system.language).distinct()
        }

    /** Защиты, с которыми стартуют процессы движка. Задаются до его запуска. */
    fun setUpEnvironment(set: (String, String?) -> Unit) {
        set("LADYBIRD_CT_LOGS", File(context.filesDir, "ct-logs.cnf").absolutePath)
        set("LADYBIRD_GUARD_LOCAL_NETWORK", "1")
        val jit = settings.jit
        set("LADYBIRD_FORBID_NEW_EXECUTABLE_MEMORY", if (jit) null else "1")
        set("LIBWASM_JIT", if (jit) null else "off")
        // Больше двух потоков компиляции не помещаются в адресное пространство части телефонов.
        set("LIBJS_JIT", if (jit) "compile-threads=2" else "off")
        set("LADYBIRD_FORCE_CPU_PAINTING", if (settings.cpuPainting) "1" else null)
        set("LADYBIRD_UNSANDBOXED_GPU", if (!settings.cpuPainting && settings.unsandboxedGpu) "1" else null)
        set("LADYBIRD_DISABLE_WEBGL", if (settings.webgl) null else "1")
        set("LADYBIRD_DEBUG_LOG", if (settings.debugLog) "1" else null)
        set("LADYBIRD_DISABLE_AV1", if (settings.av1) null else "1")
        set("LADYBIRD_DEVTOOLS", if (settings.devTools) "1" else null)

        // Зерно шума новое при каждом запуске.
        val random = SecureRandom()
        fun seed(on: Boolean) = if (on) (random.nextLong() ushr 1).toString() else null
        set("LADYBIRD_NOISE_CANVAS", seed(settings.noiseCanvas))
        set("LADYBIRD_NOISE_WEBGL", seed(settings.noiseWebgl))
        set("LADYBIRD_NOISE_AUDIO", seed(settings.noiseAudio))
        set("LADYBIRD_WEBRTC_HIDE_IP", if (settings.webrtc == WebRtc.HIDE_IP) "1" else null)
        set("LADYBIRD_DISABLE_WEBRTC", if (settings.webrtc == WebRtc.OFF) "1" else null)
        fun own(field: Fingerprint) = settings.fingerprint(field).ifEmpty { null }
        set("LADYBIRD_USER_AGENT", own(Fingerprint.USER_AGENT))
        set("LADYBIRD_RANDOM_USER_AGENT",
            seed(settings.randomUserAgent && own(Fingerprint.USER_AGENT) == null))
        set("LADYBIRD_BLOCK_THIRD_PARTY_COOKIES", if (settings.blockThirdPartyCookies) "1" else null)
        set("LADYBIRD_TIMEZONE", own(Fingerprint.TIMEZONE))
        set("LADYBIRD_CORES", own(Fingerprint.CORES))
        set("LADYBIRD_SCREEN", own(Fingerprint.SCREEN))
        set("LADYBIRD_GL_VENDOR", own(Fingerprint.GL_VENDOR) ?: if (settings.hideGpu) "WebKit" else null)
        set("LADYBIRD_GL_RENDERER", own(Fingerprint.GL_RENDERER) ?: if (settings.hideGpu) "WebKit WebGL" else null)
    }

    /** Распаковывает ресурсы движка из APK после установки или обновления. */
    fun unpackResources(root: File) = with(context) {
        val certificates = File(filesDir, "cacert.pem")
        if (!certificates.exists())
            SystemCertificates.write(certificates)
        val version = packageManager.getPackageInfo(packageName, 0).lastUpdateTime.toString()
        val stamp = File(root, ".version")
        if (stamp.exists() && stamp.readText() == version)
            return@with
        root.deleteRecursively()
        root.mkdirs()
        val archive = File(cacheDir, "ladybird-assets.zip")
        assets.open("ladybird-assets.zip").use { input -> archive.outputStream().use { input.copyTo(it) } }
        ZipFile(archive).use { zip ->
            for (entry in zip.entries()) {
                val file = File(root, entry.name)
                if (entry.isDirectory || !file.canonicalPath.startsWith(root.canonicalPath + File.separator))
                    continue
                file.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
            }
        }
        archive.delete()
        resources.openRawResource(R.raw.ct_logs).use { input ->
            File(filesDir, "ct-logs.cnf").outputStream().use { input.copyTo(it) }
        }
        stamp.writeText(version)
    }
}
