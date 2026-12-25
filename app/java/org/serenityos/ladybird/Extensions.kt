package org.serenityos.ladybird

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout

/** Кнопка расширения, как о ней в последний раз сообщил движок. */
class ExtensionButton(val id: String, val name: String, val badge: String, val icon: Bitmap?)

/** Всплывающее окно расширения: его страница в листе у нижнего края. Вид уже создал движок. */
class ExtensionPopup(
    private val activity: Activity,
    val viewId: Long,
    name: String,
    height: Int,
    private val onDismissed: (ExtensionPopup) -> Unit,
) {
    private val dialog = Dialog(activity, android.R.style.Theme_DeviceDefault_DayNight)
    private val webView = WebView(activity)
    private var dismissed = false

    init {
        val palette = Palette(activity.isNight)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            addView(activity.label(name, 16f, palette.text).apply {
                setPadding(activity.dp(16), activity.dp(14), activity.dp(16), activity.dp(8))
            })
            addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pageHeight(height)))
        }
        webView.client = PopupClient()
        webView.presize(activity.resources.displayMetrics.widthPixels, pageHeight(height))
        webView.initialize(false, viewId)
        webView.impl.setVisible(true)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(content)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setGravity(Gravity.BOTTOM)
        dialog.setOnDismissListener { finish() }
    }

    private fun pageHeight(height: Int): Int {
        val maximum = (activity.resources.displayMetrics.heightPixels * 0.75f).toInt()
        return activity.dp(height).coerceIn(activity.dp(120), maximum)
    }

    fun resize(height: Int) {
        val params = webView.layoutParams ?: return
        params.height = pageHeight(height)
        webView.layoutParams = params
    }

    fun show() {
        if (!dismissed)
            dialog.show()
    }

    fun dismiss() {
        if (dialog.isShowing)
            dialog.dismiss()
        else
            finish()
    }

    private fun finish() {
        if (dismissed)
            return
        dismissed = true
        webView.dispose()
        onDismissed(this)
    }

    /** The popup's page asks for little: it closes itself, and other requests of a tab go unanswered. */
    private inner class PopupClient : WebViewClient {
        override fun onLoadStart(url: String, isRedirect: Boolean) {}
        override fun onLoadFinish(url: String, isErrorPage: Boolean) {}
        override fun onUrlChange(url: String) {}
        override fun onTitleChange(title: String) {}
        override fun onFaviconChange(favicon: Bitmap) {}
        override fun onNavigationButtonsStateChanged(back: Boolean, forward: Boolean) {}
        override fun onThemeColorChange(color: Int) {}
        override fun onPullToRefresh(progress: Float) {}
        override fun onPullToRefreshEnd(refresh: Boolean) {}
        override fun onNewWebView(activate: Boolean, pageIndex: Long): String? = null
        override fun onCloseRequested() = dismiss()
        override fun onActivateRequested() {}
        override fun onContextMenu(kind: Int, url: String?, x: Int, y: Int, hasImage: Boolean) {}
        override fun onRequestAlert(message: String) {}
        override fun onRequestConfirm(message: String) {}
        override fun onRequestPrompt(message: String, default: String) {}
        override fun onRequestSelectDropdown(labels: Array<String>, ids: IntArray, enabled: BooleanArray, selectedIndex: Int) {}
        override fun onRequestFilePicker(types: Array<String>, multiple: Boolean) {}
        override fun onRequestColorPicker(color: Int) {}
        override fun onRequestDatePicker(type: String, value: String, minimum: String, maximum: String) {}
        override fun onRequestPermission(answerId: Long, permission: Int, origin: String, systemDenied: Boolean) {}
        override fun onCancelPermissionPrompt() {}
        override fun onRequestPasskeyChoice(answerId: Long, kind: Int, rpId: String, options: Array<String>) {}
        override fun onDismissPasskeyPrompt() {}
        override fun onWebContentCrashed() = dismiss()
        override fun onDiscardRequested() {}
        override fun onFindInPageResult(currentIndex: Int, totalMatches: Int) {}
        override fun onFullscreenWindow(enter: Boolean) {}
        override fun onFullScreenshot(requestId: Long, path: String?) {}
        override fun onSearchText(text: String) {}
        override fun onPageContent(requestId: Long, url: String?, manifestUrl: String?, title: String?, html: String?) {}
        override fun onTranslationStateChange(state: Tab.TranslationState) {}
    }
}
