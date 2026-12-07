package dev.phoneagent.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.data.AuditLogStore
import dev.phoneagent.app.data.ChatHistoryStore
import dev.phoneagent.app.data.SettingsRepository
import dev.phoneagent.app.gemini.GeminiApiKeyValidator
import dev.phoneagent.app.gemini.GeminiLiveVoiceClient
import dev.phoneagent.app.gemini.GeminiTextAgent
import dev.phoneagent.app.gemini.ImageAttachment
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.privilege.RootController
import dev.phoneagent.app.security.ConfirmationGate
import dev.phoneagent.app.shizuku.ShizukuController
import dev.phoneagent.app.tools.DeviceContextCollector
import dev.phoneagent.app.tools.PermissionBroker
import dev.phoneagent.app.tools.ScreenCaptureManager
import dev.phoneagent.app.tools.ToolRegistry
import dev.phoneagent.app.tools.WebToolsHelper
import dev.phoneagent.app.voice.SpeechReadAloudManager
import dev.phoneagent.app.voice.VoiceAudioEngine
import dev.phoneagent.app.voice.VoiceSessionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class PhoneAgentContainer(context: Context) {
    private val appContext = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    val settingsRepository = SettingsRepository(appContext)
    val currentSettings: StateFlow<AgentSettings> = settingsRepository.settings.stateIn(
        scope = appScope,
        started = SharingStarted.Eagerly,
        initialValue = AgentSettings(),
    )

    val auditLogStore = AuditLogStore(appContext)
    val memoryStore = AssistantMemoryStore(appContext)
    val chatHistoryStore = ChatHistoryStore(appContext)
    val readAloudManager = SpeechReadAloudManager(appContext)
    val confirmationGate = ConfirmationGate(
        onPromptEnqueued = { request ->
            val inFg = (appContext as? PhoneAgentApplication)?.isAppInForeground ?: true
            if (!inFg) {
                postApprovalNotification(request.id, request.actionName, request.reason)
            }
        }
    )

    private fun postApprovalNotification(id: String, actionName: String, reason: String) {
        runCatching {
            val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel("phoneagent_prompts") == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        "phoneagent_prompts",
                        "PhoneAgent Action Prompts",
                        NotificationManager.IMPORTANCE_HIGH,
                    )
                )
            }
            val intent = Intent(appContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pi = PendingIntent.getActivity(
                appContext,
                id.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(appContext, "phoneagent_prompts")
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Approve action: $actionName")
                .setContentText(reason)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(id.hashCode(), notif)
        }
    }
    val permissionBroker = PermissionBroker(appContext)

    val shizukuController = ShizukuController(appContext).apply { initialize() }
    val rootController = RootController(appContext)
    val commandExecutor = CommandExecutor(appContext, shizukuController, rootController)
    val contextCollector = DeviceContextCollector(appContext)
    val screenCaptureManager = ScreenCaptureManager(
        context = appContext,
        commandExecutor = commandExecutor,
        settingsProvider = { currentSettings.value },
    )

    val keyValidator = GeminiApiKeyValidator(httpClient)
    val textAgent = GeminiTextAgent(httpClient)
    val liveVoiceClient = GeminiLiveVoiceClient(httpClient)
    val webToolsHelper = WebToolsHelper(client = httpClient)

    val toolRegistry = ToolRegistry(
        appContext = appContext,
        commandExecutor = commandExecutor,
        confirmationGate = confirmationGate,
        permissionBroker = permissionBroker,
        contextCollector = contextCollector,
        auditLogStore = auditLogStore,
        settingsProvider = { currentSettings.value },
        screenCaptureManager = screenCaptureManager,
        memoryStore = memoryStore,
        chatHistoryStore = chatHistoryStore,
        httpClient = httpClient,
        settingsRepository = settingsRepository,
        readAloudManager = readAloudManager,
        webToolsHelper = webToolsHelper,
        liveScreenFrameSink = { jpegBytes ->
            if (liveVoiceClient.isSetupComplete.value) {
                liveVoiceClient.sendVideoFrame(jpegBytes)
                true
            } else {
                false
            }
        },
        visionScreenAnalyzer = { jpegBytes, prompt ->
            val key = settingsRepository.getApiKey()?.trim().orEmpty()
            if (key.isEmpty()) null
            else {
                textAgent.runTurn(
                    apiKey = key,
                    model = currentSettings.value.textModel,
                    userMessage = prompt,
                    thinkingLevel = "low",
                    imageAttachment = ImageAttachment(jpegBytes, "image/jpeg"),
                    toolDispatcher = null,
                    maxSteps = 1,
                ).text
            }
        },
        textGenerator = { prompt ->
            val key = settingsRepository.getApiKey()?.trim().orEmpty()
            if (key.isEmpty()) null
            else {
                runCatching {
                    textAgent.runTurn(
                        apiKey = key,
                        model = currentSettings.value.textModel,
                        userMessage = prompt,
                        thinkingLevel = "low",
                        toolDispatcher = null,
                        maxSteps = 1,
                    ).text
                }.getOrNull()
            }
        },
        onUpdateExcludedApps = { next ->
            settingsRepository.update { it.copy(excludedApps = next) }
        },
        onToggleReduceInterruptions = { enabled ->
            settingsRepository.update { it.copy(reduceInterruptionsMode = enabled) }
        },
    )
    val voiceAudioEngine = VoiceAudioEngine(appContext)

    val voiceController = VoiceSessionController(
        context = appContext,
        liveClient = liveVoiceClient,
        audioEngine = voiceAudioEngine,
        toolDispatcher = toolRegistry,
        contextCollector = contextCollector,
        commandExecutor = commandExecutor,
        screenCaptureManager = screenCaptureManager,
        settingsProvider = { currentSettings.value },
        apiKeyProvider = { settingsRepository.getApiKey() },
        memoryStore = memoryStore,
        chatHistoryStore = chatHistoryStore,
    )

    init {
        toolRegistry.onCloseAssistant = { mode ->
            voiceController.requestSelfShutdown(mode)
        }
    }
}
