package org.serenityos.ladybird

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import java.util.UUID

/** Уведомления сайтов. Приходят, пока приложение живо; о показе и нажатии сообщают странице. */
class SiteNotifications(context: Context, private val onEvent: (id: Long, event: Int) -> Unit) {
    private val context = context.applicationContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val androidIds = mutableMapOf<Long, Int>()
    private var nextAndroidId = 1

    /** Отличает нажатия на свои уведомления от чужих интентов: активность открыта другим приложениям. */
    private val token = UUID.randomUUID().toString()

    fun show(id: Long, replaces: Long, title: String, body: String, attribution: String, silent: Boolean, renotify: Boolean, icon: Bitmap?) {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Сайты", NotificationManager.IMPORTANCE_DEFAULT))
        manager.createNotificationChannel(NotificationChannel(SILENT_CHANNEL, "Сайты без звука", NotificationManager.IMPORTANCE_LOW))
        if (!manager.areNotificationsEnabled()) {
            onEvent(id, FAILED)
            return
        }
        val replaced = if (replaces >= 0) androidIds.remove(replaces) else null
        val androidId = replaced ?: nextAndroidId++
        androidIds[id] = androidId
        val intent = Intent(context, LadybirdActivity::class.java)
            .setAction(ACTION_CLICK)
            .putExtra(EXTRA_ID, id)
            .putExtra(EXTRA_TOKEN, token)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val click = PendingIntent.getActivity(context, androidId, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(context, if (silent) SILENT_CHANNEL else CHANNEL)
            .setSmallIcon(R.drawable.ic_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setSubText(Store.siteOf(attribution) ?: attribution)
            .setAutoCancel(true)
            .setOnlyAlertOnce(replaced != null && !renotify)
            .setContentIntent(click)
        icon?.let { builder.setLargeIcon(it) }
        val shown = runCatching { manager.notify(androidId, builder.build()) }.isSuccess
        if (!shown)
            androidIds.remove(id)
        onEvent(id, if (shown) SHOWN else FAILED)
    }

    fun close(id: Long) {
        androidIds.remove(id)?.let { manager.cancel(it) }
    }

    /** true, если интент — нажатие на уведомление. */
    fun handleClick(intent: Intent): Boolean {
        if (intent.action != ACTION_CLICK)
            return false
        if (intent.getStringExtra(EXTRA_TOKEN) == token) {
            val id = intent.getLongExtra(EXTRA_ID, -1)
            if (androidIds.remove(id) != null)
                onEvent(id, CLICKED)
        }
        return true
    }

    private companion object {
        // Как в LadybirdActivity.cpp.
        const val SHOWN = 0
        const val FAILED = 1
        const val CLICKED = 2
        const val CHANNEL = "sites"
        const val SILENT_CHANNEL = "sites-silent"
        const val ACTION_CLICK = "org.serenityos.ladybird.NOTIFICATION_CLICK"
        const val EXTRA_ID = "id"
        const val EXTRA_TOKEN = "token"
    }
}
