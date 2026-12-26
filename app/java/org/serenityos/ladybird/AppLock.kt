package org.serenityos.ladybird

import android.app.Activity
import android.app.Dialog
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout

class AppLock(private val activity: Activity, private val enabled: () -> Boolean) {
    private var cover: Dialog? = null
    private var prompting: CancellationSignal? = null

    val isLocked: Boolean
        get() {
            if (leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > GRACE_MS)
                unlocked = false
            return enabled() && !unlocked
        }

    fun protectWindow(window: Window) {
        if (enabled())
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun onStart() {
        val locked = isLocked
        leftAt = 0
        protectWindow(activity.window)
        if (locked)
            show()
    }

    fun onStop() {
        if (unlocked)
            leftAt = SystemClock.elapsedRealtime()
        prompting?.cancel()
        prompting = null
    }

    fun onDestroy() {
        cover?.dismiss()
        cover = null
    }

    private fun show() {
        if (cover == null) {
            val palette = Palette(activity.isNight)
            val root = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(palette.background)
                addView(activity.label("Разблокировать", 17f, palette.text).apply {
                    background = activity.rounded(palette.field, 14)
                    setPadding(activity.dp(24), activity.dp(14), activity.dp(24), activity.dp(14))
                    isClickable = true
                    setOnClickListener { ask() }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            cover = Dialog(activity, android.R.style.Theme_DeviceDefault_DayNight).apply {
                window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                setContentView(root)
                setCancelable(false)
                setOnKeyListener { _, code, _ ->
                    if (code == android.view.KeyEvent.KEYCODE_BACK)
                        activity.moveTaskToBack(true)
                    code == android.view.KeyEvent.KEYCODE_BACK
                }
                show()
                window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            }
        }
        ask()
    }

    private fun ask() {
        if (prompting != null)
            return
        val signal = CancellationSignal()
        prompting = signal
        BiometricPrompt.Builder(activity)
            .setTitle("Браузер закрыт")
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
            .build()
            .authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    prompting = null
                    unlocked = true
                    cover?.dismiss()
                    cover = null
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    prompting = null
                }
            })
    }

    private companion object {
        const val GRACE_MS = 60_000L
        var unlocked = false
        var leftAt = 0L
    }
}
