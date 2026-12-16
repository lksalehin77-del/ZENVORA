package com.zenvora.assistant

import android.app.Notification
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

data class Msg(val app: String, val title: String, val text: String)

object NotifStore {
    private val items = ArrayDeque<Msg>()

    @Synchronized
    fun add(m: Msg) {
        items.addFirst(m)
        while (items.size > 30) items.removeLast()
    }

    @Synchronized
    fun latest(n: Int): List<Msg> = items.take(n)

    @Synchronized
    fun clear() = items.clear()
}

class ZenvoraNotificationService : NotificationListenerService() {

    private val messagingApps = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "com.facebook.orca", "org.telegram.messenger",
        "com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging",
        "com.instagram.android", "com.imo.android.imoim", "com.viber.voip"
    )

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (sbn.packageName == packageName) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val isMsg = n.category == Notification.CATEGORY_MESSAGE || sbn.packageName in messagingApps
        if (!isMsg) return
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) {
            sbn.packageName
        }
        NotifStore.add(Msg(label, title, text))
    }

    companion object {
        fun isEnabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.contains(ctx.packageName)
        }
    }
}
