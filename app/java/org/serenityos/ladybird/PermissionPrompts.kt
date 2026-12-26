package org.serenityos.ladybird

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

/** Вопросы «разрешить сайту камеру?» и следующие за ними разрешения самого Android. */
class PermissionPrompts(private val browser: LadybirdActivity) {
    private val permissionPrompts = HashMap<Tab, AlertDialog>()
    private var androidRequest: ((Boolean) -> Unit)? = null
    private val waitingAndroidRequests = ArrayDeque<Pair<Array<String>, (Boolean) -> Unit>>()

    fun ask(tab: Tab, answerId: Long, permission: Int, origin: String, systemDenied: Boolean) {
        // Фоновая вкладка не должна выдавать свой вопрос за вопрос той, что на экране.
        if (!browser.isActive(tab)) {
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
        val builder = AlertDialog.Builder(browser).setTitle(site)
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
        browser.window.decorView.postDelayed({ buttons.forEach { it.isEnabled = true } }, 600)
    }

    fun cancelAll() {
        permissionPrompts.keys.toList().forEach { cancel(it) }
    }

    fun cancel(tab: Tab) {
        val dialog = permissionPrompts.remove(tab) ?: return
        dialog.setOnDismissListener(null)
        dialog.dismiss()
    }

    private fun openAppSettings() {
        runCatching {
            browser.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", browser.packageName, null)))
        }
    }

    fun withAndroidPermission(permissions: Array<String>, then: (Boolean) -> Unit) {
        if (permissions.isEmpty() || permissions.any { browser.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            then(true)
            return
        }
        if (androidRequest != null) {
            waitingAndroidRequests.addLast(permissions to then)
            return
        }
        androidRequest = then
        browser.requestPermissions(permissions, ASK_ANDROID)
    }

    fun onResult(requestCode: Int, grantResults: IntArray) {
        if (requestCode != ASK_ANDROID)
            return
        val then = androidRequest ?: return
        androidRequest = null
        then(grantResults.any { it == PackageManager.PERMISSION_GRANTED })
        waitingAndroidRequests.removeFirstOrNull()?.let { (next, callback) -> withAndroidPermission(next, callback) }
    }

    private companion object {
        const val ASK_ANDROID = 3
    }
}
