package dev.phoneagent.app

import android.content.Context
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AuditLogStore
import dev.phoneagent.app.data.SettingsRepository
import dev.phoneagent.app.gemini.GeminiApiKeyValidator
import dev.phoneagent.app.gemini.GeminiLiveVoiceClient
import dev.phoneagent.app.gemini.GeminiTextAgent
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.privilege.RootController
import dev.phoneagent.app.security.ConfirmationGate
import dev.phoneagent.app.shizuku.ShizukuController
import dev.phoneagent.app.tools.DeviceContextCollector
import dev.phoneagent.app.tools.PermissionBroker
import dev.phoneagent.app.tools.ToolRegistry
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

    val auditLogStore = AuditLogStore()
    val confirmationGate = ConfirmationGate()
    val permissionBroker = PermissionBroker(appContext)

    val shizukuController = ShizukuController(appContext).apply { initialize() }
    val rootController = RootController()
    val commandExecutor = CommandExecutor(appContext, shizukuController, rootController)
    val contextCollector = DeviceContextCollector(appContext)

    val toolRegistry = ToolRegistry(
        context = appContext,
        commandExecutor = commandExecutor,
        confirmationGate = confirmationGate,
        permissionBroker = permissionBroker,
        contextCollector = contextCollector,
        auditLogStore = auditLogStore,
        settingsProvider = { currentSettings.value },
    )

    val keyValidator = GeminiApiKeyValidator(httpClient)
    val textAgent = GeminiTextAgent(httpClient)
    val liveVoiceClient = GeminiLiveVoiceClient(httpClient)
    val voiceAudioEngine = VoiceAudioEngine(appContext)

    val voiceController = VoiceSessionController(
        context = appContext,
        liveClient = liveVoiceClient,
        audioEngine = voiceAudioEngine,
        toolDispatcher = toolRegistry,
        contextCollector = contextCollector,
        commandExecutor = commandExecutor,
        settingsProvider = { currentSettings.value },
        apiKeyProvider = { settingsRepository.getApiKey() },
    )
}
