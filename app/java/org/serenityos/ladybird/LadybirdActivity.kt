/*
 * Имя класса и пакета задано мостом к движку: C++ ищет именно org.serenityos.ladybird.LadybirdActivity
 * и вызывает его методы по именам и сигнатурам. Блок «вызовы из C++» менять только вместе с C++.
 */

package org.serenityos.ladybird

import android.graphics.Bitmap
import android.content.pm.PackageManager
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.security.SecureRandom
import java.io.File
import java.util.zip.ZipFile

class LadybirdActivity : Activity() {
    private lateinit var store: Store
    private lateinit var downloads: Downloads
    private lateinit var settings: Settings
    private var extensionButtons = emptyList<ExtensionButton>()
    private var extensionPopup: ExtensionPopup? = null
    private val extensionPrompts = HashMap<Long, AlertDialog>()
    private var reportedTabs = ""
    private val tabs = mutableListOf<Tab>()
    private var active: Tab? = null
    private var started = false

    private lateinit var content: FrameLayout
    private lateinit var bar: LinearLayout
    private lateinit var address: EditText
    private lateinit var counter: TextView
    private lateinit var menuButton: TextView
    private lateinit var progress: ProgressBar

    private var tabList: Dialog? = null
    private var fullscreenTab: Tab? = null
    private var filePickerTab: Tab? = null

    /** Загрузки, которые качает сам движок: DownloadManager о них не знает. */
    private class EngineDownload(val name: String, val bytes: Long, val total: Long, val paused: Boolean)
    private val engineDownloads = LinkedHashMap<Long, EngineDownload>()

    private val externalLinks = HashMap<Long, Intent>()
    private var nextExternalLink = 1L

    // ---------------------------------------------------------------- жизненный цикл

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        val resources = File(filesDir, "Lagom")
        unpackResources(resources)
        SystemCertificates.waitForRefresh()
        store = Store(this)
        downloads = Downloads(this)
        settings = Settings(this)
        setUpEnvironment()

        if (isolated == null)
            isolated = IsolatedHelperService.Pool(applicationContext) { fd -> nativeAddIsolatedLauncher(fd) }
        // Фоновые страницы расширений движок запускает ещё до конца initNativeCode(): процессы нужны заранее.
        isolated?.fill(installedExtensionCount())

        val downloadDir = File(cacheDir, "downloads").apply { mkdirs() }
        if (!initNativeCode(
                applicationInfo.nativeLibraryDir, resources.absolutePath, filesDir.absolutePath, cacheDir.absolutePath,
                downloadDir.absolutePath, File(filesDir, "cacert.pem").absolutePath, "Ladybird", timer, isNight)) {
            showReport("Движок не запустился", finishAfter = true)
            return
        }
        started = true
        SystemCertificates.refreshInBackground(File(filesDir, "cacert.pem"))
        applySettings()
        setDarkMode(isNight)
        WebViewImplementation.setMobileUserAgent(true)

        window.setDecorFitsSystemWindows(false)
        buildUi()

        val (saved, index) = store.loadTabs()
        saved.forEach { tabs.add(Tab(this, it.url, it.title)) }
        tabs.getOrNull(index)?.let { show(it) }
        openFromIntent(intent)
        if (tabs.isEmpty())
            newTab()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (started && sharedNotifications?.handleClick(intent) != true)
            openFromIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (started)
            active?.view?.impl?.takeIf { it.isInitialized }?.setVisible(true)
        // Пока нас не было, доступ к местоположению могли поменять в настройках Android.
        if (started)
            sharedGeolocation?.refresh()
    }

    override fun onPause() {
        super.onPause()
        if (started)
            saveTabs()
    }

    override fun onStop() {
        super.onStop()
        if (!started)
            return
        nativePauseAllMedia(false)
        active?.view?.impl?.takeIf { it.isInitialized }?.setVisible(false)
        // Лог процессов движка растёт всё время их работы.
        val log = File(cacheDir, "ladybird.log")
        if (log.length() > 8L * 1024 * 1024)
            runCatching { java.io.RandomAccessFile(log, "rw").use { it.setLength(0) } }
    }

    override fun onDestroy() {
        permissionPrompts.keys.toList().forEach { cancelPermissionPrompt(it) }
        if (current === this)
            current = null
        if (started) {
            tabList?.dismiss()
            tabs.forEach { it.close() }
            tabs.clear()
        }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!started)
            return
        setDarkMode(isNight)
        // Цвета могли смениться: строим панель заново и возвращаем на место страницу.
        active?.view?.let { detach(it) }
        buildUi()
        active?.let { show(it) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!started) {
            finish()
            return
        }
        val tab = active
        when {
            fullscreenTab != null -> leaveFullscreen(byUser = true)
            address.hasFocus() -> stopEditing()
            tab?.view != null && tab.canGoBack -> tab.view?.impl?.traverseHistory(-1)
            tab?.opener != null && tab.opener in tabs -> close(tab)
            else -> moveTaskToBack(true)
        }
    }

    /** Отчёт о неполадке: без root чужие логи не прочитать, поэтому приложение показывает свои. */
    private fun showReport(title: String, finishAfter: Boolean = false) {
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
            .setPositiveButton("Скопировать") { _, _ -> copy(report.toString()) }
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

    // ---------------------------------------------------------------- интерфейс

    private fun buildUi() {
        val palette = Palette(isNight)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            isFocusableInTouchMode = true
        }
        content = FrameLayout(this)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(4), dp(8))
        }
        address = EditText(this).apply {
            hint = "Поиск или адрес"
            textSize = 16f
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            background = rounded(palette.field, 22)
            setPadding(dp(18), 0, dp(18), 0)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSelectAllOnFocus(true)
            setOnFocusChangeListener { _, focused -> editing(focused) }
            setOnEditorActionListener { _, action, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (action == EditorInfo.IME_ACTION_GO || enter) {
                    Search.resolve(text.toString())?.let { target ->
                        stopEditing()
                        active?.let { it.load(target); show(it) }
                    }
                    true
                } else {
                    false
                }
            }
        }
        counter = label("1", 14f, palette.text).apply {
            gravity = Gravity.CENTER
            background = rounded(0, 8, palette.text)
            setOnClickListener { showTabs() }
        }
        menuButton = symbol("⋮", palette) { showMenu() }

        bar.addView(address, LinearLayout.LayoutParams(0, dp(44), 1f))
        val counterParams = LinearLayout.LayoutParams(dp(28), dp(28))
        counterParams.setMargins(dp(12), 0, dp(4), 0)
        bar.addView(counter, counterParams)
        bar.addView(menuButton)

        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)))
        root.addView(bar)

        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime())
            if (fullscreenTab != null)
                view.setPadding(0, 0, 0, keyboard.bottom)
            else
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            WindowInsets.CONSUMED
        }
        setContentView(root)
        root.requestApplyInsets()

        val light = if (isNight) 0 else
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(
            light, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
    }

    private fun editing(focused: Boolean) {
        counter.visibility = if (focused) View.GONE else View.VISIBLE
        menuButton.visibility = if (focused) View.GONE else View.VISIBLE
        val keyboard = getSystemService(InputMethodManager::class.java)
        if (focused) {
            address.setText(active?.url.orEmpty())
            address.selectAll()
            address.post { keyboard.showSoftInput(address, InputMethodManager.SHOW_IMPLICIT) }
        } else {
            keyboard.hideSoftInputFromWindow(address.windowToken, 0)
            active?.let { refresh(it) }
        }
    }

    private fun stopEditing() {
        address.clearFocus()
        content.requestFocus()
    }

    private fun refresh(tab: Tab) {
        counter.text = tabs.size.toString()
        if (!address.hasFocus())
            address.setText(Store.siteOf(tab.url) ?: tab.url)
        progress.progress = tab.progress
        progress.visibility = if (tab.isLoading) View.VISIBLE else View.INVISIBLE
    }

    // ---------------------------------------------------------------- вкладки

    fun tabChanged(tab: Tab) {
        if (tab !== active)
            return
        if (tab.view != null && tab.view?.parent == null)
            attach(tab)
        refresh(tab)
        reportTabs()
    }

    fun pageVisited(tab: Tab) {
        store.visit(tab.url, tab.title)
    }

    fun isActive(tab: Tab): Boolean = tab === active

    fun sizeView(view: WebView) {
        view.presize(content.width, content.height)
    }

    fun detach(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private fun attach(tab: Tab) {
        val view = tab.view ?: return
        content.removeAllViews()
        detach(view)
        content.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    fun show(tab: Tab) {
        val previous = active
        if (previous !== tab) {
            leaveFullscreen(byUser = true)
            previous?.view?.impl?.takeIf { it.isInitialized }?.setVisible(false)
        }
        active = tab
        content.removeAllViews()
        // Восстановленная или выгруженная вкладка загружается, когда её открывают.
        if (tab.view == null && tab.url.isNotEmpty() && !tab.crashed)
            tab.load(tab.url)
        if (tab.view != null)
            attach(tab)
        tab.view?.impl?.takeIf { it.isInitialized }?.setVisible(true)
        refresh(tab)
        if (settings.saveMemory)
            tabs.filter { it !== tab && it !== tab.opener }.forEach { it.onDiscardRequested() }
        reportTabs()
    }

    private fun newTab() {
        val tab = Tab(this)
        tabs.add(tab)
        show(tab)
        address.requestFocus()
    }

    private fun openInNewTab(url: String, opener: Tab? = null) {
        val tab = Tab(this, opener = opener)
        tabs.add(tab)
        show(tab)
        tab.load(url)
    }

    fun openFromPage(opener: Tab, activate: Boolean, pageIndex: Long): String? {
        val tab = Tab(this, "about:blank", opener = opener)
        tabs.add(tab)
        val view = tab.ensureView(pageIndex)
        if (activate)
            show(tab)
        else
            active?.let { refresh(it) }
        return view.impl.handle
    }

    fun searchInNewTab(text: String) {
        openInNewTab(Search.url(text.take(500)), active)
    }

    fun closeLater(tab: Tab) {
        content.post { close(tab) }
    }

    private fun close(tab: Tab) {
        val index = tabs.indexOf(tab)
        if (index < 0)
            return
        val wasActive = tab === active
        tab.close()
        tabs.removeAt(index)
        if (wasActive) {
            active = null
            val next = tab.opener?.takeIf { it in tabs } ?: tabs.getOrNull(minOf(index, tabs.size - 1))
            if (next == null) newTab() else show(next)
        } else {
            active?.let { refresh(it) }
        }
        reportTabs()
    }

    fun tabCrashed(tab: Tab) {
        if (tab !== active)
            return
        content.removeAllViews()
        val palette = Palette(isNight)
        content.addView(label("Страница упала. Нажми, чтобы перезагрузить.", 15f, palette.muted).apply {
            gravity = Gravity.CENTER
            maxLines = 3
            setOnClickListener {
                tab.crashed = false
                show(tab)
            }
        })
        refresh(tab)
    }

    private fun showTabs() {
        stopEditing()
        var screen: Dialog? = null
        screen = listScreen("Вкладки", {
            tabs.map { tab ->
                Row(
                    (if (tab === active) "● " else "") + tab.label,
                    Store.siteOf(tab.url).orEmpty(),
                    open = { screen?.dismiss(); show(tab) },
                    remove = {
                        // Последняя вкладка закрылась: вместо неё сразу новая, список больше не нужен.
                        val last = tabs.size == 1
                        close(tab)
                        if (last)
                            screen?.dismiss()
                    },
                )
            }
        }, "+ Новая вкладка", { screen?.dismiss(); newTab() })
        tabList = screen
    }

    private fun saveTabs() {
        store.saveTabs(tabs.map { SavedTab(it.url, it.title) }, tabs.indexOf(active))
    }

    private fun openFromIntent(intent: Intent?) {
        val text = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data?.toString()
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        } ?: return
        // Только веб-адреса и поиск: file: показал бы другому приложению файлы самого браузера.
        val url = Search.resolve(text.take(2000)) ?: return
        if (Store.isWeb(url))
            openInNewTab(url)
        intent?.setAction(Intent.ACTION_MAIN)
    }

    // ---------------------------------------------------------------- меню, история, удаление

    private fun showMenu() {
        val items = listOf<Pair<String, () -> Unit>>(
            "История" to ::showHistory,
            "Загрузки" to ::showDownloads,
            "Расширения" to ::showExtensions,
            "Разрешения сайтов" to ::showSitePermissions,
            "Удалить данные" to ::showDeleteData,
            "Настройки" to ::showSettings,
            "Лог движка" to { showReport("Лог движка") },
        )
        val popup = PopupMenu(this, menuButton)
        items.forEachIndexed { index, item -> popup.menu.add(0, index, index, item.first) }
        popup.setOnMenuItemClickListener {
            items[it.itemId].second()
            true
        }
        popup.show()
    }

    // ---------------------------------------------------------------- настройки

    private fun showSettings() {
        var screen: Dialog? = null
        fun toggle(title: String, on: Boolean, about: String, change: () -> Unit) =
            Row("$title: ${if (on) "вкл" else "выкл"}", about, open = {
                change()
                screen?.dismiss()
                showSettings()
            }, remove = null)
        val gpuWarning = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) " На этом Android GPU может давать серый экран." else ""
        screen = listScreen("Настройки", {
            listOfNotNull(
                Row("Приватность и отпечаток", "Шум в canvas, WebGL и звуке, WebRTC, свои значения", open = ::showPrivacy, remove = null),
                Row("Отрисовка: ${if (settings.cpuPainting) "процессор" else "GPU"}", "Нажми, чтобы сменить.$gpuWarning", open = {
                    settings.cpuPainting = !settings.cpuPainting
                    screen?.dismiss()
                    showSettings()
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
        }, "Перезапустить и применить", ::restart)
    }

    private fun showPrivacy() {
        var screen: Dialog? = null
        fun reopen() {
            screen?.dismiss()
            showPrivacy()
        }
        fun toggle(title: String, on: Boolean, about: String, change: () -> Unit) =
            Row("$title: ${if (on) "вкл" else "выкл"}", about, open = {
                change()
                reopen()
            }, remove = null)
        screen = listScreen("Приватность", {
            listOf(
                toggle("Шум в canvas", settings.noiseCanvas, "Незаметно меняет пиксели, которые читает сайт") {
                    settings.noiseCanvas = !settings.noiseCanvas
                },
                toggle("Шум в WebGL", settings.noiseWebgl, "То же для 3D-картинки") {
                    settings.noiseWebgl = !settings.noiseWebgl
                },
                toggle("Шум в звуке", settings.noiseAudio, "Неслышимо меняет отпечаток аудио") {
                    settings.noiseAudio = !settings.noiseAudio
                },
                toggle("Скрыть видеочип", settings.hideGpu, "Вместо модели GPU сайт получает общее название") {
                    settings.hideGpu = !settings.hideGpu
                },
                Row("WebRTC: ${settings.webrtc.title}", settings.webrtc.about, open = {
                    settings.webrtc = WebRtc.entries[(settings.webrtc.ordinal + 1) % WebRtc.entries.size]
                    reopen()
                }, remove = null),
            ) + Fingerprint.entries.map { field ->
                val value = settings.fingerprint(field)
                Row("${field.title}: ${if (value.isEmpty()) "настоящее" else "своё"}", value.ifEmpty { "Нажми, чтобы задать" },
                    open = { editFingerprint(field, ::reopen) }, remove = null)
            }
        }, "Перезапустить и применить", ::restart)
    }

    private fun editFingerprint(field: Fingerprint, changed: () -> Unit) {
        val input = EditText(this).apply {
            setText(settings.fingerprint(field))
            hint = field.example
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle(field.title)
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val value = input.text.toString().trim()
                if (value.isEmpty() || field.accepts(value)) {
                    settings.setFingerprint(field, value)
                    changed()
                } else {
                    Toast.makeText(this, "Не подходит. Пример: ${field.example}", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("Настоящее") { _, _ ->
                settings.setFingerprint(field, "")
                changed()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Переменные окружения движок читает один раз, поэтому нужен новый процесс. */
    private fun restart() {
        saveTabs()
        startActivity(Intent(this, LadybirdActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Runtime.getRuntime().exit(0)
    }

    // ---------------------------------------------------------------- расширения (формат Firefox)

    private fun showExtensions() {
        var screen: Dialog? = null
        screen = listScreen("Расширения", {
            extensionButtons.map { button ->
                Row(button.name, button.badge.ifBlank { "Открыть" }, open = { screen?.dismiss(); clickExtension(button) }, remove = null)
            } + Row("Управление расширениями", "Удалить, отключить, настроить", open = {
                screen?.dismiss()
                openInNewTab("about:extensions")
            }, remove = null)
        }, "Установить из файла (.xpi)", { screen?.dismiss(); onChooseExtensionToInstall() }, refreshMillis = 1000)
    }

    private fun clickExtension(button: ExtensionButton) {
        val view = active?.view?.impl?.takeIf { it.isInitialized }
        if (view == null)
            Toast.makeText(this, "Сначала открой страницу", Toast.LENGTH_SHORT).show()
        else
            nativeExtensionActionClicked(view.viewId, button.id)
    }

    /** Сколько расширений установлено, пока движок ещё не запущен: он хранит по файлу на каждое. */
    private fun installedExtensionCount() =
        File(filesDir, "data/Ladybird/Extensions/Installed").list { _, name -> name.endsWith(".xpi") }?.size ?: 0

    private fun installExtension(uri: Uri) {
        Thread {
            val copy = runCatching {
                val directory = File(cacheDir, "extensions").apply { mkdirs() }
                directory.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DateUtils.HOUR_IN_MILLIS }
                    ?.forEach { it.delete() }
                val file = File(directory, "install-${System.currentTimeMillis()}.xpi")
                contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
                file
            }.getOrNull()
            runOnUiThread {
                if (copy == null)
                    Toast.makeText(this, "Не удалось прочитать файл", Toast.LENGTH_LONG).show()
                else
                    nativeInstallExtensionFromFile(copy.absolutePath)
            }
        }.start()
    }

    /** Расширениям нужно знать, какие вкладки есть и какая открыта. */
    private fun reportTabs() {
        val viewIds = tabs.map { it.view?.impl?.takeIf { impl -> impl.isInitialized }?.viewId ?: -1L }.toLongArray()
        val current = tabs.indexOf(active)
        val summary = "${viewIds.joinToString()}|$current"
        if (tabs.isEmpty() || summary == reportedTabs)
            return
        reportedTabs = summary
        nativeReportWindow(1L, false, current >= 0, false, viewIds, current, content.width, content.height)
    }

    private fun showHistory() {
        var screen: Dialog? = null
        screen = listScreen("История", {
            store.history.map { visit ->
                Row(
                    visit.title.ifBlank { visit.url },
                    "${Store.siteOf(visit.url).orEmpty()} · ${DateUtils.getRelativeTimeSpanString(visit.time)}",
                    open = {
                        screen?.dismiss()
                        active?.let { it.load(visit.url); show(it) }
                    },
                    remove = { store.forget { it === visit } },
                )
            }
        })
    }

    private fun showDownloads() {
        listScreen("Загрузки", { downloadRows() }, refreshMillis = 1000)
    }

    private fun downloadRows(): List<Row> {
        val running = engineDownloads.map { (id, d) ->
            val done = Downloads.size(d.bytes)
            val size = if (d.total > 0) "$done из ${Downloads.size(d.total)}" else done
            Row(
                d.name,
                if (d.paused) "Пауза, нажми чтобы продолжить · $size" else size,
                open = { if (d.paused) nativeResumeDownload(id) },
                remove = {
                    nativeCancelDownload(id)
                    engineDownloads.remove(id)
                },
            )
        }
        val others = downloads.entries.map { entry ->
            val state = downloads.state(entry)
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
                    if (state?.done == true && !downloads.open(entry))
                        Toast.makeText(this, "Нечем открыть файл", Toast.LENGTH_SHORT).show()
                },
                remove = {
                    // Идущую отменяем сразу, готовый файл удаляем только после вопроса.
                    if (state?.done == true)
                        confirm("Удалить файл ${entry.name}?") { downloads.delete(entry) }
                    else
                        downloads.delete(entry)
                },
            )
        }
        return running + others
    }

    private fun confirm(question: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(question)
            .setPositiveButton("Удалить") { _, _ -> action() }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showDeleteData() {
        AlertDialog.Builder(this)
            .setTitle("Удалить данные")
            .setItems(arrayOf("Текущего сайта", "Выбрать сайт", "Вообще все")) { _, which ->
                when (which) {
                    0 -> {
                        val site = active?.let { Store.siteOf(it.url) }
                        if (site == null)
                            Toast.makeText(this, "Сайт не открыт", Toast.LENGTH_SHORT).show()
                        else
                            confirm("Удалить данные $site?") { deleteSite(site) }
                    }
                    1 -> chooseSite()
                    else -> confirm("Удалить всё: куки, данные сайтов, кэш и историю?") { deleteEverything() }
                }
            }
            .show()
    }

    private fun knownUrls(): List<String> = store.history.map { it.url } + tabs.map { it.url }

    private fun chooseSite() {
        val sites = knownUrls().mapNotNull { Store.siteOf(it) }.distinct().sorted()
        if (sites.isEmpty()) {
            Toast.makeText(this, "Список сайтов пуст", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Выбрать сайт")
            .setItems(sites.toTypedArray()) { _, i -> confirm("Удалить данные ${sites[i]}?") { deleteSite(sites[i]) } }
            .show()
    }

    private fun deleteSite(site: String) {
        fun matches(url: String): Boolean {
            val other = Store.siteOf(url) ?: return false
            return other == site || other.endsWith(".$site")
        }
        val origins = mutableSetOf("https://$site", "https://www.$site", "http://$site", "http://www.$site")
        knownUrls().filter { matches(it) }.forEach {
            val uri = Uri.parse(it)
            origins.add("${uri.scheme}://${uri.encodedAuthority}")
        }
        // Отдельной операции в протоколе нет: patch/apply.py ловит это имя в C++.
        origins.forEach { nativeSetSitePermissionDecision(it, "clear-site-data", "") }
        sitePermissionDecisions().filter { Store.siteOf(it.origin) == site }
            .forEach { nativeSetSitePermissionDecision(it.origin, it.permission, "") }
        store.forget { matches(it.url) }
        tabs.filter { matches(it.url) }.forEach { it.view?.impl?.reload() }
    }

    private fun deleteEverything() {
        nativeClearBrowsingData(0L, true, true, true)
        sitePermissionDecisions().forEach { nativeSetSitePermissionDecision(it.origin, it.permission, "") }
        store.forget { true }
        active?.view?.impl?.reload()
    }

    // ---------------------------------------------------------------- то, что просит страница

    fun contextMenu(tab: Tab, kind: Int, url: String?) {
        val view = tab.view ?: return
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (kind == WebViewImplementation.CONTEXT_MENU_EDITABLE) {
            items.add("Вставить" to { view.impl.paste() })
            val selected = url
            if (!selected.isNullOrEmpty())
                items.add("Копировать" to { copy(selected) })
            items.add("Выделить всё" to { view.impl.selectAll() })
            if (view.autofill.canRequest)
                items.add("Автозаполнение" to { view.autofill.request() })
        } else if (url != null && kind != WebViewImplementation.CONTEXT_MENU_PAGE) {
            items.add("Открыть в новой вкладке" to { openInNewTab(url, tab) })
            items.add("Скачать" to { askDownload(url, "", "", tab.url) })
            items.add("Копировать ссылку" to { copy(url) })
            items.add("Поделиться" to {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                startActivity(Intent.createChooser(send, null))
            })
        } else {
            return
        }
        AlertDialog.Builder(this)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun askDownload(url: String, disposition: String, mimeType: String, referrer: String) {
        val name = Downloads.fileName(url, disposition, mimeType)
        AlertDialog.Builder(this)
            .setTitle("Скачать $name?")
            .setPositiveButton("Скачать") { _, _ ->
                try {
                    downloads.start(url, name, mimeType, WebViewImplementation.userAgent(true), referrer)
                    Toast.makeText(this, "Загрузка началась", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Не удалось скачать: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // Движок ждёт ответа на каждый диалог. Диалоги фоновых вкладок закрываются сразу, чтобы одна
    // страница не могла выдать свой диалог за диалог другой.

    fun pageAlert(tab: Tab, message: String) {
        if (tab !== active) {
            tab.view?.impl?.alertClosed()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(Store.siteOf(tab.url))
            .setMessage(message)
            .setPositiveButton("OK", null)
            .setOnDismissListener { tab.view?.impl?.alertClosed() }
            .show()
    }

    fun pageConfirm(tab: Tab, message: String) {
        if (tab !== active) {
            tab.view?.impl?.confirmClosed(false)
            return
        }
        var accepted = false
        AlertDialog.Builder(this)
            .setTitle(Store.siteOf(tab.url))
            .setMessage(message)
            .setPositiveButton("OK") { _, _ -> accepted = true }
            .setNegativeButton("Отмена", null)
            .setOnDismissListener { tab.view?.impl?.confirmClosed(accepted) }
            .show()
    }

    fun pagePrompt(tab: Tab, message: String, default: String) {
        if (tab !== active) {
            tab.view?.impl?.promptClosed(null)
            return
        }
        askText(message, default) { tab.view?.impl?.promptClosed(it) }
    }

    private fun askText(title: String, initial: String, answer: (String?) -> Unit) {
        val input = EditText(this).apply { setText(initial) }
        var result: String? = null
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("OK") { _, _ -> result = input.text.toString() }
            .setNegativeButton("Отмена", null)
            .setOnDismissListener { answer(result) }
            .show()
    }

    fun pageSelect(tab: Tab, labels: Array<String>, ids: IntArray, enabled: BooleanArray, selectedIndex: Int) {
        var chosen = -1
        AlertDialog.Builder(this)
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
        val dialog = DatePickerDialog(this, { _, year, month, day ->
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
            startActivityForResult(intent, PICK_FILES)
        } catch (e: ActivityNotFoundException) {
            filePickerTab = null
            tab.view?.impl?.filePickerClosed(emptyArray(), IntArray(0))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == PICK_EXTENSION) {
            data?.data?.takeIf { resultCode == RESULT_OK }?.let { installExtension(it) }
            return
        }
        if (requestCode != PICK_FILES)
            return
        val tab = filePickerTab ?: return
        filePickerTab = null
        val uris = mutableListOf<Uri>()
        if (resultCode == RESULT_OK && data != null) {
            val clip = data.clipData
            if (clip != null)
                (0 until clip.itemCount).mapNotNullTo(uris) { clip.getItemAt(it).uri }
            else
                data.data?.let { uris.add(it) }
        }
        val names = mutableListOf<String>()
        val descriptors = mutableListOf<Int>()
        for (uri in uris) {
            val descriptor = runCatching { contentResolver.openFileDescriptor(uri, "r")?.detachFd() }.getOrNull() ?: continue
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
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        return name ?: "file"
    }

    fun fullscreen(tab: Tab, enter: Boolean) {
        if (!enter) {
            if (tab === fullscreenTab)
                leaveFullscreen(byUser = false)
            return
        }
        if (tab !== active) {
            tab.view?.impl?.denyFullscreenWindow()
            return
        }
        fullscreenTab = tab
        stopEditing()
        bar.visibility = View.GONE
        progress.visibility = View.GONE
        window.insetsController?.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        window.insetsController?.hide(WindowInsets.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Без панели страница может нарисовать свою с любым адресом, поэтому называем настоящий.
        Toast.makeText(this, "На весь экран: ${Store.siteOf(tab.url).orEmpty()}", Toast.LENGTH_LONG).show()
        content.post { tab.view?.impl?.takeIf { tab === fullscreenTab }?.setIsFullscreen(true) }
    }

    private fun leaveFullscreen(byUser: Boolean) {
        val tab = fullscreenTab ?: return
        fullscreenTab = null
        tab.view?.impl?.let {
            if (byUser)
                it.exitFullscreen()
            it.setIsFullscreen(false)
        }
        bar.visibility = View.VISIBLE
        window.insetsController?.show(WindowInsets.Type.systemBars())
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", text))
    }

    // ---------------------------------------------------------------- настройки движка

    /** Постоянные настройки. Движок хранит их сам и принимает изменения как JSON. */
    private fun applySettings() {
        val lists = JSONArray()
        for ((name, number) in listOf("adguardRussian" to 1, "adguardMobile" to 11)) {
            lists.put(JSONObject().put("identifier", name).put("enabled", true)
                .put("url", "https://filters.adtidy.org/extension/ublock/filters/$number.txt"))
        }
        val blockers = JSONObject()
            .put("enabled", true)
            .put("builtInLists", JSONObject().put("easyList", true).put("easyPrivacy", true))
            .put("customSubscriptions", lists)
        fun background(updates: Boolean) = JSONObject()
            .put("enabled", true)
            .put("features", JSONObject().put("contentBlockerSubscriptionUpdates", updates))
        nativeUpdateSettings(JSONObject()
            // Без этого движок при каждом запуске стирает сессионные куки и сайты разлогинивают.
            .put("restorePreviousSession", true)
            .put("globalPrivacyControl", true)
            // Движок хранит языки сам, поэтому без своего значения отправляем системные, иначе останутся старые.
            .put("languages", JSONArray(browserLanguages()))
            .put("contentBlockers", blockers)
            .put("backgroundNetworking", background(false))
            .toString())
        // Движок ищет списки для скачивания, когда обновления включаются.
        nativeUpdateSettings(JSONObject().put("backgroundNetworking", background(true)).toString())
    }

    private fun browserLanguages(): List<String> =
        settings.fingerprint(Fingerprint.LANGUAGES).split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty {
            val system = Locale.getDefault()
            listOf(system.toLanguageTag(), system.language).distinct()
        }

    /** Защиты, с которыми стартуют процессы движка. Задаются до его запуска. */
    private fun setUpEnvironment() {
        if (environmentReady)
            return
        environmentReady = true
        nativeSetEnvironment("LADYBIRD_CT_LOGS", File(filesDir, "ct-logs.cnf").absolutePath)
        nativeSetEnvironment("LADYBIRD_GUARD_LOCAL_NETWORK", "1")
        val jit = settings.jit
        nativeSetEnvironment("LADYBIRD_FORBID_NEW_EXECUTABLE_MEMORY", if (jit) null else "1")
        nativeSetEnvironment("LIBWASM_JIT", if (jit) null else "off")
        // Больше двух потоков компиляции не помещаются в адресное пространство части телефонов.
        nativeSetEnvironment("LIBJS_JIT", if (jit) "compile-threads=2" else "off")
        nativeSetEnvironment("LADYBIRD_FORCE_CPU_PAINTING", if (settings.cpuPainting) "1" else null)
        nativeSetEnvironment("LADYBIRD_UNSANDBOXED_GPU", if (!settings.cpuPainting && settings.unsandboxedGpu) "1" else null)
        nativeSetEnvironment("LADYBIRD_DISABLE_WEBGL", if (settings.webgl) null else "1")
        nativeSetEnvironment("LADYBIRD_DEBUG_LOG", if (settings.debugLog) "1" else null)
        nativeSetEnvironment("LADYBIRD_DISABLE_AV1", if (settings.av1) null else "1")
        nativeSetEnvironment("LADYBIRD_DEVTOOLS", if (settings.devTools) "1" else null)

        // Зерно шума новое при каждом запуске.
        val random = SecureRandom()
        fun seed(on: Boolean) = if (on) (random.nextLong() ushr 1).toString() else null
        nativeSetEnvironment("LADYBIRD_NOISE_CANVAS", seed(settings.noiseCanvas))
        nativeSetEnvironment("LADYBIRD_NOISE_WEBGL", seed(settings.noiseWebgl))
        nativeSetEnvironment("LADYBIRD_NOISE_AUDIO", seed(settings.noiseAudio))
        nativeSetEnvironment("LADYBIRD_WEBRTC_HIDE_IP", if (settings.webrtc == WebRtc.HIDE_IP) "1" else null)
        nativeSetEnvironment("LADYBIRD_DISABLE_WEBRTC", if (settings.webrtc == WebRtc.OFF) "1" else null)
        fun own(field: Fingerprint) = settings.fingerprint(field).ifEmpty { null }
        nativeSetEnvironment("LADYBIRD_USER_AGENT", own(Fingerprint.USER_AGENT))
        nativeSetEnvironment("LADYBIRD_TIMEZONE", own(Fingerprint.TIMEZONE))
        nativeSetEnvironment("LADYBIRD_CORES", own(Fingerprint.CORES))
        nativeSetEnvironment("LADYBIRD_SCREEN", own(Fingerprint.SCREEN))
        nativeSetEnvironment("LADYBIRD_GL_VENDOR", own(Fingerprint.GL_VENDOR) ?: if (settings.hideGpu) "WebKit" else null)
        nativeSetEnvironment("LADYBIRD_GL_RENDERER", own(Fingerprint.GL_RENDERER) ?: if (settings.hideGpu) "WebKit WebGL" else null)
    }

    /** Распаковывает ресурсы движка из APK после установки или обновления. */
    private fun unpackResources(root: File) {
        val certificates = File(filesDir, "cacert.pem")
        if (!certificates.exists())
            SystemCertificates.write(certificates)
        val version = packageManager.getPackageInfo(packageName, 0).lastUpdateTime.toString()
        val stamp = File(root, ".version")
        if (stamp.exists() && stamp.readText() == version)
            return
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

    // ---------------------------------------------------------------- вызовы из C++
    // Имена и сигнатуры проверяются движком при запуске: все методы должны существовать.

    private fun scheduleEventLoop() {
        mainExecutor.execute { execMainEventLoop() }
    }

    private fun openUrlInNewTabFromHub(url: String, activate: Boolean, isPrivate: Boolean) {
        val tab = Tab(this, url)
        tabs.add(tab)
        if (activate) {
            show(tab)
        } else {
            tab.load(url)
            active?.let { refresh(it) }
        }
    }

    private fun setClipboardText(text: String) {
        copy(text)
    }

    private fun clipboardText(): String {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip ?: return ""
        if (clip.itemCount == 0)
            return ""
        return clip.getItemAt(0).coerceToText(this)?.toString() ?: ""
    }

    /** status: 0 идёт, 1 пауза, 2 готово, 3 отменено, 4 ошибка. */
    private fun onDownloadChanged(id: Long, url: String, destination: String, status: Int, downloaded: Long, total: Long,
        isPrivate: Boolean, error: String?) {
        val file = File(destination)
        if (status == 0 || status == 1) {
            if (status == 0 && id !in engineDownloads)
                Toast.makeText(this, "Скачивается ${file.name}", Toast.LENGTH_SHORT).show()
            engineDownloads[id] = EngineDownload(file.name, downloaded, total, status == 1)
            return
        }
        engineDownloads.remove(id)
        if (status == 2) {
            if (file.extension.equals("apk", ignoreCase = true))
                askToKeepApk(file)
            else
                keepDownload(file)
        } else if (status == 4) {
            Toast.makeText(this, "Ошибка загрузки ${file.name}", Toast.LENGTH_LONG).show()
        }
    }

    private fun keepDownload(file: File) {
        try {
            downloads.importFile(file)
            Toast.makeText(this, "Скачано: ${file.name}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось сохранить: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** Страница могла начать загрузку сама, поэтому APK попадает в «Загрузки» только с согласия. */
    private fun askToKeepApk(file: File) {
        var accepted = false
        AlertDialog.Builder(this)
            .setTitle("Сохранить ${file.name}?")
            .setMessage("APK может установить приложение на телефон.")
            .setPositiveButton("Сохранить") { _, _ -> accepted = true }
            .setNegativeButton("Удалить", null)
            .setOnDismissListener { if (accepted) keepDownload(file) else file.delete() }
            .show()
    }

    private fun onIsolatedLauncherTaken() {
        isolated?.taken()
    }

    private fun preferredLanguages(): Array<String> {
        val locales = resources.configuration.locales
        return Array(locales.size()) { locales[it].toLanguageTag() }
    }

    // Ссылки tel:, mailto:, tg: и подобные, которые открывают другие приложения.

    private fun externalIntent(url: String): Intent? {
        val scheme = Uri.parse(url).scheme?.lowercase() ?: return null
        if (scheme in setOf("http", "https", "file", "content", "intent", "data", "javascript", "about"))
            return null
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        return if (intent.resolveActivity(packageManager) != null) intent else null
    }

    private fun onResolveExternalUrl(requestId: Long, url: String) {
        val intent = externalIntent(url)
        if (intent == null) {
            nativeExternalUrlHandlerResolved(requestId, -1, "")
            return
        }
        val handler = nextExternalLink++
        externalLinks[handler] = intent
        nativeExternalUrlHandlerResolved(requestId, handler, "другое приложение")
    }

    private fun onLaunchExternalUrl(handler: Long, requestId: Long, url: String) {
        val intent = externalLinks[handler] ?: externalIntent(url)
        val launched = intent != null && runCatching { startActivity(intent) }.isSuccess
        nativeExternalUrlLaunched(requestId, launched)
    }

    private fun onReleaseExternalUrlHandler(handler: Long) {
        externalLinks.remove(handler)
    }

    private fun onConfirmExternalUrl(viewId: Long, answerId: Long, url: String, initiator: String, applicationName: String,
        isPrivate: Boolean) {
        var accepted = false
        AlertDialog.Builder(this)
            .setTitle("Открыть в другом приложении?")
            .setMessage(url.take(200))
            .setPositiveButton("Открыть") { _, _ -> accepted = true }
            .setNegativeButton("Отмена", null)
            .setOnDismissListener { nativeAnswerView(viewId, answerId, accepted) }
            .show()
    }

    // ---------------------------------------------------------------- разрешения сайтов

    private val permissionPrompts = HashMap<Tab, AlertDialog>()
    private var androidRequest: ((Boolean) -> Unit)? = null
    private val waitingAndroidRequests = ArrayDeque<Pair<Array<String>, (Boolean) -> Unit>>()

    fun askPermission(tab: Tab, answerId: Long, permission: Int, origin: String, systemDenied: Boolean) {
        // Фоновая вкладка не должна выдавать свой вопрос за вопрос той, что на экране.
        if (tab !== active) {
            tab.view?.impl?.answerPermissionRequest(answerId, WebViewImplementation.PROMPT_DISMISSED)
            return
        }
        val site = Store.siteOf(origin) ?: origin
        val what = when (permission) {
            WebViewImplementation.PERMISSION_CAMERA -> "камеру"
            WebViewImplementation.PERMISSION_GEOLOCATION -> "местоположение"
            WebViewImplementation.PERMISSION_MICROPHONE -> "микрофон"
            else -> "уведомления"
        }
        var outcome = WebViewImplementation.PROMPT_DISMISSED
        val builder = AlertDialog.Builder(this).setTitle(site)
        if (systemDenied) {
            builder.setMessage("Сайту нужен доступ ($what), но приложению он запрещён в настройках Android.")
                .setPositiveButton("Настройки") { _, _ -> openAppSettings() }
                .setNegativeButton("Закрыть", null)
        } else {
            builder.setMessage("Разрешить сайту $what?")
                .setPositiveButton("Разрешить") { _, _ -> outcome = WebViewImplementation.PROMPT_ALLOW_ALWAYS }
                .setNegativeButton("Запретить") { _, _ -> outcome = WebViewImplementation.PROMPT_BLOCK }
            if (permission != WebViewImplementation.PERMISSION_NOTIFICATIONS)
                builder.setNeutralButton("Только сейчас") { _, _ -> outcome = WebViewImplementation.PROMPT_ALLOW_ONCE }
        }
        val dialog = builder.create()
        dialog.setOnDismissListener {
            permissionPrompts.remove(tab, dialog)
            val allowed = outcome == WebViewImplementation.PROMPT_ALLOW_ALWAYS || outcome == WebViewImplementation.PROMPT_ALLOW_ONCE
            if (!allowed) {
                tab.view?.impl?.answerPermissionRequest(answerId, outcome)
            } else {
                // Местоположение и микрофон у Android спрашиваются, когда сайт ими впервые воспользуется.
                val needed = when {
                    permission == WebViewImplementation.PERMISSION_CAMERA -> arrayOf(Manifest.permission.CAMERA)
                    permission == WebViewImplementation.PERMISSION_NOTIFICATIONS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                        arrayOf(Manifest.permission.POST_NOTIFICATIONS)
                    else -> emptyArray()
                }
                withAndroidPermission(needed) { granted ->
                    tab.view?.impl?.answerPermissionRequest(answerId, if (granted) outcome else WebViewImplementation.PROMPT_DISMISSED)
                }
            }
        }
        permissionPrompts[tab] = dialog
        dialog.show()
        // Чтобы страница не подставила вопрос под палец в момент нажатия.
        val buttons = listOfNotNull(dialog.getButton(AlertDialog.BUTTON_POSITIVE), dialog.getButton(AlertDialog.BUTTON_NEUTRAL))
        buttons.forEach { it.isEnabled = false }
        content.postDelayed({ buttons.forEach { it.isEnabled = true } }, 600)
    }

    fun cancelPermissionPrompt(tab: Tab) {
        val dialog = permissionPrompts.remove(tab) ?: return
        dialog.setOnDismissListener(null)
        dialog.dismiss()
    }

    private fun openAppSettings() {
        runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    private fun withAndroidPermission(permissions: Array<String>, then: (Boolean) -> Unit) {
        if (permissions.isEmpty() || permissions.any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            then(true)
            return
        }
        if (androidRequest != null) {
            waitingAndroidRequests.addLast(permissions to then)
            return
        }
        androidRequest = then
        requestPermissions(permissions, ASK_ANDROID)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != ASK_ANDROID)
            return
        val then = androidRequest ?: return
        androidRequest = null
        then(grantResults.any { it == PackageManager.PERMISSION_GRANTED })
        waitingAndroidRequests.removeFirstOrNull()?.let { (next, callback) -> withAndroidPermission(next, callback) }
    }

    private val geolocation: Geolocation
        get() = sharedGeolocation ?: Geolocation(applicationContext, object : Geolocation.Callbacks {
            override fun onAuthorizationChanged(authorization: Int) {
                current?.nativeGeolocationAuthorizationChanged(authorization)
            }

            override fun onPosition(id: Long, values: DoubleArray) {
                current?.nativeGeolocationPosition(id, values)
            }

            override fun onError(id: Long, type: Int, message: String) {
                current?.nativeGeolocationError(id, type, message)
            }

            override fun requestPermission(): Boolean {
                val activity = current ?: return false
                activity.withAndroidPermission(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                    sharedGeolocation?.onPermissionResult(it)
                }
                return true
            }
        }).also { sharedGeolocation = it }

    private fun locationAuthorization(): Int = geolocation.authorization

    /** Один из Geolocation.REQUEST_*. */
    private fun onGeolocationRequest(kind: Int, id: Long) {
        when (kind) {
            Geolocation.REQUEST_START -> geolocation.start()
            Geolocation.REQUEST_POSITION -> geolocation.requestPosition(id)
            Geolocation.REQUEST_CANCEL_POSITION -> geolocation.cancelPositionRequest(id)
            Geolocation.REQUEST_WATCH -> geolocation.startWatching(id)
            Geolocation.REQUEST_STOP_WATCHING -> geolocation.stopWatching(id)
        }
    }

    /** Устройство 0 — микрофон, 1 — камера. Ответ: 0 ещё не спрашивали, 1 можно, 2 нельзя. */
    private fun captureAuthorization(device: Int): Int = when {
        checkSelfPermission(capturePermission(device)) == PackageManager.PERMISSION_GRANTED -> 1
        captureDenied[device] -> DENIED
        else -> 0
    }

    private fun capturePermission(device: Int) = if (device == 1) Manifest.permission.CAMERA else Manifest.permission.RECORD_AUDIO

    private fun onCaptureAuthorizationRequest(device: Int) {
        withAndroidPermission(arrayOf(capturePermission(device))) { granted ->
            if (!granted)
                captureDenied[device] = true
            nativeCaptureAuthorizationChanged(device, captureAuthorization(device))
        }
    }

    private val notifications: SiteNotifications
        get() = sharedNotifications ?: SiteNotifications(applicationContext) { id, event ->
            current?.nativeNotificationEvent(id, event)
        }.also { sharedNotifications = it }

    private fun onShowNotification(id: Long, replaces: Long, title: String, body: String, attribution: String, silent: Int,
        renotify: Boolean, pixels: IntArray?, width: Int, height: Int) {
        val icon = pixels?.let { Bitmap.createBitmap(it, width, height, Bitmap.Config.ARGB_8888) }
        notifications.show(id, replaces, title, body, attribution, silent == 1, renotify, icon)
    }

    private fun onCloseNotification(id: Long) = notifications.close(id)

    private class Decision(val origin: String, val permission: String, val value: String)

    private fun sitePermissionDecisions(): List<Decision> = runCatching {
        val array = JSONArray(nativeSitePermissionDecisions())
        (0 until array.length()).map { index ->
            val entry = array.getJSONObject(index)
            Decision(entry.getString("origin"), entry.getString("permission"), entry.getString("decision"))
        }
    }.getOrDefault(emptyList())

    private fun showSitePermissions() {
        var screen: Dialog? = null
        screen = listScreen("Разрешения сайтов", {
            sitePermissionDecisions().sortedBy { it.origin }.map { decision ->
                val name = when (decision.permission) {
                    "camera" -> "Камера"
                    "microphone" -> "Микрофон"
                    "geolocation" -> "Местоположение"
                    "notifications" -> "Уведомления"
                    else -> decision.permission
                }
                val state = if (decision.value == "block") "запрещено" else "разрешено"
                Row(decision.origin.substringAfter("://"), "$name: $state. Нажми, чтобы поменять", open = {
                    screen?.dismiss()
                    val next = if (decision.value == "block") "allow" else "block"
                    nativeSetSitePermissionDecision(decision.origin, decision.permission, next)
                    showSitePermissions()
                }, remove = { nativeSetSitePermissionDecision(decision.origin, decision.permission, "") })
            }
        })
    }

    // Passkeys и перевод не поддерживаются.
    private fun onPasskeyVerifyUser(verificationId: Long, action: String) {
        nativePasskeyUserVerified(verificationId, false)
    }

    private fun hasTranslator(): Boolean = false
    private fun onPasskeyCancelUserVerification(verificationId: Long) {}
    private fun onPasskeysSave(credentialsJson: ByteArray) {}
    private fun onCopiedImage(png: ByteArray) {}
    private fun onMediaPlayingChanged(isAnyPlaying: Boolean) {}
    private fun onMediaSessionChanged(hasSession: Boolean, title: String?, artist: String?, album: String?, artwork: IntArray?,
        artworkWidth: Int, artworkHeight: Int, playing: Boolean, durationMs: Long, positionMs: Long, rate: Float, actions: Int) {}
    private fun onUpgradedToHttps(host: String, isPrivate: Boolean) {}
    private fun onMakeDefaultBrowserRequest() {}
    private fun onExtensionActionsChanged(ids: Array<String>, names: Array<String>, badges: Array<String>, enabled: BooleanArray,
        hasOptions: BooleanArray, runsInIncognito: BooleanArray, icons: Array<Any?>, widths: IntArray, heights: IntArray,
        hasLoadedExtensions: Boolean) {
        extensionButtons = ids.indices.map { i ->
            val icon = (icons[i] as? IntArray)?.takeIf { widths[i] > 0 && heights[i] > 0 }
                ?.let { android.graphics.Bitmap.createBitmap(it, widths[i], heights[i], android.graphics.Bitmap.Config.ARGB_8888) }
            ExtensionButton(ids[i], names[i], badges[i], icon)
        }
    }

    private fun onExtensionPopupOpen(viewId: Long, ownerViewId: Long, name: String, width: Int, height: Int) {
        // Окно открывается над вкладкой, для которой его просили. Если открыта уже другая, оно не нужно.
        if (active?.view?.impl?.takeIf { it.isInitialized }?.viewId != ownerViewId) {
            nativeExtensionPopupDismissed(viewId)
            return
        }
        extensionPopup?.dismiss()
        extensionPopup = ExtensionPopup(this, viewId, name, height) { popup ->
            nativeExtensionPopupDismissed(popup.viewId)
            if (extensionPopup === popup)
                extensionPopup = null
        }
    }

    private fun onExtensionPopupResize(viewId: Long, width: Int, height: Int) {
        extensionPopup?.takeIf { it.viewId == viewId }?.resize(height)
    }

    private fun onExtensionPopupShow(viewId: Long) {
        val popup = extensionPopup?.takeIf { it.viewId == viewId } ?: return
        popup.show()
        nativeExtensionPopupDidShow(viewId)
    }

    private fun onExtensionPopupClose(viewId: Long) {
        extensionPopup?.takeIf { it.viewId == viewId }?.dismiss()
    }

    private fun onExtensionPrompt(requestId: Long, isInstall: Boolean, title: String, message: String) {
        var accepted = false
        extensionPrompts[requestId] = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(if (isInstall) "Добавить" else "Разрешить") { _, _ -> accepted = true }
            .setNegativeButton("Отмена", null)
            .setOnDismissListener {
                extensionPrompts.remove(requestId)
                nativeAnswerExtensionPrompt(requestId, isInstall, accepted)
            }
            .show()
    }

    private fun onExtensionPromptClose(requestId: Long) {
        val dialog = extensionPrompts.remove(requestId) ?: return
        dialog.setOnDismissListener(null)
        dialog.dismiss()
    }

    private fun onExtensionNotice(title: String, text: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }

    private fun onChooseExtensionToInstall() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        runCatching { startActivityForResult(intent, PICK_EXTENSION) }
    }

    /** Расширения просят что-то сделать с вкладками. Умеем только переключить вкладку. */
    private fun onWindowRequest(requestId: Long, kind: Int, viewId: Long) {
        val tab = tabs.firstOrNull { it.view?.impl?.takeIf { impl -> impl.isInitialized }?.viewId == viewId }
        if (kind == WINDOW_REQUEST_ACTIVATE_TAB && tab != null) {
            show(tab)
            nativeWindowRequestDone(requestId, null)
        } else {
            nativeWindowRequestDone(requestId, "This browser can't do that")
        }
    }

    private fun onTranslatorDetectLanguage(requestId: Long, text: String, hint: String) {}
    private fun onTranslatorTargetLanguages(requestId: Long, source: String, languages: Array<String>) {}
    private fun onTranslatorCreateSession(sessionId: Long, source: String, target: String) {}
    private fun onTranslatorCloseSession(sessionId: Long) {}
    private fun onTranslatorTranslate(requestId: Long, sessionId: Long, texts: Array<String>, tokens: IntArray, keepAsIs: BooleanArray) {}
    private fun onTranslatorOpenSettings() {}

    // ---------------------------------------------------------------- функции C++

    private external fun initNativeCode(
        nativeLibraryDir: String, resourceDir: String, dataDir: String, cacheDir: String, downloadsDir: String,
        certificatesPath: String, tag: String, timerService: TimerExecutorService, darkMode: Boolean
    ): Boolean

    private external fun execMainEventLoop()
    private external fun setDarkMode(dark: Boolean)
    private external fun nativeUpdateSettings(changes: String)
    private external fun nativeSetSitePermissionDecision(origin: String, permission: String, decision: String)
    private external fun nativeSitePermissionDecisions(): String
    private external fun nativeGeolocationAuthorizationChanged(authorization: Int)
    private external fun nativeGeolocationPosition(id: Long, values: DoubleArray)
    private external fun nativeNotificationEvent(id: Long, event: Int)
    private external fun nativeClearBrowsingData(sinceMilliseconds: Long, history: Boolean, cachedFiles: Boolean, siteData: Boolean)
    private external fun nativePauseAllMedia(resumeLater: Boolean)
    private external fun nativeResumeDownload(id: Long)
    private external fun nativeCancelDownload(id: Long)
    private external fun nativeGeolocationError(id: Long, type: Int, message: String)
    private external fun nativeCaptureAuthorizationChanged(device: Int, authorization: Int)

    companion object {
        private const val PICK_FILES = 1
        private const val PICK_EXTENSION = 2
        private const val ASK_ANDROID = 3
        private const val WINDOW_REQUEST_ACTIVATE_TAB = 1
        private const val DENIED = 2

        init {
            System.loadLibrary("ladybird")
        }

        // Движок живёт дольше активности, и это вместе с ним.
        private val timer = TimerExecutorService()
        private var isolated: IsolatedHelperService.Pool? = null
        private var environmentReady = false

        // Движок отвечает и после пересоздания активности, поэтому ответы идут в нынешнюю.
        private var current: LadybirdActivity? = null
        private var sharedGeolocation: Geolocation? = null
        private var sharedNotifications: SiteNotifications? = null
        private val captureDenied = BooleanArray(2)

        // Без @JvmStatic: C++ ждёт имя с Companion.
        private external fun nativeSetEnvironment(name: String, value: String?)

        @JvmStatic private external fun nativeAddIsolatedLauncher(fd: Int)
        @JvmStatic private external fun nativeReportWindow(windowKey: Long, isPrivate: Boolean, isFocused: Boolean,
            isClosing: Boolean, viewIds: LongArray, currentIndex: Int, width: Int, height: Int)
        @JvmStatic private external fun nativeWindowRequestDone(requestId: Long, error: String?)
        @JvmStatic private external fun nativeExtensionActionClicked(ownerViewId: Long, extensionId: String)
        @JvmStatic private external fun nativeExtensionPopupDidShow(viewId: Long)
        @JvmStatic private external fun nativeExtensionPopupDismissed(viewId: Long)
        @JvmStatic private external fun nativeInstallExtensionFromFile(path: String)
        @JvmStatic private external fun nativeAnswerExtensionPrompt(requestId: Long, isInstall: Boolean, accepted: Boolean)
        @JvmStatic private external fun nativeExternalUrlHandlerResolved(requestId: Long, handler: Long, applicationName: String)
        @JvmStatic private external fun nativeExternalUrlLaunched(requestId: Long, launched: Boolean)
        @JvmStatic private external fun nativeAnswerView(viewId: Long, answerId: Long, answer: Boolean)
        @JvmStatic private external fun nativePasskeyUserVerified(verificationId: Long, verified: Boolean)
    }
}
