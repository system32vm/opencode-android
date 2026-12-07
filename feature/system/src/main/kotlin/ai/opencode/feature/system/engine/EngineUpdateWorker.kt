package ai.opencode.feature.system.engine

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.shared
import ai.opencode.feature.system.R
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.engine.EngineUpdateMode
import ai.opencode.server.engine.LocalEngineClient
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Periodic checks for a newer engine bundle, in the mode the user picked. */
object EngineUpdate {
    private const val PERIODIC = "engine-update-check"

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<EngineUpdateWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

class EngineUpdateWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val mode = shared(ServerSharedKeys.engineUpdateMode).value
        if (mode == EngineUpdateMode.OFF) return Result.success()
        val client = dependency(LocalEngineClient)
        val update = try {
            client.latestUpdate()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            AppLog.app.error { "engine: update check failed (${error::class.java.simpleName})" }
            return Result.retry()
        } ?: return Result.success()
        AppLog.app.info { "engine: update available" }
        return when (mode) {
            EngineUpdateMode.AUTO -> client.updateNow { _, _ -> }
                .fold(onSuccess = { Result.success() }, onFailure = { Result.retry() })
            EngineUpdateMode.NOTIFY -> {
                notifyUpdate(update.bundle)
                Result.success()
            }
            EngineUpdateMode.OFF -> Result.success()
        }
    }

    private fun notifyUpdate(bundle: String) {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.system_engine_update_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
            PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setContentTitle(context.getString(R.string.system_engine_update_title))
            .setContentText(context.getString(R.string.system_engine_update_text, bundle))
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private companion object {
        const val CHANNEL = "engine-updates"
        const val NOTIFICATION_ID = 42
    }
}
