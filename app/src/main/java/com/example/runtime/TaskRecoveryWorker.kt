package com.example.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.CodePilotApp
import com.example.MainActivity
import com.example.data.local.CodePilotDatabase
import java.util.concurrent.TimeUnit

/**
 * WorkManager safety-net worker that detects when Android OS killed [AgentBackgroundService]
 * mid-run. Any session still marked RUNNING without an active in-process coroutine is safely
 * transitioned to INTERRUPTED so the user gets a 1-tap "Resume Interrupted Task" banner or
 * notification without duplicating already-committed tool writes.
 */
class TaskRecoveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val sessionId = inputData.getString(KEY_SESSION_ID).orEmpty()
        val projectId = inputData.getString(KEY_PROJECT_ID).orEmpty()
        val projectName = inputData.getString(KEY_PROJECT_NAME).orEmpty().ifBlank { "Project" }
        val promptPreview = inputData.getString(KEY_PROMPT_PREVIEW).orEmpty()

        val app = applicationContext as? CodePilotApp
        val isStillRunningInProcess = if (projectId.isNotBlank()) {
            app?.container?.agentRunController?.isProjectRunning(projectId) == true
        } else {
            app?.container?.agentRunController?.hasAnyActiveRun() == true
        }

        if (isStillRunningInProcess) {
            return Result.success()
        }

        val db = CodePilotDatabase.getInstance(applicationContext)
        val dao = db.agentSessionDao()

        if (sessionId.isNotBlank()) {
            val existing = dao.getSession(sessionId)
            if (existing != null && existing.recoveryState == RECOVERY_RUNNING) {
                val effectivePrompt = promptPreview.ifBlank { existing.recoveryPrompt.orEmpty() }
                dao.updateRecoveryState(
                    sessionId = sessionId,
                    state = RECOVERY_INTERRUPTED,
                    prompt = effectivePrompt.ifBlank { null },
                    error = "Agent paused when Android stopped the background process."
                )
                postRecoveryNotification(
                    context = applicationContext,
                    projectId = projectId,
                    projectName = projectName,
                    promptPreview = effectivePrompt
                )
            }
        } else {
            val staleSessions = dao.getSessionsByRecoveryState(RECOVERY_RUNNING)
            for (s in staleSessions) {
                dao.updateRecoveryState(
                    sessionId = s.id,
                    state = RECOVERY_INTERRUPTED,
                    prompt = s.recoveryPrompt,
                    error = "Agent paused when Android stopped the background process."
                )
            }
            staleSessions.firstOrNull()?.let { first ->
                postRecoveryNotification(
                    context = applicationContext,
                    projectId = first.projectId,
                    projectName = projectName,
                    promptPreview = first.recoveryPrompt.orEmpty()
                )
            }
        }

        return Result.success()
    }

    companion object {
        const val RECOVERY_IDLE = "IDLE"
        const val RECOVERY_RUNNING = "RUNNING"
        const val RECOVERY_INTERRUPTED = "INTERRUPTED"

        const val KEY_SESSION_ID = "session_id"
        const val KEY_PROJECT_ID = "project_id"
        const val KEY_PROJECT_NAME = "project_name"
        const val KEY_PROMPT_PREVIEW = "prompt_preview"

        private const val RECOVERY_CHANNEL_ID = "codepilot_agent_recovery"
        private const val RECOVERY_NOTIF_ID = 4201

        private fun uniqueWorkName(projectId: String): String = "codepilot_recovery_$projectId"

        fun scheduleRecoveryCheck(
            context: Context,
            projectId: String,
            projectName: String,
            sessionId: String,
            promptPreview: String,
            delaySeconds: Long = 15L
        ) {
            runCatching {
                val data = Data.Builder()
                    .putString(KEY_PROJECT_ID, projectId)
                    .putString(KEY_PROJECT_NAME, projectName)
                    .putString(KEY_SESSION_ID, sessionId)
                    .putString(KEY_PROMPT_PREVIEW, promptPreview.take(240))
                    .build()

                val request = OneTimeWorkRequestBuilder<TaskRecoveryWorker>()
                    .setInitialDelay(delaySeconds.coerceAtLeast(5L), TimeUnit.SECONDS)
                    .setInputData(data)
                    .build()

                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(
                        uniqueWorkName(projectId),
                        ExistingWorkPolicy.REPLACE,
                        request
                    )
            }
        }

        fun cancelRecoveryCheck(context: Context, projectId: String) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(uniqueWorkName(projectId))
            }
        }

        /**
         * Called on app cold start or session open to convert any orphaned RUNNING rows
         * from a prior killed process into INTERRUPTED so the user can resume with 1 tap.
         */
        suspend fun reconcileOrphanedSessions(
            db: CodePilotDatabase,
            activeProjectIds: Set<String>
        ): Int {
            val dao = db.agentSessionDao()
            val running = dao.getSessionsByRecoveryState(RECOVERY_RUNNING)
            var marked = 0
            for (session in running) {
                if (session.projectId !in activeProjectIds) {
                    dao.updateRecoveryState(
                        sessionId = session.id,
                        state = RECOVERY_INTERRUPTED,
                        prompt = session.recoveryPrompt,
                        error = "Previous run was interrupted. Tap Resume to continue safely."
                    )
                    marked++
                }
            }
            return marked
        }

        private fun postRecoveryNotification(
            context: Context,
            projectId: String,
            projectName: String,
            promptPreview: String
        ) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val existing = nm.getNotificationChannel(RECOVERY_CHANNEL_ID)
                    if (existing == null) {
                        val channel = NotificationChannel(
                            RECOVERY_CHANNEL_ID,
                            "Interrupted Task Recovery",
                            NotificationManager.IMPORTANCE_DEFAULT
                        ).apply {
                            description = "Alerts when an AI coding task is interrupted by Android."
                        }
                        nm.createNotificationChannel(channel)
                    }
                }
                val openIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(KEY_PROJECT_ID, projectId)
                }
                val pending = PendingIntent.getActivity(
                    context,
                    RECOVERY_NOTIF_ID,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val body = if (promptPreview.isNotBlank()) {
                    "Resume \"$projectName\": ${promptPreview.take(90)}"
                } else {
                    "Tap to resume interrupted task in $projectName."
                }
                val notification = NotificationCompat.Builder(context, RECOVERY_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("Task interrupted · $projectName")
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setAutoCancel(true)
                    .setContentIntent(pending)
                    .build()
                nm.notify(RECOVERY_NOTIF_ID, notification)
            }
        }
    }
}
