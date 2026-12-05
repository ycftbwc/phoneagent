package dev.phoneagent.app.voice

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.gemini.GeminiLiveVoiceClient
import dev.phoneagent.app.gemini.LiveVoiceEvent
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.tools.AgentToolDispatcher
import dev.phoneagent.app.tools.DeviceContextCollector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class VoiceConnectionState {
    IDLE,
    CONNECTING,
    LIVE,
    ERROR,
}

data class VoiceUiState(
    val connectionState: VoiceConnectionState = VoiceConnectionState.IDLE,
    val muted: Boolean = false,
    val pushToTalkPressed: Boolean = false,
    val micLevel: Float = 0f,
    val assistantSpeaking: Boolean = false,
    val liveUserTranscript: String = "",
    val liveAssistantTranscript: String = "",
    val lastToolNote: String = "",
    val errorMessage: String? = null,
)

class VoiceSessionController(
    private val context: Context,
    private val liveClient: GeminiLiveVoiceClient,
    private val audioEngine: VoiceAudioEngine,
    private val toolDispatcher: AgentToolDispatcher,
    private val contextCollector: DeviceContextCollector,
    private val commandExecutor: CommandExecutor,
    private val settingsProvider: () -> AgentSettings,
    private val apiKeyProvider: () -> String?,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var eventJob: Job? = null

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    fun startSession() {
        val apiKey = apiKeyProvider()?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            _state.update {
                it.copy(
                    connectionState = VoiceConnectionState.ERROR,
                    errorMessage = "Set your Gemini API key in Setup/Settings first.",
                )
            }
            return
        }

        if (_state.value.connectionState == VoiceConnectionState.LIVE ||
            _state.value.connectionState == VoiceConnectionState.CONNECTING
        ) {
            return
        }

        val settings = settingsProvider()
        audioEngine.updateOptions(
            inputMode = settings.voiceInputMode,
            outputRoute = settings.voiceOutputRoute,
            busNoiseGuard = settings.busNoiseGuard,
        )
        audioEngine.setMuted(false)

        _state.value = VoiceUiState(connectionState = VoiceConnectionState.CONNECTING)

        val svcIntent = Intent(context, VoiceAgentService::class.java).apply {
            action = VoiceAgentService.ACTION_START
        }
        ContextCompat.startForegroundService(context, svcIntent)

        eventJob?.cancel()
        eventJob = scope.launch {
            liveClient.events.collect { event ->
                handleLiveEvent(event)
            }
        }

        val deviceSummary = contextCollector.collect(commandExecutor.status.value).toPromptSummary()
        val systemPrompt = buildVoiceSystemInstruction(deviceSummary, settings)

        liveClient.connect(
            apiKey = apiKey,
            model = settings.liveModel,
            voiceName = settings.voiceName,
            systemInstruction = systemPrompt,
            toolDispatcher = toolDispatcher,
            scope = scope,
        )
    }

    fun stopSession() {
        eventJob?.cancel()
        eventJob = null
        audioEngine.stop()
        liveClient.disconnect()
        _state.value = VoiceUiState(connectionState = VoiceConnectionState.IDLE)
        context.stopService(Intent(context, VoiceAgentService::class.java))
    }

    fun toggleMute() {
        val next = !_state.value.muted
        audioEngine.setMuted(next)
        _state.update { it.copy(muted = next) }
        if (_state.value.connectionState == VoiceConnectionState.LIVE) {
            val svcIntent = Intent(context, VoiceAgentService::class.java).apply {
                action = VoiceAgentService.ACTION_REFRESH_NOTIFICATION
            }
            runCatching { context.startService(svcIntent) }
        }
    }

    fun setPushToTalkPressed(pressed: Boolean) {
        audioEngine.setPushToTalkPressed(pressed)
        _state.update { it.copy(pushToTalkPressed = pressed) }
    }

    fun syncAudioOptions(settings: AgentSettings) {
        audioEngine.updateOptions(
            inputMode = settings.voiceInputMode,
            outputRoute = settings.voiceOutputRoute,
            busNoiseGuard = settings.busNoiseGuard,
        )
    }

    fun sendQuickText(text: String) {
        if (_state.value.connectionState == VoiceConnectionState.LIVE) {
            liveClient.sendText(text)
        }
    }

    private fun handleLiveEvent(event: LiveVoiceEvent) {
        when (event) {
            is LiveVoiceEvent.Connected -> {
                _state.update { it.copy(connectionState = VoiceConnectionState.CONNECTING) }
            }

            is LiveVoiceEvent.SetupComplete -> {
                _state.update {
                    it.copy(
                        connectionState = VoiceConnectionState.LIVE,
                        errorMessage = null,
                    )
                }
                audioEngine.start(
                    scope = scope,
                    onInputChunk = { pcm -> liveClient.sendAudioChunk(pcm) },
                    onMicLevel = { level -> _state.update { st -> st.copy(micLevel = level) } },
                )
            }

            is LiveVoiceEvent.AudioOutputChunk -> {
                _state.update { it.copy(assistantSpeaking = true) }
                audioEngine.enqueuePlayback(event.pcm24kMono)
            }

            is LiveVoiceEvent.InputTranscript -> {
                _state.update { st ->
                    val combined = if (event.isInterim) {
                        event.text
                    } else {
                        event.text
                    }
                    st.copy(liveUserTranscript = combined)
                }
            }

            is LiveVoiceEvent.OutputTranscript -> {
                _state.update { st ->
                    st.copy(liveAssistantTranscript = st.liveAssistantTranscript + event.text)
                }
            }

            is LiveVoiceEvent.ToolActivity -> {
                _state.update {
                    it.copy(
                        lastToolNote = "${event.name}: ${event.summary}",
                    )
                }
            }

            is LiveVoiceEvent.Interrupted -> {
                audioEngine.flushOutput()
                _state.update { it.copy(assistantSpeaking = false) }
            }

            is LiveVoiceEvent.TurnComplete -> {
                _state.update { it.copy(assistantSpeaking = false) }
            }

            is LiveVoiceEvent.Error -> {
                audioEngine.stop()
                _state.update {
                    it.copy(
                        connectionState = VoiceConnectionState.ERROR,
                        assistantSpeaking = false,
                        errorMessage = event.message,
                    )
                }
                context.stopService(Intent(context, VoiceAgentService::class.java))
            }

            is LiveVoiceEvent.Disconnected -> {
                audioEngine.stop()
                _state.update { st ->
                    if (st.connectionState == VoiceConnectionState.ERROR) st
                    else st.copy(
                        connectionState = VoiceConnectionState.IDLE,
                        assistantSpeaking = false,
                    )
                }
                context.stopService(Intent(context, VoiceAgentService::class.java))
            }
        }
    }

    private fun buildVoiceSystemInstruction(
        deviceSummary: String,
        settings: AgentSettings,
    ): String = """
        You are PhoneAgent Voice, a fast, concise, deeply integrated Android assistant running on the user's phone.
        The user may be commuting (on a bus, metro, or walking), so keep spoken replies crisp, natural, and direct.
        Use your declared tools whenever asked to check device info, control volume/media/brightness/DND/flashlight, set alarms/timers, open apps, check notifications/calendar/contacts, inspect or tap the screen, or run shell commands via Shizuku/root.
        Current security mode: ${settings.securityMode.name}.
        For run_shell in AUTO_AGENT mode, set agentMarkedRisky=true and explain agentRiskReason if a command could delete data, alter critical settings, or disrupt connectivity.
        Never read back sensitive credentials or tokens aloud.

        $deviceSummary
    """.trimIndent()
}
