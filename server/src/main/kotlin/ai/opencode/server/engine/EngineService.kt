package ai.opencode.server.engine

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.server.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process as AndroidProcess
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the embedded `opencode serve` alive in the foreground while the app's task lives.
 * Removing the task from Recents stops it; there is no boot autostart. The server registers
 * `service.json` under its home, which is how the client learns the address and password.
 */
class EngineService : Service() {
    companion object {
        private const val CHANNEL = "engine"
        private const val NOTIFICATION_ID = 41
        const val ACTION_STOP = "ai.opencode.server.engine.STOP"
    }

    private val io = Executors.newSingleThreadExecutor()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.server_engine_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServer()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(
            NOTIFICATION_ID,
            notification(getString(R.string.server_engine_notification_starting)),
        )
        if (process?.isAlive != true) startServer()
        return START_NOT_STICKY
    }

    /** Closing the app from Recents stops the engine with it; it never runs unattended in the background. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopServer()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun paths() = EnginePaths(filesDir, cacheDir)

    private fun client(): LocalEngineClient? =
        runCatching { dependency(LocalEngineClient) }.getOrNull()

    private fun startServer() {
        val paths = paths()
        if (!paths.installed) {
            client()?.reportFailed(-1)
            stopSelf()
            return
        }
        reapStaleServers(paths)
        stopping = false
        val started = try {
            EngineProcesses.start(EngineProcesses.serveSpec(paths))
        } catch (error: Exception) {
            AppLog.app.error { "engine: exec failed (${error::class.java.simpleName})" }
            client()?.reportFailed(-1)
            stopSelf()
            return
        }
        process = started
        val announced = AtomicBoolean(false)
        fun announceRunning() {
            if (announced.compareAndSet(false, true)) {
                notify(getString(R.string.server_engine_notification_running))
                client()?.reportRunning()
            }
        }
        io.execute {
            started.inputStream.bufferedReader().forEachLine { line ->
                // The engine prints its password on start-up in foreground mode; never surface it.
                if (line.contains("listening") || line.contains("password")) announceRunning()
            }
        }
        io.execute {
            val deadline = System.currentTimeMillis() + 90_000
            while (!stopping && System.currentTimeMillis() < deadline) {
                if (!started.isAlive) {
                    if (!stopping) {
                        val code = runCatching { started.exitValue() }.getOrDefault(-1)
                        notify(getString(R.string.server_engine_notification_failed, code))
                        client()?.reportFailed(code)
                    }
                    return@execute
                }
                if (paths.serviceJson.isFile) announceRunning()
                Thread.sleep(500)
            }
        }
    }

    // A serve orphaned by a killed app process keeps the port; reap it before binding again.
    private fun reapStaleServers(paths: EnginePaths) {
        val me = AndroidProcess.myPid()
        val binary = paths.engineBinary.absolutePath
        File("/proc").listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            if (pid == me) return@forEach
            val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@forEach
            val fields = stat.substringAfterLast(')').split(' ').filter { it.isNotEmpty() }
            val ppid = fields.getOrNull(1)?.toIntOrNull() ?: return@forEach
            if (ppid == me) return@forEach
            val cmdline = runCatching { File(dir, "cmdline").readText().replace('\u0000', ' ') }.getOrNull() ?: return@forEach
            if (cmdline.contains(binary) && cmdline.contains("serve")) {
                AppLog.app.info { "engine: reaped stale serve (pid $pid)" }
                AndroidProcess.killProcess(pid)
            }
        }
    }

    private fun stopServer() {
        stopping = true
        val running = process ?: run {
            client()?.reportStopped()
            return
        }
        running.destroy()
        io.execute {
            if (!running.waitFor(10, TimeUnit.SECONDS)) running.destroyForcibly()
            if (process === running) process = null
            client()?.reportStopped()
        }
    }

    private fun notify(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification(text))
    }

    private fun notification(text: String): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
            PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, EngineService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.server_engine_notification_title))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.server_engine_notification_stop),
                stop,
            )
            .build()
    }

    override fun onDestroy() {
        stopping = true
        process?.destroy()
        io.shutdownNow()
        super.onDestroy()
    }
}
