package com.zenvora.assistant

import android.app.Notification
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.Locale

data class Msg(
    val app: String,
    val title: String,
    val text: String,
    val action: Notification.Action? = null
)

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

    private val moneyWords = listOf(
        "bkash", "nagad", "rocket", "upay", "bank", "বিকাশ", "নগদ", "রকেট", "ব্যাংক"
    )

    override fun onCreate() {
        super.onCreate()
        Brain.init(applicationContext)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (sbn.packageName == packageName) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return

        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return

        val pkgLower = sbn.packageName.lowercase(Locale.ROOT)
        val titleLower = title.lowercase(Locale.ROOT)
        val isMoney = moneyWords.any { pkgLower.contains(it) || titleLower.contains(it) }
        val isMsg = n.category == Notification.CATEGORY_MESSAGE || sbn.packageName in messagingApps
        if (!isMsg && !isMoney) return

        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) {
            sbn.packageName
        }
        if (title.equals(label, ignoreCase = true)) return

        val action = if (isMoney) null else
            n.actions?.firstOrNull { a -> a.remoteInputs?.isNotEmpty() == true }

        NotifStore.add(Msg(label, title, text, action))
        Brain.announceMsg(sbn.packageName, label, title, isMoney)
    }

    companion object {
        fun isEnabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.contains(ctx.packageName)
        }
    }
}
