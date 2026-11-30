package br.com.fieldcompanion.store

import android.content.Context

internal class OfflineDownloadPreferences(context: Context) {
    private val settings = context.getSharedPreferences("offline_download_preferences", Context.MODE_PRIVATE)

    var wifiOnly: Boolean
        get() = settings.getBoolean("wifi_only", false)
        set(value) {
            settings.edit().putBoolean("wifi_only", value).apply()
        }

    /** True once the notification permission was offered before a first download; never asked again. */
    var notificationsAsked: Boolean
        get() = settings.getBoolean("notifications_asked", false)
        set(value) {
            settings.edit().putBoolean("notifications_asked", value).apply()
        }
}
