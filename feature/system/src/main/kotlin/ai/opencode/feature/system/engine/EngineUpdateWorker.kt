package ai.opencode.feature.system.engine

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.shared
import ai.opencode.feature.system.R
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.engine.EngineUpdateInfo
import ai.opencode.server.engine.EngineUpdateMode
import ai.opencode.server.engine.LocalEngineClient
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException

/** Checks for a newer engine bundle when the app is opened. Updates are only announced; installing is always the user's tap in Settings. */
object EngineUpdate {
    private const val PERIODIC = "engine-update-check"

    fun cancelPeriodic(context: Context) {
        runCatching { WorkManager.getInstance(context.applicationContext).cancelUniqueWork(PERIODIC) }
    }

    suspend fun check(context: Context) {
        val mode = shared(ServerSharedKeys.engineUpdateMode).value
        if (mode == EngineUpdateMode.OFF) return
        val update = try {
            dependency(LocalEngineClient).latestUpdate()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            AppLog.app.error { "engine: update check failed (${error::class.java.simpleName})" }
            return
        } ?: return
        if (notifyOnce(context.applicationContext, update)) AppLog.app.info { "engine: update available" }
    }

    private fun notifyOnce(context: Context, update: EngineUpdateInfo): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "${update.bundle}\n${update.sha256}"
        if (prefs.getString(KEY, null) == key) return false
        if (!notifyUpdate(context, update.bundle)) return false
        prefs.edit().putString(KEY, key).apply()
        return true
    }

    private fun notifyUpdate(context: Context, bundle: String): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.system_engine_update_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
            PendingIntent.getActivity(
                context, NOTIFICATION_ID, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setContentTitle(context.getString(R.string.system_engine_update_title))
            .setContentText(context.getString(R.string.system_engine_update_text, bundle))
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
        return runCatching {
            manager.notify(NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
    }

    private const val PREFS = "engine-update-notifications"
    private const val KEY = "notified"
    private const val CHANNEL = "engine-updates"
    private const val NOTIFICATION_ID = 42
}
