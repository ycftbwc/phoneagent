package dev.phoneagent.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.phoneagent.app.MainActivity
import dev.phoneagent.app.PhoneAgentApplication
import dev.phoneagent.app.data.AuditEntry
import dev.phoneagent.app.data.SavedChatMessage
import dev.phoneagent.app.data.ScheduledActionItem
import dev.phoneagent.app.gemini.ChatRole
import dev.phoneagent.app.security.SecretRedactor
import java.util.concurrent.TimeUnit

class ScheduledActionWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val actionId = inputData.getString(KEY_ACTION_ID) ?: return Result.failure()
        val app = applicationContext as? PhoneAgentApplication ?: return Result.failure()
        val container = app.container
        val action = container.memoryStore.listScheduledActions().firstOrNull { it.id == actionId }
            ?: return Result.success()
        if (!action.enabled && !inputData.getBoolean(KEY_FORCE_RUN, false)) {
            return Result.success()
        }

        val apiKey = container.settingsRepository.getApiKey()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            container.memoryStore.recordScheduledActionResult(actionId, "Skipped: Gemini API key not set")
            return Result.success()
        }

        val settings = container.currentSettings.value
        val deviceCtx = container.contextCollector.collect(container.commandExecutor.status.value).toPromptSummary()
        val memoryBlock = if (settings.useSavedMemory) container.memoryStore.savedMemoryPromptBlock() else ""
        val sysPrompt = buildString {
            appendLine("You are PhoneAgent running a scheduled user automation task silently in the background.")
            appendLine("Execute the user's prompt efficiently using free tools (never request interactive UI confirmations unless unavoidable) and return a concise digest.")
            if (memoryBlock.isNotBlank()) appendLine("\n$memoryBlock")
            appendLine("\n$deviceCtx")
        }

        return runCatching {
            val turn = container.textAgent.runTurn(
                apiKey = apiKey,
                model = settings.textModel,
                userMessage = action.prompt,
                systemInstruction = sysPrompt,
                thinkingLevel = settings.textThinkingLevel,
                toolDispatcher = container.toolRegistry,
            )
            val safeText = SecretRedactor.redact(turn.text).ifBlank { "Scheduled task completed." }
            container.memoryStore.recordScheduledActionResult(actionId, safeText)
            container.chatHistoryStore.appendToSessionOrNew(
                newMessages = listOf(
                    SavedChatMessage(role = ChatRole.USER, text = "[Scheduled: ${action.title}] ${action.prompt}"),
                    SavedChatMessage(
                        role = ChatRole.ASSISTANT,
                        text = safeText,
                        modelUsed = turn.modelUsed,
                        traces = turn.toolTraces.map { dev.phoneagent.app.data.SavedToolTrace.fromTraceItem(it) },
                    ),
                ),
                source = "scheduled",
                defaultTitle = action.title,
            )
            container.auditLogStore.record(
                AuditEntry(
                    actionName = "scheduled_action:${action.title}",
                    detail = action.prompt.take(120),
                    backend = "WorkManager",
                    riskLevel = dev.phoneagent.app.security.RiskLevel.SAFE.name,
                    outcome = dev.phoneagent.app.data.AuditOutcome.ALLOWED,
                    resultSummary = safeText.take(120),
                )
            )
            postResultNotification(action.id, action.title, safeText)
            Result.success()
        }.getOrElse { err ->
            val msg = SecretRedactor.redact(err.message ?: "Scheduled run failed")
            container.memoryStore.recordScheduledActionResult(actionId, "Error: $msg")
            Result.retry()
        }
    }

    private fun postResultNotification(id: String, title: String, body: String) {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "PhoneAgent Scheduled Actions",
                    NotificationManager.IMPORTANCE_HIGH,
                )
            )
        }
        val pi = PendingIntent.getActivity(
            applicationContext,
            id.hashCode(),
            Intent(applicationContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(id.hashCode(), notif)
    }

    companion object {
        const val KEY_ACTION_ID = "action_id"
        const val KEY_FORCE_RUN = "force_run"
        private const val CHANNEL_ID = "phoneagent_scheduled"
    }
}

object ScheduledActionScheduler {
    fun schedule(context: Context, action: ScheduledActionItem) {
        val wm = WorkManager.getInstance(context)
        val data = Data.Builder()
            .putString(ScheduledActionWorker.KEY_ACTION_ID, action.id)
            .build()

        when (action.cadence) {
            "once" -> {
                val req = OneTimeWorkRequestBuilder<ScheduledActionWorker>()
                    .setInitialDelay(1, TimeUnit.HOURS)
                    .setInputData(data)
                    .build()
                wm.enqueueUniqueWork(workName(action.id), ExistingWorkPolicy.REPLACE, req)
            }

            else -> {
                val intervalHours = when (action.cadence) {
                    "hourly" -> 1L
                    "weekly" -> 168L
                    else -> 24L
                }
                val req = PeriodicWorkRequestBuilder<ScheduledActionWorker>(intervalHours, TimeUnit.HOURS)
                    .setInputData(data)
                    .build()
                wm.enqueueUniquePeriodicWork(
                    workName(action.id),
                    ExistingPeriodicWorkPolicy.UPDATE,
                    req,
                )
            }
        }
    }

    fun runNow(context: Context, actionId: String) {
        val data = Data.Builder()
            .putString(ScheduledActionWorker.KEY_ACTION_ID, actionId)
            .putBoolean(ScheduledActionWorker.KEY_FORCE_RUN, true)
            .build()
        val req = OneTimeWorkRequestBuilder<ScheduledActionWorker>()
            .setInputData(data)
            .build()
        WorkManager.getInstance(context).enqueue(req)
    }

    fun cancel(context: Context, actionId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(actionId))
    }

    private fun workName(id: String) = "phoneagent_sched_$id"
}
