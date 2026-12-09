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
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Checks for a newer signed app release when the app is opened. Updates are only announced; the tap opens the release, installing stays the user's. */
object AppUpdate {
    private const val PERIODIC = "app-update-check"

    fun cancelPeriodic(context: Context) {
        runCatching { WorkManager.getInstance(context.applicationContext).cancelUniqueWork(PERIODIC) }
    }

    suspend fun check(context: Context) {
        val appContext = context.applicationContext
        val found = try {
            checkNow(appContext)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            AppLog.app.error { "app: update check failed (${error::class.java.simpleName})" }
            return
        } ?: return
        val release = AppRelease(found.first, appReleaseVersionCode(found.first) ?: return, found.second)
        if (notifyOnce(appContext, release)) AppLog.app.info { "app: update available (${release.versionCode})" }
    }

    /** The newest signed release as tag to download URL when it beats the installed build, else null. Throws on failure. */
    suspend fun checkNow(context: Context): Pair<String, String>? {
        val release = withContext(Dispatchers.IO) { fetchLatestRelease() } ?: return null
        val installed = installedVersionCode(context.applicationContext) ?: return null
        return if (release.versionCode > installed) release.tag to release.url else null
    }

    private fun installedVersionCode(context: Context): Long? = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
    }.getOrNull()

    private fun fetchLatestRelease(): AppRelease? {
        // The web redirect, not api.github.com: unauthenticated API calls run into per-IP rate limits.
        val request = Request.Builder()
            .url("https://github.com/system32vm/opencode-android/releases/latest")
            .header("User-Agent", UA)
            .build()
        return http.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "http ${response.code}" }
            appReleaseFromLatestUrl(response.request.url.toString())
        }
    }

    private fun notifyOnce(context: Context, release: AppRelease): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "${release.versionCode}\n${release.url}"
        if (prefs.getString(KEY, null) == key) return false
        if (!notifyUpdate(context, release)) return false
        prefs.edit().putString(KEY, key).apply()
        return true
    }

    private fun notifyUpdate(context: Context, release: AppRelease): Boolean {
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

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private const val UA = "opencode-android"
    private const val PREFS = "app-update-notifications"
    private const val KEY = "notified"
    private const val NOTIFICATION_ID = 43
}

internal data class AppRelease(val tag: String, val versionCode: Long, val url: String)

internal fun appReleaseVersionCode(tag: String): Long? = tag.substringAfterLast('-').toLongOrNull()

internal fun appReleaseFromLatestUrl(finalUrl: String): AppRelease? {
    val tag = finalUrl.substringAfter("/releases/tag/", "")
        .substringBefore('/')
        .substringBefore('?')
        .trim()
        .takeIf { it.isNotBlank() } ?: return null
    val versionCode = appReleaseVersionCode(tag) ?: return null
    val sha = tag.removePrefix("fork-").substringBeforeLast('-')
    val url = if (tag.startsWith("fork-") && sha.matches(Regex("[0-9a-f]{7,}"))) {
        "https://github.com/system32vm/opencode-android/releases/download/$tag/opencode-local-$sha.apk"
    } else {
        finalUrl.takeIf { it.isAppReleaseUrl() } ?: return null
    }
    return AppRelease(tag, versionCode, url)
}

private fun String.isAppReleaseUrl(): Boolean =
    startsWith("https://github.com/system32vm/opencode-android/releases/")
