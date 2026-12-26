package com.example.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.CodePilotApp
import com.example.MainActivity
import java.util.concurrent.atomic.AtomicLong

/**
 * BroadcastReceiver for the notification "Stop" button.
 * Using PendingIntent.getBroadcast() avoids Android 12+ BackgroundServiceStartNotAllowedException
 * and guarantees Stop works even when the app is backgrounded or the service is already stopping.
 */
class AgentNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != AgentBackgroundService.ACTION_CANCEL_AGENT) return
        val appContext = context.applicationContext
        runCatching {
            (appContext as? CodePilotApp)?.container?.agentRunController?.cancelActiveRun()
        }
        AgentBackgroundService.stop(appContext)
    }
}

/**
 * Play-Policy-compliant dataSync Foreground Service that keeps active AI coding agent runs
 * alive with uninterrupted network/CPU access when the user leaves CodePilot or switches apps.
 */
class AgentBackgroundService : Service() {

    private var isForegroundActive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeServiceInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeServiceInstance = this
        if (intent == null) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_STOP -> {
                promoteBrieflyIfNeeded()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_AGENT -> {
                sessionGeneration.incrementAndGet()
                runCatching {
                    (application as? CodePilotApp)?.container?.agentRunController?.cancelActiveRun()
                }
                promoteBrieflyIfNeeded()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val intentGen = intent.getLongExtra(EXTRA_GENERATION, -1L)
                val currentGen = sessionGeneration.get()
                val hasActiveRun = (application as? CodePilotApp)?.container?.agentRunController?.hasAnyActiveRun() ?: false
                // Guard against late-arriving startForegroundService intents after the user already pressed Stop
                if (!hasActiveRun || (intentGen != -1L && intentGen != currentGen)) {
                    promoteBrieflyIfNeeded()
                    stopForegroundCompat()
                    stopSelf()
                    return START_NOT_STICKY
                }
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "CodePilot is working"
                val detail = intent.getStringExtra(EXTRA_DETAIL) ?: "Running coding agent in background..."
                ensureChannel(this)
                val notif = buildRunningNotification(this, title, detail)
                val started = startForegroundSafe(notif)
                if (!started) {
                    stopForegroundCompat()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        sessionGeneration.incrementAndGet()
        runCatching {
            (application as? CodePilotApp)?.container?.agentRunController?.cancelActiveRun()
        }
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        stopForegroundCompat()
        if (activeServiceInstance === this) {
            activeServiceInstance = null
        }
        super.onDestroy()
    }

    internal fun forceStopForegroundAndSelf() {
        stopForegroundCompat()
        runCatching { stopSelf() }
    }

    private fun startForegroundSafe(notification: Notification): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID_RUNNING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID_RUNNING, notification)
            }
            isForegroundActive = true
            true
        }.getOrElse {
            isForegroundActive = false
            false
        }
    }

    private fun promoteBrieflyIfNeeded() {
        if (!isForegroundActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ensureChannel(this)
            startForegroundSafe(buildRunningNotification(this, "CodePilot", "Stopping background task..."))
        }
    }

    private fun stopForegroundCompat() {
        isForegroundActive = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID_RUNNING)
        }
    }

    companion object {
        private const val CHANNEL_ID = "codepilot_agent_bg"
        private const val CHANNEL_DONE_ID = "codepilot_agent_done"
        private const val NOTIF_ID_RUNNING = 4101
        private const val NOTIF_ID_DONE = 4102

        const val ACTION_START_OR_UPDATE = "com.example.action.AGENT_BG_UPDATE"
        const val ACTION_STOP = "com.example.action.AGENT_BG_STOP"
        const val ACTION_CANCEL_AGENT = "com.example.action.AGENT_BG_CANCEL"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_DETAIL = "extra_detail"
        private const val EXTRA_GENERATION = "extra_generation"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val sessionGeneration = AtomicLong(0L)

        @Volatile
        private var activeServiceInstance: AgentBackgroundService? = null

        private fun buildRunningNotification(context: Context, title: String, detail: String): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                101,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            // Use BroadcastReceiver PendingIntent so "Stop" works 100% reliably on Android 12–16
            val cancelIntent = Intent(context, AgentNotificationActionReceiver::class.java).apply {
                action = ACTION_CANCEL_AGENT
            }
            val cancelPending = PendingIntent.getBroadcast(
                context,
                102,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setContentIntent(openPending)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", cancelPending)
                .build()
        }

        fun startOrUpdate(context: Context, title: String, detail: String): Long {
            val gen = sessionGeneration.incrementAndGet()
            runCatching {
                val intent = Intent(context, AgentBackgroundService::class.java).apply {
                    action = ACTION_START_OR_UPDATE
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_DETAIL, detail)
                    putExtra(EXTRA_GENERATION, gen)
                }
                ContextCompat.startForegroundService(context, intent)
            }
            return gen
        }

        fun updateProgressNotification(context: Context, title: String, detail: String, expectedGen: Long? = null) {
            if (expectedGen != null && sessionGeneration.get() != expectedGen) return
            val hasActiveRun = (context.applicationContext as? CodePilotApp)
                ?.container?.agentRunController?.hasAnyActiveRun() ?: false
            if (!hasActiveRun) {
                stop(context)
                return
            }
            val liveService = activeServiceInstance ?: return
            if (!liveService.isForegroundActive) return
            runCatching {
                ensureChannel(context)
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val notif = buildRunningNotification(context, title, detail)
                val stillActive = (context.applicationContext as? CodePilotApp)
                    ?.container?.agentRunController?.hasAnyActiveRun() ?: false
                if (stillActive && (expectedGen == null || sessionGeneration.get() == expectedGen)) {
                    nm.notify(NOTIF_ID_RUNNING, notif)
                }
            }
        }

        fun stop(context: Context) {
            sessionGeneration.incrementAndGet()
            val appCtx = context.applicationContext
            val detachAction = Runnable {
                activeServiceInstance?.forceStopForegroundAndSelf()
                runCatching {
                    appCtx.stopService(Intent(appCtx, AgentBackgroundService::class.java))
                }
                runCatching {
                    val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.cancel(NOTIF_ID_RUNNING)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                detachAction.run()
            } else {
                mainHandler.post(detachAction)
            }
            runCatching {
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(NOTIF_ID_RUNNING)
            }
        }

        fun notifyTaskFinished(context: Context, projectName: String, summary: String) {
            runCatching {
                ensureChannel(context)
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val openIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val openPending = PendingIntent.getActivity(
                    context, 103, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notif = NotificationCompat.Builder(context, CHANNEL_DONE_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("$projectName · Task Done")
                    .setContentText(summary.take(140))
                    .setAutoCancel(true)
                    .setContentIntent(openPending)
                    .build()
                nm.notify(NOTIF_ID_DONE, notif)
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_ID,
                            "Background Coding Agent",
                            NotificationManager.IMPORTANCE_LOW
                        ).apply {
                            description = "Keeps CodePilot coding agents running while you use other apps."
                            setShowBadge(false)
                        }
                    )
                }
                if (nm.getNotificationChannel(CHANNEL_DONE_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_DONE_ID,
                            "Task Completion Alerts",
                            NotificationManager.IMPORTANCE_DEFAULT
                        ).apply {
                            description = "Alerts you when a background coding task finishes."
                        }
                    )
                }
            }
        }
    }
}
