package ai.opencode.feature.system.appupdate

import ai.opencode.core.log.AppLog
import ai.opencode.feature.system.R
import ai.opencode.feature.system.notifications.SystemNotificationChannels
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Periodic checks for a newer signed app release. Updates are only announced; the tap opens the release, installing stays the user's. */
object AppUpdate {
    private const val PERIODIC = "app-update-check"

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

internal data class AppRelease(val tag: String, val versionCode: Long, val url: String)

internal fun appReleaseVersionCode(tag: String): Long? = tag.substringAfterLast('-').toLongOrNull()

internal fun parseAppRelease(json: String): AppRelease? {
    val obj = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
    val tag = obj["tag_name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return null
    val versionCode = appReleaseVersionCode(tag) ?: return null
    val page = obj["html_url"]?.jsonPrimitive?.content
    val assets = obj["assets"] as? JsonArray ?: JsonArray(emptyList())
    val asset = assets.firstNotNullOfOrNull { item ->
        val assetObj = item as? JsonObject ?: return@firstNotNullOfOrNull null
        val name = assetObj["name"]?.jsonPrimitive?.content ?: return@firstNotNullOfOrNull null
        if (!name.endsWith(".apk")) return@firstNotNullOfOrNull null
        assetObj["browser_download_url"]?.jsonPrimitive?.content
    }
    val url = (asset ?: page)?.takeIf { it.isAppReleaseUrl() } ?: return null
    return AppRelease(tag, versionCode, url)
}

private fun String.isAppReleaseUrl(): Boolean =
    startsWith("https://github.com/system32vm/opencode-android/releases/")

class AppUpdateWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val release = try {
            withContext(Dispatchers.IO) { fetchLatestRelease() }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            AppLog.app.error { "app: update check failed (${error::class.java.simpleName})" }
            return Result.retry()
        } ?: return Result.success()
        val installed = installedVersionCode() ?: return Result.success()
        if (release.versionCode <= installed) return Result.success()
        if (notifyOnce(release)) AppLog.app.info { "app: update available (${release.versionCode})" }
        return Result.success()
    }

    private fun installedVersionCode(): Long? = runCatching {
        applicationContext.packageManager.getPackageInfo(applicationContext.packageName, 0).longVersionCode
    }.getOrNull()

    private fun fetchLatestRelease(): AppRelease? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/system32vm/opencode-android/releases/latest")
            .header("User-Agent", UA)
            .header("Accept", "application/vnd.github+json")
            .build()
        return http.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "http ${response.code}" }
            val body = response.body?.string() ?: error("empty body")
            parseAppRelease(body)
        }
    }

    private fun notifyOnce(release: AppRelease): Boolean {
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "${release.versionCode}\n${release.url}"
        if (prefs.getString(KEY, null) == key) return false
        if (!notifyUpdate(release)) return false
        prefs.edit().putString(KEY, key).apply()
        return true
    }

    private fun notifyUpdate(release: AppRelease): Boolean {
        val context = applicationContext
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        SystemNotificationChannels.ensure(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (manager.getNotificationChannel(SystemNotificationChannels.APP_UPDATE)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val open = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            Intent(Intent.ACTION_VIEW, Uri.parse(release.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, SystemNotificationChannels.APP_UPDATE)
            .setContentTitle(context.getString(R.string.system_app_update_title))
            .setContentText(context.getString(R.string.system_app_update_text, release.tag))
            .setStyle(Notification.BigTextStyle().bigText(context.getString(R.string.system_app_update_text, release.tag)))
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

    private companion object {
        val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        const val UA = "opencode-android"
        const val PREFS = "app-update-notifications"
        const val KEY = "notified"
        const val NOTIFICATION_ID = 43
    }
}
