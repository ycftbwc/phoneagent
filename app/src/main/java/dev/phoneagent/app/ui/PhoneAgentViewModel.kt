package dev.phoneagent.app.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.phoneagent.app.PhoneAgentApplication
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AuditEntry
import dev.phoneagent.app.data.PrivilegePreference
import dev.phoneagent.app.data.SecurityMode
import dev.phoneagent.app.data.VoiceInputMode
import dev.phoneagent.app.data.VoiceOutputRoute
import dev.phoneagent.app.gemini.ChatMessage
import dev.phoneagent.app.gemini.ChatRole
import dev.phoneagent.app.gemini.ImageAttachment
import dev.phoneagent.app.gemini.ToolTraceItem
import dev.phoneagent.app.privilege.PrivilegeBackend
import dev.phoneagent.app.privilege.PrivilegeSnapshot
import dev.phoneagent.app.security.ConfirmationDecision
import dev.phoneagent.app.security.ConfirmationRequest
import dev.phoneagent.app.security.SecretRedactor
import dev.phoneagent.app.service.PhoneAgentNotificationListener
import dev.phoneagent.app.tools.PermissionPromptRequest
import dev.phoneagent.app.tools.PermissionStatusSummary
import dev.phoneagent.app.voice.VoiceUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UiChatItem(
    val id: Long,
    val role: ChatRole,
    val text: String,
    val toolTraces: List<ToolTraceItem> = emptyList(),
    val modelUsed: String? = null,
    val isError: Boolean = false,
)

data class AssistantUiState(
    val messages: List<UiChatItem> = emptyList(),
    val isBusy: Boolean = false,
    val activeToolName: String? = null,
    val keyTestResult: String? = null,
    val isTestingKey: Boolean = false,
)

class PhoneAgentViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as PhoneAgentApplication).container

    val settings: StateFlow<AgentSettings> = container.currentSettings
    val apiKeyPresent: StateFlow<Boolean> = container.settingsRepository.apiKeyPresent
    val privilegeStatus: StateFlow<PrivilegeSnapshot> = container.commandExecutor.status
    val pendingConfirmations: StateFlow<List<ConfirmationRequest>> =
        container.confirmationGate.pendingRequests
    val pendingPermissions: StateFlow<List<PermissionPromptRequest>> =
        container.permissionBroker.pendingPrompts
    val auditEntries: StateFlow<List<AuditEntry>> = container.auditLogStore.entries
    val voiceState: StateFlow<VoiceUiState> = container.voiceController.state

    private val _uiState = MutableStateFlow(AssistantUiState())
    val uiState: StateFlow<AssistantUiState> = _uiState.asStateFlow()

    private val _permissionSummary = MutableStateFlow(container.permissionBroker.inspectStatusSummary())
    val permissionSummary: StateFlow<PermissionStatusSummary> = _permissionSummary.asStateFlow()

    private val _permissionStatusNote = MutableStateFlow<String?>(null)
    val permissionStatusNote: StateFlow<String?> = _permissionStatusNote.asStateFlow()

    private var nextMsgId = 1L

    init {
        refreshPrivileges(probeRoot = false)
        refreshPermissionSummary()
    }

    fun refreshPermissionSummary() {
        _permissionSummary.value = container.permissionBroker.inspectStatusSummary()
    }

    fun missingRuntimePermissions(): List<String> =
        container.permissionBroker.missingRuntimePermissions()

    suspend fun grantAllViaPrivilegeIfPossible(): Boolean {
        val pref = settings.value.privilegePreference
        val backend = container.commandExecutor.resolveBackend(pref)
        if (backend != PrivilegeBackend.SHIZUKU && backend != PrivilegeBackend.ROOT) {
            refreshPermissionSummary()
            return false
        }

        val pkg = getApplication<Application>().packageName
        val listenerComp = "$pkg/${PhoneAgentNotificationListener::class.java.name}"
        val commands = buildList {
            for (perm in container.permissionBroker.missingRuntimePermissions()) {
                add("pm grant $pkg $perm")
            }
            add("appops set $pkg SYSTEM_ALERT_WINDOW allow")
            add("appops set $pkg WRITE_SETTINGS allow")
            add("cmd notification allow_dnd $pkg || true")
            add("cmd notification allow_listener $listenerComp || true")
        }
        val script = commands.joinToString("; ")
        val (used, res) = container.commandExecutor.exec(script, pref, timeoutMs = 20_000L)
        refreshPermissionSummary()
        val summary = _permissionSummary.value
        _permissionStatusNote.value = if (res.exitCode == 0) {
            "Applied permissions via ${used.name} (${summary.totalGranted}/${summary.totalCount} active)."
        } else {
            "Privileged grant finished (${summary.totalGranted}/${summary.totalCount} active)."
        }
        return true
    }

    fun setPermissionStatusNote(note: String?) {
        _permissionStatusNote.value = note
    }

    fun refreshPrivileges(probeRoot: Boolean = true) {
        viewModelScope.launch {
            container.commandExecutor.refresh(settings.value.privilegePreference, probeRoot = probeRoot)
        }
    }

    fun requestShizukuPermission() {
        container.shizukuController.requestPermission()
    }

    fun saveAndTestApiKey(rawKey: String, completeOnboarding: Boolean = false) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(keyTestResult = "Please enter a Gemini API key.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingKey = true, keyTestResult = null) }
            val result = container.keyValidator.validateKey(trimmed)
            result.fold(
                onSuccess = { msg ->
                    container.settingsRepository.setApiKey(trimmed)
                    if (completeOnboarding) {
                        container.settingsRepository.update { it.copy(onboarded = true) }
                    }
                    _uiState.update {
                        it.copy(isTestingKey = false, keyTestResult = "Connected: $msg")
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isTestingKey = false,
                            keyTestResult = "Validation failed: ${SecretRedactor.redact(err.message ?: "Error")}"
                        )
                    }
                }
            )
        }
    }

    fun saveApiKeyOffline(rawKey: String, completeOnboarding: Boolean = true) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) return
        container.settingsRepository.setApiKey(trimmed)
        if (completeOnboarding) {
            viewModelScope.launch {
                container.settingsRepository.update { it.copy(onboarded = true) }
            }
        }
    }

    fun skipOnboardingIfConfigured() {
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(onboarded = true) }
        }
    }

    fun clearApiKey() {
        container.settingsRepository.clearApiKey()
        _uiState.update { it.copy(keyTestResult = "API key cleared.") }
    }

    fun sendMessage(text: String, imageBytes: ByteArray? = null) {
        val trimmed = text.trim().ifBlank { if (imageBytes != null) "What is in this image?" else "" }
        if (trimmed.isEmpty() || _uiState.value.isBusy) return
        val apiKey = container.settingsRepository.getApiKey().orEmpty()
        if (apiKey.isBlank()) {
            _uiState.update {
                it.copy(
                    messages = it.messages + UiChatItem(
                        id = nextMsgId++,
                        role = ChatRole.ASSISTANT,
                        text = "Gemini API key is missing. Open Settings to configure it.",
                        isError = true,
                    )
                )
            }
            return
        }

        val attachment = imageBytes?.let { ImageAttachment(it, "image/jpeg") }
        val userLabel = if (attachment != null) "[Photo attached]\n$trimmed" else trimmed
        val userItem = UiChatItem(id = nextMsgId++, role = ChatRole.USER, text = userLabel)
        val historySnapshot = _uiState.value.messages
            .filter { !it.isError }
            .takeLast(20)
            .map { ChatMessage(role = it.role, text = it.text) }

        _uiState.update {
            it.copy(
                messages = it.messages + userItem,
                isBusy = true,
                activeToolName = null,
            )
        }

        viewModelScope.launch {
            val activeSettings = settings.value
            val deviceSummary = container.contextCollector
                .collect(container.commandExecutor.status.value)
                .toPromptSummary()
            val systemInstruction = buildTextSystemInstruction(deviceSummary, activeSettings)

            try {
                val result = container.textAgent.runTurn(
                    apiKey = apiKey,
                    model = activeSettings.textModel,
                    userMessage = trimmed,
                    history = historySnapshot,
                    systemInstruction = systemInstruction,
                    thinkingLevel = activeSettings.textThinkingLevel,
                    imageAttachment = attachment,
                    toolDispatcher = container.toolRegistry,
                    onToolStart = { toolName ->
                        _uiState.update { it.copy(activeToolName = toolName) }
                    },
                    onToolFinish = {
                        _uiState.update { it.copy(activeToolName = null) }
                    },
                )
                val safeText = SecretRedactor.redact(result.text.ifBlank { "Done." })
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        activeToolName = null,
                        messages = it.messages + UiChatItem(
                            id = nextMsgId++,
                            role = ChatRole.ASSISTANT,
                            text = safeText,
                            toolTraces = result.toolTraces,
                            modelUsed = result.modelUsed,
                        ),
                    )
                }
            } catch (t: Throwable) {
                val safeErr = SecretRedactor.redact(t.message ?: t.javaClass.simpleName)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        activeToolName = null,
                        messages = it.messages + UiChatItem(
                            id = nextMsgId++,
                            role = ChatRole.ASSISTANT,
                            text = "Error: $safeErr",
                            isError = true,
                        ),
                    )
                }
            }
        }
    }

    fun clearChat() {
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun resolveConfirmation(requestId: String, decision: ConfirmationDecision) {
        container.confirmationGate.resolve(requestId, decision)
    }

    fun resolvePermissionPrompt(requestId: String, granted: Boolean) {
        container.permissionBroker.resolve(requestId, granted)
    }

    fun startVoice() {
        container.voiceController.startSession()
    }

    fun stopVoice() {
        container.voiceController.stopSession()
    }

    fun toggleVoiceMute() {
        container.voiceController.toggleMute()
    }

    fun setPushToTalkPressed(pressed: Boolean) {
        container.voiceController.setPushToTalkPressed(pressed)
    }

    fun sendVoiceText(text: String) {
        container.voiceController.sendQuickText(text)
    }

    fun hasZeroPromptScreenCapture(): Boolean =
        container.voiceController.hasZeroPromptScreenCapture()

    fun createMediaProjectionIntent(): Intent =
        container.voiceController.createMediaProjectionIntent()

    fun startScreenShareDirect() {
        container.voiceController.startScreenSharingDirect()
    }

    fun stopScreenShare() {
        container.voiceController.stopScreenSharing()
    }

    fun attachMediaProjectionAndShare(resultCode: Int, data: Intent) {
        container.voiceController.attachMediaProjectionAndShare(resultCode, data)
    }

    fun sendVoiceCameraFrame(jpegBytes: ByteArray) {
        container.voiceController.sendCameraSnap(jpegBytes)
    }

    fun updateSecurityMode(mode: SecurityMode) {
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(securityMode = mode) }
        }
    }

    fun updatePrivilegePreference(pref: PrivilegePreference) {
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(privilegePreference = pref) }
            container.commandExecutor.refresh(pref, probeRoot = true)
        }
    }

    fun updateModels(textModel: String, liveModel: String, voiceName: String) {
        viewModelScope.launch {
            container.settingsRepository.update {
                it.copy(
                    textModel = textModel.trim().ifBlank { AgentSettings.DEFAULT_TEXT_MODEL },
                    liveModel = liveModel.trim().ifBlank { AgentSettings.DEFAULT_LIVE_MODEL },
                    voiceName = voiceName.trim().ifBlank { "Kore" },
                )
            }
        }
    }

    fun updateThinkingLevels(textThinkingLevel: String, liveThinkingLevel: String) {
        viewModelScope.launch {
            container.settingsRepository.update {
                it.copy(
                    textThinkingLevel = textThinkingLevel.trim().ifBlank {
                        AgentSettings.DEFAULT_TEXT_THINKING_LEVEL
                    },
                    liveThinkingLevel = liveThinkingLevel.trim().ifBlank {
                        AgentSettings.DEFAULT_LIVE_THINKING_LEVEL
                    },
                )
            }
        }
    }

    fun updateVoiceOptions(
        inputMode: VoiceInputMode,
        outputRoute: VoiceOutputRoute,
        busNoiseGuard: Boolean,
    ) {
        viewModelScope.launch {
            container.settingsRepository.update {
                val updated = it.copy(
                    voiceInputMode = inputMode,
                    voiceOutputRoute = outputRoute,
                    busNoiseGuard = busNoiseGuard,
                )
                container.voiceController.syncAudioOptions(updated)
                updated
            }
        }
    }

    fun clearSessionApprovals() {
        container.confirmationGate.clearSessionApprovals()
    }

    fun clearAuditLog() {
        container.auditLogStore.clear()
    }

    private fun buildTextSystemInstruction(
        deviceSummary: String,
        settings: AgentSettings,
    ): String = """
        You are PhoneAgent, an integrated on-device Android assistant with Shizuku/root shell capabilities and native Android assistant tools.
        The user may be commuting (on a bus, metro, or walking), so keep answers concise, scannable, and action-oriented.
        Prefer dedicated native/assistant tools (volume_control, set_ringer_mode, media_control, play_media, set_brightness, set_dnd, set_flashlight, set_battery_saver, set_alarm, set_timer, manage_clock, list_apps, launch_app, open_url, navigate_to, search_contacts, query_calendar, add_calendar_event, manage_notes, manage_reminders, manage_routines, place_call, send_sms, send_app_message, read_notifications, web_search, read_webpage, get_weather, get_location, clipboard_control, open_camera, take_screenshot, see_screen, get_screen_ui, ui_interact, toggle_connectivity, get_device_status, device_power) before falling back to run_shell.
        When a user invokes a routine (e.g. "Good morning", "Commute Mode", "Quiet Transit"), call manage_routines(action="run", name=...) and immediately carry out the returned steps.
        When using run_shell:
        - Prefer read-only whitelisted commands for inspection (dumpsys, getprop, pm list, settings get, ip addr, df, free, ps, logcat -d).
        - Current security mode: ${settings.securityMode.name}.
        - In AUTO_AGENT mode, set agentMarkedRisky=true and provide agentRiskReason whenever a command mutates system settings, uninstalls/kills apps, modifies files, or disrupts connectivity.
        - Never print secrets, passwords, or API keys.

        $deviceSummary
    """.trimIndent()
}
