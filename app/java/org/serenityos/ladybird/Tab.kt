package org.serenityos.ladybird

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper

/**
 * Одна вкладка. Пока страницу не показывали (или движок её выгрузил), WebView нет и помнится только адрес.
 */
class Tab(
    private val browser: LadybirdActivity,
    var url: String = "",
    var title: String = "",
    /** Вкладка, открывшая эту: при закрытии возвращаемся к ней. */
    var opener: Tab? = null,
    /** Без истории и сохранения; куки отдельные и стираются с закрытием последней такой вкладки. */
    val isPrivate: Boolean = opener?.isPrivate == true,
) : WebViewClient {
    /** Типы, которых требует мост к движку. Перевод страниц не используется. */
    class TranslationTarget(val language: String, val needsDownload: Boolean, val downloading: Boolean)
    class TranslationState(val offered: Boolean, val translated: Boolean, val targets: List<TranslationTarget>, val target: String?)

    var view: WebView? = null
        private set
    var isLoading = false
    var progress = 0
    var canGoBack = false
    var crashed = false
    private var discardedState = -1L
    /** Адрес, который попросили загрузить: новый WebView сначала показывает about:blank. */
    private var goingTo: String? = null

    val label: String get() = title.ifBlank { url.ifBlank { "Новая вкладка" } }

    fun ensureView(existingViewId: Long = -1): WebView {
        view?.let { return it }
        val created = WebView(browser)
        created.client = this
        created.desktopLayout = browser.settings.desktop
        created.initialize(isPrivate, existingViewId)
        if (discardedState >= 0) {
            created.impl.restoreStateOfDiscardedTab(discardedState)
            discardedState = -1
        }
        view = created
        crashed = false
        browser.sizeView(created)
        return created
    }

    fun load(target: String) {
        url = target
        goingTo = target
        isLoading = true
        progress = 10
        ensureView().loadURL(target)
        browser.tabChanged(this)
    }

    fun onFrameForTiming() {}

    fun close() {
        release()
        if (discardedState >= 0) {
            WebViewImplementation.forgetStateOfDiscardedTab(discardedState)
            discardedState = -1
        }
    }

    private fun release() {
        val old = view ?: return
        view = null
        browser.detach(old)
        old.dispose()
        isLoading = false
    }

    private fun isBlankOnTheWay(address: String) = address == BLANK && goingTo != null && goingTo != BLANK

    override fun onLoadStart(url: String, isRedirect: Boolean) {
        if (url == ERROR)
            return
        if (!isBlankOnTheWay(url)) {
            goingTo = null
            this.url = url
        }
        isLoading = true
        progress = 30
        browser.tabChanged(this)
    }

    override fun onLoadFinish(url: String, isErrorPage: Boolean) {
        if (isBlankOnTheWay(url))
            return
        goingTo = null
        isLoading = false
        if (url != ERROR && url != BLANK)
            this.url = url
        if (!isErrorPage)
            browser.pageVisited(this)
        browser.tabChanged(this)
    }

    override fun onUrlChange(url: String) {
        if (url == ERROR || url == BLANK)
            return
        this.url = url
        browser.tabChanged(this)
    }

    override fun onTitleChange(title: String) {
        this.title = title
        if (!isLoading)
            browser.pageVisited(this)
        browser.tabChanged(this)
    }

    override fun onNavigationButtonsStateChanged(back: Boolean, forward: Boolean) {
        canGoBack = back
    }

    override fun onFaviconChange(favicon: Bitmap) {}
    override fun onThemeColorChange(color: Int) {}
    override fun onPullToRefresh(progress: Float) {}

    override fun onPullToRefreshEnd(refresh: Boolean) {
        if (refresh)
            view?.impl?.reload()
    }

    override fun onNewWebView(activate: Boolean, pageIndex: Long): String? =
        browser.openFromPage(this, activate, pageIndex)

    override fun onCloseRequested() = browser.closeLater(this)
    override fun onActivateRequested() = browser.show(this)

    override fun onContextMenu(kind: Int, url: String?, x: Int, y: Int, hasImage: Boolean) =
        browser.dialogs.contextMenu(this, kind, url)

    override fun onRequestAlert(message: String) = browser.dialogs.pageAlert(this, message)
    override fun onRequestConfirm(message: String) = browser.dialogs.pageConfirm(this, message)
    override fun onRequestPrompt(message: String, default: String) = browser.dialogs.pagePrompt(this, message, default)

    override fun onRequestSelectDropdown(labels: Array<String>, ids: IntArray, enabled: BooleanArray, selectedIndex: Int) =
        browser.dialogs.pageSelect(this, labels, ids, enabled, selectedIndex)

    override fun onRequestFilePicker(types: Array<String>, multiple: Boolean) = browser.dialogs.pageFiles(this, types, multiple)
    override fun onRequestColorPicker(color: Int) = browser.dialogs.pageColor(this, color)

    override fun onRequestDatePicker(type: String, value: String, minimum: String, maximum: String) =
        browser.dialogs.pageDate(this, type, value)

    override fun onRequestPermission(answerId: Long, permission: Int, origin: String, systemDenied: Boolean) =
        browser.permissions.ask(this, answerId, permission, origin, systemDenied)

    override fun onCancelPermissionPrompt() = browser.permissions.cancel(this)

    override fun onRequestPasskeyChoice(answerId: Long, kind: Int, rpId: String, options: Array<String>) {
        view?.impl?.answerPasskeyChoice(answerId, -1)
    }

    override fun onDismissPasskeyPrompt() {}
    override fun onFindInPageResult(currentIndex: Int, totalMatches: Int) {}
    override fun onFullscreenWindow(enter: Boolean) = browser.fullscreen(this, enter)
    override fun onFullScreenshot(requestId: Long, path: String?) {}
    override fun onSearchText(text: String) = browser.searchInNewTab(text)
    override fun onPageContent(requestId: Long, url: String?, manifestUrl: String?, title: String?, html: String?) {}
    override fun onTranslationStateChange(state: TranslationState) {}

    override fun onWebContentCrashed() {
        if (crashed)
            return
        crashed = true
        isLoading = false
        val old = view ?: return
        view = null
        browser.detach(old)
        // Вызвано из колбэка самого WebView, поэтому освобождаем позже.
        main.post { old.dispose() }
        browser.tabCrashed(this)
    }

    /** Движок просит вернуть память вкладки, которую давно не открывали. */
    override fun onDiscardRequested() {
        main.post {
            val impl = view?.impl?.takeIf { it.isInitialized } ?: return@post
            if (browser.isActive(this)) {
                impl.declineDiscard()
                return@post
            }
            val state = impl.keepStateForDiscarding()
            if (state < 0)
                return@post
            release()
            discardedState = state
        }
    }

    private companion object {
        const val ERROR = "about:error"
        const val BLANK = "about:blank"
        val main = Handler(Looper.getMainLooper())
    }
}
