package dev.phoneagent.app.voice

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.data.ChatHistoryStore
import dev.phoneagent.app.data.SavedChatMessage
import dev.phoneagent.app.gemini.ChatRole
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    val cameraStreaming: Boolean = false,
    val useFrontCamera: Boolean = false,
    val guidedVisionActive: Boolean = false,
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
    private val memoryStore: AssistantMemoryStore = AssistantMemoryStore(null),
    private val chatHistoryStore: ChatHistoryStore? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var eventJob: Job? = null
    private var screenShareJob: Job? = null
    private var lastFrameHash: Int? = null

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private val _closeAssistantEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val closeAssistantEvents: SharedFlow<String> = _closeAssistantEvents.asSharedFlow()

    private var pendingShutdownJob: Job? = null

    // Reset transcript bubbles cleanly across turn boundaries instead of appending forever.
    private var assistantTurnEnded = true
    private var userTurnEnded = true
    private var interactionInProgress = false
    private val recordedLiveMessages = mutableListOf<SavedChatMessage>()
    private var lastSavedUserChunk = ""
    private var lastSavedAssistantChunk = ""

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
            vadHangoverMs = settings.siriPauseTime.hangoverMs,
        )
        audioEngine.setMuted(false)

        assistantTurnEnded = true
        userTurnEnded = true
        interactionInProgress = false
        recordedLiveMessages.clear()
        lastSavedUserChunk = ""
        lastSavedAssistantChunk = ""
        _state.value = VoiceUiState(
            connectionState = VoiceConnectionState.CONNECTING,
            guidedVisionActive = settings.guidedVisionEnabled,
        )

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
            interruptLiveResponses = settings.interruptLiveResponses,
        )
    }

    fun stopSession() {
        pendingShutdownJob?.cancel()
        pendingShutdownJob = null
        flushPendingTranscriptToHistory()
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

    fun isLiveActive(): Boolean =
        _state.value.connectionState == VoiceConnectionState.LIVE ||
            _state.value.connectionState == VoiceConnectionState.CONNECTING

    fun toggleSession() {
        if (isLiveActive()) stopSession() else startSession()
    }

    fun requestSelfShutdown(mode: String = "all") {
        val norm = mode.trim().lowercase().ifBlank { "all" }
        pendingShutdownJob?.cancel()
        pendingShutdownJob = scope.launch {
            if (_state.value.connectionState == VoiceConnectionState.LIVE) {
                delay(1800L)
            }
            if (norm == "voice" || norm == "all") {
                stopSession()
            }
            _closeAssistantEvents.tryEmit(norm)
        }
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
            vadHangoverMs = settings.siriPauseTime.hangoverMs,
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

    fun sendCameraStreamFrame(jpegBytes: ByteArray) {
        if (_state.value.connectionState == VoiceConnectionState.LIVE &&
            _state.value.cameraStreaming &&
            jpegBytes.isNotEmpty()
        ) {
            liveClient.sendVideoFrame(jpegBytes)
        }
    }

    fun setCameraStreaming(active: Boolean, useFrontCamera: Boolean = _state.value.useFrontCamera) {
        _state.update {
            it.copy(
                cameraStreaming = active && it.connectionState == VoiceConnectionState.LIVE,
                useFrontCamera = useFrontCamera,
            )
        }
    }

    fun toggleGuidedVision() {
        val next = !_state.value.guidedVisionActive
        _state.update { it.copy(guidedVisionActive = next) }
        if (_state.value.connectionState == VoiceConnectionState.LIVE) {
            liveClient.sendText(
                if (next) {
                    "Guided Vision ON: actively describe what the camera/screen sees, read small labels clearly, identify colors, and give gentle framing directions."
                } else {
                    "Guided Vision OFF."
                }
            )
        }
    }

    fun interruptLiveOutput() {
        audioEngine.flushOutput()
        assistantTurnEnded = true
        _state.update { it.copy(assistantSpeaking = false, assistantThinking = false) }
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
                captureCompletedTurn()
                _state.update {
                    it.copy(
                        assistantSpeaking = false,
                        assistantThinking = interactionInProgress,
                    )
                }
            }

            is LiveVoiceEvent.Error -> {
                flushPendingTranscriptToHistory()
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
                flushPendingTranscriptToHistory()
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

    private fun captureCompletedTurn() {
        val st = _state.value
        val u = st.liveUserTranscript.trim()
        val a = st.liveAssistantTranscript.trim()
        if (u.isNotBlank() && u != lastSavedUserChunk) {
            recordedLiveMessages += SavedChatMessage(role = ChatRole.USER, text = u)
            lastSavedUserChunk = u
        }
        if (a.isNotBlank() && a != lastSavedAssistantChunk) {
            recordedLiveMessages += SavedChatMessage(role = ChatRole.ASSISTANT, text = a, modelUsed = settingsProvider().liveModel)
            lastSavedAssistantChunk = a
        }
    }

    private fun flushPendingTranscriptToHistory() {
        captureCompletedTurn()
        if (recordedLiveMessages.isNotEmpty()) {
            chatHistoryStore?.appendToSessionOrNew(
                newMessages = recordedLiveMessages.toList(),
                source = "voice",
                defaultTitle = "Voice Live Session",
            )
            recordedLiveMessages.clear()
        }
    }

    private fun buildVoiceSystemInstruction(
        deviceSummary: String,
        settings: AgentSettings,
    ): String = buildString {
        appendLine("You are PhoneAgent Voice, a fast, concise, deeply integrated Android assistant running on the user's phone.")
        appendLine("The user may be commuting (on a bus, metro, or walking), so keep spoken replies crisp, natural, and direct.")
        val activeGem = memoryStore.activeGem()
        if (activeGem.instructions.isNotBlank()) {
            appendLine("Active Persona (${activeGem.name}): ${activeGem.instructions}")
        }
        val memoryBlock = if (settings.useSavedMemory) memoryStore.savedMemoryPromptBlock() else ""
        if (memoryBlock.isNotBlank()) {
            appendLine(memoryBlock)
        }
        when (settings.speakSpeedLabel.lowercase()) {
            "slow" -> appendLine("Speaking Style: Speak slightly slower and clearly with brief pauses.")
            "fast" -> appendLine("Speaking Style: Speak briskly and concisely.")
        }
        if (!settings.translateLanguage.equals("off", ignoreCase = true) && settings.translateLanguage.isNotBlank()) {
            appendLine("Live Interpreter Mode: Actively translate what the user says into ${settings.translateLanguage} (and back naturally) unless asked to stop.")
        }
        if (settings.guidedVisionEnabled) {
            appendLine("Guided Vision Active: Whenever viewing camera or screen frames, give clear audio cues, read labels verbatim, describe objects/colors, and help frame the camera.")
        }
        val profile = memoryStore.getUserProfile()
        if (profile.displayName.isNotBlank() || profile.relationships.isNotEmpty()) {
            appendLine("My Card: name=${profile.displayName}, home=${profile.homeAddress}, work=${profile.workAddress}, relationships=${profile.relationships}")
        }
        appendLine("Use your declared tools whenever asked to check device info, weather, free live web search, deep research, places, news/crypto/stocks, YouTube info, dictionary, math/units/currency conversions, world clock, stopwatch, simultaneous named timers (manage_multi_timers), repeating weekday alarms (set_repeating_alarm), sleep timer, flashlight brightness levels, focus profiles (work/sleep/driving/gaming), call audio routing, screen recording, NATO spelling, emergency check-in drafts, Writing Tools & Smart Reply & Journal prompts (writing_tools), Safari AI summarize/tab-grouping/Notify-Me web monitor/userscripts (safari_ai_tools), My Card & relationships (manage_my_card), Excluded Apps privacy (manage_excluded_apps), unified Personal Context search (search_personal_context), Call Context confirmations (get_call_context), smart reminders/grocery aisles/NL events/conflicts/filenames (organize_reminders_calendar), Notification Intelligence/priority/OTP/order-tracking/Reduce-Interruptions (notification_intelligence), Parked Car locator (manage_parked_car), advanced avoid-tolls/multi-stop/ETA navigation (navigate_with_options), Accessibility Reader (accessibility_reader), Vocal Shortcuts (manage_vocal_shortcuts), offline Device Help (device_help), extended settings toggles (extended_system_control), or shell commands.")
        appendLine("Screen awareness & exact clicking rules:")
        appendLine("- You have multiple ways to read the phone screen: call `see_screen` for BOTH visual vision reading (or Live frame) AND the multi-window clickable UI nodes map + display resolution, OR call `get_screen_ui` for fast full multi-window Accessibility/uiautomator nodes (`centerX`, `centerY`, bounds, `clickable`, `editable`, `scrollable`).")
        appendLine("- For clicking/typing multi-step workflows ('click this then click that'), ALWAYS prefer semantic `ui_interact(action=\"click_text\", text=...)` or `click_id` or `input_text` with `target_hint`, OR pass exact `centerX`/`centerY` returned by `get_screen_ui`/`see_screen`/`postActionUiNodes` — NEVER guess coordinates visually from a screenshot unless passing `normalized=true` on a 0..1000 grid. Always read the returned `postActionUiNodes` before clicking the next button.")
        appendLine("- If the user asks to stop listening, close Voice mode, turn off or hide the assistant, or says goodbye to end the session, reply briefly and call `close_assistant(mode=\"voice\")` or `close_assistant(mode=\"all\")`.")
        appendLine("If the user invokes a routine (e.g. 'Commute Mode', 'Morning Briefing'), call `manage_routines(action=\"run\", name=...)` and carry out the steps.")
        appendLine("Current security mode: ${settings.securityMode.name}.")
        appendLine("For run_shell in AUTO_AGENT mode, set agentMarkedRisky=true and explain agentRiskReason if a command could delete data, alter critical settings, or disrupt connectivity.")
        appendLine("Never read back sensitive credentials or tokens aloud.")
        appendLine()
        append(deviceSummary)
    }
}
