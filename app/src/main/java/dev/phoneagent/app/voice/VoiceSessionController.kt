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
import dev.phoneagent.app.tools.ScreenCaptureManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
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
    val assistantThinking: Boolean = false,
    val screenSharing: Boolean = false,
    val screenShareSource: String? = null,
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
    private val screenCaptureManager: ScreenCaptureManager,
    private val settingsProvider: () -> AgentSettings,
    private val apiKeyProvider: () -> String?,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var eventJob: Job? = null
    private var screenShareJob: Job? = null
    private var lastFrameHash: Int? = null

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    // Reset transcript bubbles cleanly across turn boundaries instead of appending forever.
    private var assistantTurnEnded = true
    private var userTurnEnded = true
    private var interactionInProgress = false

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

        assistantTurnEnded = true
        userTurnEnded = true
        interactionInProgress = false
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
            thinkingLevel = settings.liveThinkingLevel,
        )
    }

    fun stopSession() {
        stopScreenSharing()
        screenCaptureManager.releaseMediaProjection()
        eventJob?.cancel()
        eventJob = null
        audioEngine.stop()
        liveClient.disconnect()
        assistantTurnEnded = true
        userTurnEnded = true
        interactionInProgress = false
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
            userTurnEnded = true
            assistantTurnEnded = true
            _state.update {
                it.copy(
                    liveUserTranscript = text,
                    liveAssistantTranscript = "",
                )
            }
            liveClient.sendText(text)
        }
    }

    fun sendCameraSnap(jpegBytes: ByteArray) {
        if (_state.value.connectionState == VoiceConnectionState.LIVE && jpegBytes.isNotEmpty()) {
            liveClient.sendVideoFrame(jpegBytes)
            _state.update {
                it.copy(lastToolNote = "Camera photo sent to Gemini Live")
            }
        }
    }

    fun hasZeroPromptScreenCapture(): Boolean = screenCaptureManager.hasZeroPromptCapture()

    fun createMediaProjectionIntent(): Intent = screenCaptureManager.createScreenCaptureIntent()

    fun startScreenSharingDirect() {
        if (_state.value.connectionState != VoiceConnectionState.LIVE) return
        if (_state.value.screenSharing) return
        beginScreenFrameLoop()
    }

    fun stopScreenSharing() {
        screenShareJob?.cancel()
        screenShareJob = null
        lastFrameHash = null
        _state.update { it.copy(screenSharing = false, screenShareSource = null) }
        if (_state.value.connectionState == VoiceConnectionState.LIVE) {
            val svcIntent = Intent(context, VoiceAgentService::class.java).apply {
                action = VoiceAgentService.ACTION_REFRESH_NOTIFICATION
            }
            runCatching { context.startService(svcIntent) }
        }
    }

    fun attachMediaProjectionAndShare(resultCode: Int, data: Intent) {
        val svcIntent = Intent(context, VoiceAgentService::class.java).apply {
            action = VoiceAgentService.ACTION_ATTACH_PROJECTION
            putExtra(VoiceAgentService.EXTRA_RESULT_CODE, resultCode)
            putExtra(VoiceAgentService.EXTRA_PROJECTION_DATA, data)
        }
        ContextCompat.startForegroundService(context, svcIntent)
    }

    fun onMediaProjectionAttached(success: Boolean) {
        if (success && _state.value.connectionState == VoiceConnectionState.LIVE) {
            beginScreenFrameLoop()
        } else if (!success) {
            _state.update { it.copy(errorMessage = "Screen share permission was declined or unavailable.") }
        }
    }

    private fun beginScreenFrameLoop() {
        screenShareJob?.cancel()
        lastFrameHash = null
        _state.update { it.copy(screenSharing = true, errorMessage = null) }
        val svcIntent = Intent(context, VoiceAgentService::class.java).apply {
            action = VoiceAgentService.ACTION_REFRESH_NOTIFICATION
        }
        runCatching { context.startService(svcIntent) }

        screenShareJob = scope.launch(Dispatchers.IO) {
            while (isActive && _state.value.connectionState == VoiceConnectionState.LIVE) {
                val cap = screenCaptureManager.captureOnce(maxDim = 960, quality = 65)
                val bytes = cap.jpegBytes
                if (cap.ok && bytes != null && bytes.isNotEmpty()) {
                    val hash = bytes.contentHashCode()
                    if (hash != lastFrameHash) {
                        lastFrameHash = hash
                        liveClient.sendVideoFrame(bytes)
                    }
                    _state.update { it.copy(screenShareSource = cap.source) }
                }
                delay(2_000L)
            }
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

            is LiveVoiceEvent.InteractionStatusChanged -> {
                val active = event.status.equals("IN_PROGRESS", ignoreCase = true)
                interactionInProgress = active
                _state.update {
                    it.copy(
                        assistantThinking = active,
                        assistantSpeaking = if (!active) false else it.assistantSpeaking,
                    )
                }
                if (!active) {
                    assistantTurnEnded = true
                    userTurnEnded = true
                }
            }

            is LiveVoiceEvent.AudioOutputChunk -> {
                val shouldClear = assistantTurnEnded
                if (shouldClear) {
                    assistantTurnEnded = false
                }
                userTurnEnded = true
                _state.update { st ->
                    st.copy(
                        assistantSpeaking = true,
                        liveAssistantTranscript = if (shouldClear) "" else st.liveAssistantTranscript,
                    )
                }
                audioEngine.enqueuePlayback(event.pcm24kMono)
            }

            is LiveVoiceEvent.InputTranscript -> {
                assistantTurnEnded = true
                _state.update { st ->
                    val nextUser = if (event.isInterim || userTurnEnded) {
                        event.text
                    } else {
                        st.liveUserTranscript + event.text
                    }
                    if (!event.isInterim) {
                        userTurnEnded = false
                    }
                    st.copy(liveUserTranscript = nextUser)
                }
            }

            is LiveVoiceEvent.OutputTranscript -> {
                val shouldReplace = assistantTurnEnded
                assistantTurnEnded = false
                userTurnEnded = true
                _state.update { st ->
                    val next = if (shouldReplace) event.text else st.liveAssistantTranscript + event.text
                    st.copy(liveAssistantTranscript = next)
                }
            }

            is LiveVoiceEvent.ToolActivity -> {
                _state.update {
                    it.copy(lastToolNote = "${event.name}: ${event.summary}")
                }
            }

            is LiveVoiceEvent.Interrupted -> {
                audioEngine.flushOutput()
                assistantTurnEnded = true
                interactionInProgress = false
                _state.update {
                    it.copy(
                        assistantSpeaking = false,
                        assistantThinking = false,
                    )
                }
            }

            is LiveVoiceEvent.TurnComplete -> {
                assistantTurnEnded = true
                userTurnEnded = true
                _state.update {
                    it.copy(
                        assistantSpeaking = false,
                        assistantThinking = interactionInProgress,
                    )
                }
            }

            is LiveVoiceEvent.Error -> {
                stopScreenSharing()
                screenCaptureManager.releaseMediaProjection()
                audioEngine.stop()
                assistantTurnEnded = true
                userTurnEnded = true
                interactionInProgress = false
                _state.update {
                    it.copy(
                        connectionState = VoiceConnectionState.ERROR,
                        assistantSpeaking = false,
                        assistantThinking = false,
                        errorMessage = event.message,
                    )
                }
                context.stopService(Intent(context, VoiceAgentService::class.java))
            }

            is LiveVoiceEvent.Disconnected -> {
                stopScreenSharing()
                screenCaptureManager.releaseMediaProjection()
                audioEngine.stop()
                assistantTurnEnded = true
                userTurnEnded = true
                interactionInProgress = false
                _state.update { st ->
                    if (st.connectionState == VoiceConnectionState.ERROR) st
                    else st.copy(
                        connectionState = VoiceConnectionState.IDLE,
                        assistantSpeaking = false,
                        assistantThinking = false,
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
        Use your declared tools whenever asked to check device info, weather, web search, webpages, notes/shopping lists, timed reminders, routines, maps navigation, playing music/media, messaging apps, camera, alarms/timers, volume/ringer/media/brightness/DND/battery-saver/flashlight, opening apps, notifications/calendar/contacts, clipboard, screenshots, screen inspection/tapping, or shell commands via Shizuku/root.
        If the user asks what is on their screen or asks you to read/look at the screen, call `see_screen` (which captures a fresh visual screenshot frame and sends it directly into this Live session, plus UI hierarchy context if available).
        If the user invokes a routine (e.g. "Commute Mode", "Morning Briefing"), call `manage_routines(action="run", name=...)` and carry out the steps.
        Current security mode: ${settings.securityMode.name}.
        For run_shell in AUTO_AGENT mode, set agentMarkedRisky=true and explain agentRiskReason if a command could delete data, alter critical settings, or disrupt connectivity.
        Never read back sensitive credentials or tokens aloud.

        $deviceSummary
    """.trimIndent()
}
