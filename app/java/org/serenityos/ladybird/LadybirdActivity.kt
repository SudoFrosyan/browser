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
import android.app.Dialog
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import java.io.File

class LadybirdActivity : Activity() {
    lateinit var store: Store
        private set
    lateinit var downloads: Downloads
        private set
    private lateinit var config: EngineConfig
    val dialogs = PageDialogs(this)
    val permissions = PermissionPrompts(this)
    val links = ExternalLinks(this)
    private val siteData = SiteData(this)
    lateinit var settings: Settings
        private set
    private var extensionButtons = emptyList<ExtensionButton>()
    private var extensionPopup: ExtensionPopup? = null
    private val extensionPrompts = HashMap<Long, AlertDialog>()
    private var reportedTabs = ""
    private val tabs = mutableListOf<Tab>()
    private var active: Tab? = null
    val activeTab: Tab? get() = active
    val openTabs: List<Tab> get() = tabs
    private var started = false

    private lateinit var content: FrameLayout
    private lateinit var bar: LinearLayout
    private lateinit var address: EditText
    private lateinit var counter: TextView
    private lateinit var menuButton: TextView
    private lateinit var progress: ProgressBar

    private var tabList: Dialog? = null
    private var fullscreenTab: Tab? = null

    /** Загрузки, которые качает сам движок: DownloadManager о них не знает. */
    class EngineDownload(val name: String, val bytes: Long, val total: Long, val paused: Boolean)
    val engineDownloads = LinkedHashMap<Long, EngineDownload>()

    // ---------------------------------------------------------------- жизненный цикл

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        store = Store(this)
        downloads = Downloads(this)
        settings = Settings(this)
        config = EngineConfig(this, settings)
        val resources = File(filesDir, "Lagom")
        config.unpackResources(resources)
        SystemCertificates.waitForRefresh()
        if (!environmentReady) {
            environmentReady = true
            config.setUpEnvironment { name, value -> nativeSetEnvironment(name, value) }
        }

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
        config.applySettings { nativeUpdateSettings(it) }
        nativeSetUpgradesToHttps(settings.httpsOnly)
        setDarkMode(isNight)
        WebViewImplementation.setMobileUserAgent(!settings.desktop)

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
        permissions.cancelAll()
        if (current === this)
            current = null
        if (started) {
            tabList?.dismiss()
            tabs.forEach { it.close() }
            tabs.clear()
            WebViewImplementation.clearPrivateBrowsingData()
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
        // В приватной вкладке панель подкрашена, а клавиатуру просим не запоминать набранное.
        bar.setBackgroundColor(if (tab.isPrivate) PRIVATE_TINT else 0)
        address.hint = if (tab.isPrivate) "Приватная вкладка" else "Поиск или адрес"
        address.imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            (if (tab.isPrivate) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0)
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
        if (!tab.isPrivate)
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

    private fun newTab(isPrivate: Boolean = false) {
        val tab = Tab(this, isPrivate = isPrivate)
        tabs.add(tab)
        show(tab)
        address.requestFocus()
    }

    fun openInNewTab(url: String, opener: Tab? = null, isPrivate: Boolean = opener?.isPrivate == true) {
        val tab = Tab(this, opener = opener, isPrivate = isPrivate)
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
        // Закрылась последняя приватная вкладка: куки и данные, набранные в них, больше не нужны.
        if (tab.isPrivate && tabs.none { it.isPrivate })
            WebViewImplementation.clearPrivateBrowsingData()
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
                    (if (tab === active) "● " else "") + (if (tab.isPrivate) "Приватная · " else "") + tab.label,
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
        // Приватные вкладки на диск не попадают.
        val kept = tabs.filter { !it.isPrivate }
        store.saveTabs(kept.map { SavedTab(it.url, it.title) }, kept.indexOf(active))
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
            "Приватная вкладка" to { newTab(true) },
            "История" to { open(HistoryActivity::class.java) },
            "Загрузки" to { open(DownloadsActivity::class.java) },
            "Расширения" to ::showExtensions,
            "Куки" to { open(CookiesActivity::class.java) },
            "Разрешения сайтов" to { open(SitePermissionsActivity::class.java) },
            "Удалить данные" to siteData::ask,
            "Открыть в другом приложении" to { active?.url?.takeIf { Store.isWeb(it) }?.let { links.openOutside(it) }; Unit },
            "Режим ПК: ${if (settings.desktop) "вкл" else "выкл"}" to ::toggleDesktop,
            "Масштаб" to ::showZoom,
            "Консоль" to ::openConsole,
            "Настройки" to { open(SettingsActivity::class.java) },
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

    private fun open(screen: Class<out ScreenActivity>) = startActivity(Intent(this, screen))

    /** Открывает адрес в текущей вкладке. */
    fun openHere(url: String) {
        active?.let { it.load(url); show(it) }
    }

    // ---------------------------------------------------------------- страница

    private fun toggleDesktop() {
        settings.desktop = !settings.desktop
        WebViewImplementation.setMobileUserAgent(!settings.desktop)
        tabs.forEach { it.view?.desktopLayout = settings.desktop }
        active?.view?.impl?.reload()
    }

    /** Масштаб страницы: щипок не уменьшает меньше исходного, а этот перестраивает страницу. */
    private fun showZoom() {
        val view = active?.view ?: return
        val dialog = AlertDialog.Builder(this)
            .setTitle("Масштаб")
            .setPositiveButton("Крупнее", null)
            .setNegativeButton("Мельче", null)
            .setNeutralButton("Сброс", null)
            .show()
        // Свои обработчики, чтобы окно не закрывалось после каждого нажатия.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { view.impl.zoom(1) }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { view.impl.zoom(-1) }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { view.impl.zoom(0) }
    }

    /** Eruda: консоль, элементы, сеть и хранилище прямо на странице. Пропадает после перезагрузки. */
    private fun openConsole() {
        val view = active?.view ?: return
        val source = assets.open("eruda.js").bufferedReader().use { it.readText() }
        // define и module спрятаны, чтобы библиотека не ушла в загрузчик модулей самой страницы.
        val script = "(function(){var define,module,exports;if(!window.eruda){$source\n;eruda.init()}eruda.show()})();void 0"
        view.loadURL("javascript:" + Uri.encode(script))
    }

    /** Переменные окружения движок читает один раз, поэтому нужен новый процесс. */
    fun restart() {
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
        // Расширения приватных вкладок не видят.
        val visible = tabs.filter { !it.isPrivate }
        val viewIds = visible.map { it.view?.impl?.takeIf { impl -> impl.isInitialized }?.viewId ?: -1L }.toLongArray()
        val current = visible.indexOf(active)
        val summary = "${viewIds.joinToString()}|$current"
        if (visible.isEmpty() || summary == reportedTabs)
            return
        reportedTabs = summary
        nativeReportWindow(1L, false, current >= 0, false, viewIds, current, content.width, content.height)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == PICK_EXTENSION)
            data?.data?.takeIf { resultCode == RESULT_OK }?.let { installExtension(it) }
        else if (requestCode == PageDialogs.PICK_FILES)
            dialogs.onFilesPicked(resultCode, data)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        this.permissions.onResult(requestCode, grantResults)
    }

    // ---------------------------------------------------------------- полный экран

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

    // ---------------------------------------------------------------- вызовы из C++
    // Имена и сигнатуры проверяются движком при запуске: все методы должны существовать.

    private fun scheduleEventLoop() {
        mainExecutor.execute { execMainEventLoop() }
    }

    private fun openUrlInNewTabFromHub(url: String, activate: Boolean, isPrivate: Boolean) {
        val tab = Tab(this, url, isPrivate = isPrivate)
        tabs.add(tab)
        if (activate) {
            show(tab)
        } else {
            tab.load(url)
            active?.let { refresh(it) }
        }
    }

    private fun setClipboardText(text: String) {
        copyText(text)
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

    private fun onResolveExternalUrl(requestId: Long, url: String) {
        nativeExternalUrlHandlerResolved(requestId, links.resolve(url), "другое приложение")
    }

    private fun onLaunchExternalUrl(handler: Long, requestId: Long, url: String) {
        nativeExternalUrlLaunched(requestId, links.launch(handler, url))
    }

    private fun onReleaseExternalUrlHandler(handler: Long) = links.release(handler)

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
                activity.permissions.withAndroidPermission(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) {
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
        permissions.withAndroidPermission(arrayOf(capturePermission(device))) { granted ->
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

    class Decision(val origin: String, val permission: String, val value: String)

    fun sitePermissionDecisions(): List<Decision> = runCatching {
        val array = JSONArray(nativeSitePermissionDecisions())
        (0 until array.length()).map { index ->
            val entry = array.getJSONObject(index)
            Decision(entry.getString("origin"), entry.getString("permission"), entry.getString("decision"))
        }
    }.getOrDefault(emptyList())

    fun setSitePermission(origin: String, permission: String, decision: String) =
        nativeSetSitePermissionDecision(origin, permission, decision)

    /** Движок пишет куки в файл или читает из него. Отдельной операции в протоколе нет: её ловит patch/engine.py. */
    fun exportCookies(file: File) = nativeSetSitePermissionDecision(file.absolutePath, "export-cookies", "")
    fun importCookies(file: File) = nativeSetSitePermissionDecision(file.absolutePath, "import-cookies", "")

    fun clearBrowsingData() = nativeClearBrowsingData(0L, true, true, true)
    fun resumeDownload(id: Long) = nativeResumeDownload(id)

    fun cancelDownload(id: Long) {
        nativeCancelDownload(id)
        engineDownloads.remove(id)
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
    private external fun nativeSetUpgradesToHttps(upgrades: Boolean)
    private external fun nativeGeolocationError(id: Long, type: Int, message: String)
    private external fun nativeCaptureAuthorizationChanged(device: Int, authorization: Int)

    companion object {
        // Не должен совпадать с PageDialogs.PICK_FILES и кодом разрешений.
        private const val PICK_EXTENSION = 2
        private const val PRIVATE_TINT = 0x447e57c2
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
        var current: LadybirdActivity? = null
            private set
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
