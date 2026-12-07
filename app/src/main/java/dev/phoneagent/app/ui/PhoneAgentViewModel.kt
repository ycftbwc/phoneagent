package dev.phoneagent.app.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.phoneagent.app.PhoneAgentApplication
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AssistantMemorySnapshot
import dev.phoneagent.app.data.AuditEntry
import dev.phoneagent.app.data.AutoAnnounceMode
import dev.phoneagent.app.data.CanvasDocItem
import dev.phoneagent.app.data.ChatSessionRecord
import dev.phoneagent.app.data.PrivilegePreference
import dev.phoneagent.app.data.SavedChatMessage
import dev.phoneagent.app.data.SavedToolTrace
import dev.phoneagent.app.data.SecurityMode
import dev.phoneagent.app.data.SiriPauseTime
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
import dev.phoneagent.app.service.ScheduledActionScheduler
import dev.phoneagent.app.tools.AppActivityEntry
import dev.phoneagent.app.tools.AppPackageSummary
import dev.phoneagent.app.tools.PermissionPromptRequest
import dev.phoneagent.app.tools.PermissionStatusSummary
import dev.phoneagent.app.tools.ToolCallInput
import dev.phoneagent.app.voice.VoiceUiState
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
    val pendingSharedText: String? = null,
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
    val memorySnapshot: StateFlow<AssistantMemorySnapshot> = container.memoryStore.state
    val chatSessions: StateFlow<List<ChatSessionRecord>> = container.chatHistoryStore.sessions
    val activeSessionId: StateFlow<String?> = container.chatHistoryStore.activeSessionId
    val speakingMessageId: StateFlow<String?> = container.readAloudManager.speakingMessageId

    private val _uiState = MutableStateFlow(AssistantUiState())
    val uiState: StateFlow<AssistantUiState> = _uiState.asStateFlow()

    private val _activeCanvasDoc = MutableStateFlow<CanvasDocItem?>(null)
    val activeCanvasDoc: StateFlow<CanvasDocItem?> = _activeCanvasDoc.asStateFlow()

    private val _permissionSummary = MutableStateFlow(container.permissionBroker.inspectStatusSummary())
    val permissionSummary: StateFlow<PermissionStatusSummary> = _permissionSummary.asStateFlow()

    private val _permissionStatusNote = MutableStateFlow<String?>(null)
    val permissionStatusNote: StateFlow<String?> = _permissionStatusNote.asStateFlow()

    private var nextMsgId = 1L

    init {
        refreshPrivileges(probeRoot = false)
        refreshPermissionSummary()
        loadActiveSessionMessages()
    }

    private fun loadActiveSessionMessages() {
        val active = container.chatHistoryStore.activeSession() ?: return
        val restored = active.messages.map { saved ->
            UiChatItem(
                id = nextMsgId++,
                role = saved.role,
                text = saved.text,
                toolTraces = saved.traces.map { it.toTraceItem() },
                modelUsed = saved.modelUsed,
            )
        }
        _uiState.update { it.copy(messages = restored) }
    }

    fun reloadActiveSessionFromStore() {
        loadActiveSessionMessages()
    }

    fun createNewChatSession() {
        container.chatHistoryStore.createNewSession()
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun selectChatSession(sessionId: String) {
        container.chatHistoryStore.selectSession(sessionId)
        loadActiveSessionMessages()
    }

    fun deleteChatSession(sessionId: String) {
        container.chatHistoryStore.deleteSession(sessionId)
        val active = container.chatHistoryStore.activeSession()
        if (active == null) {
            _uiState.update { it.copy(messages = emptyList()) }
        } else {
            loadActiveSessionMessages()
        }
    }

    private fun persistMessages(items: List<UiChatItem>) {
        val saved = items.filterNot { it.isError }.map { item ->
            SavedChatMessage(
                id = item.id.toString(),
                role = item.role,
                text = item.text,
                modelUsed = item.modelUsed,
                traces = item.toolTraces.map { SavedToolTrace.fromTraceItem(it) },
            )
        }
        container.chatHistoryStore.saveActiveMessages(saved, source = "chat")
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

    fun stageSharedPrompt(text: String) {
        _uiState.update { it.copy(pendingSharedText = text) }
    }

    fun consumeSharedPrompt() {
        _uiState.update { it.copy(pendingSharedText = null) }
    }

    fun sendMessage(text: String, attachments: List<ImageAttachment> = emptyList()) {
        val trimmed = text.trim().ifBlank {
            if (attachments.isNotEmpty()) "Analyze these attached file(s)/image(s) and help me." else ""
        }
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

        val matchedShortcut = if (attachments.isEmpty()) {
            container.memoryStore.matchVocalShortcut(trimmed)
        } else {
            null
        }
        val effectivePrompt = when (matchedShortcut?.actionType) {
            null -> trimmed
            "launch_app" -> "Execute Vocal Shortcut '${matchedShortcut.phrase}': open the app '${matchedShortcut.target}' using launch_app."
            "launch_activity" -> "Execute Vocal Shortcut '${matchedShortcut.phrase}': launch activity '${matchedShortcut.target}' using launch_app_activity."
            else -> "[Vocal Shortcut '${matchedShortcut.phrase}'] ${matchedShortcut.target}"
        }

        val attachmentHeader = if (attachments.isNotEmpty()) {
            val labels = attachments.joinToString(", ") { att ->
                att.fileName.ifBlank { att.mimeType }
            }
            "[Attached: $labels]\n"
        } else {
            ""
        }
        val userItem = UiChatItem(id = nextMsgId++, role = ChatRole.USER, text = "$attachmentHeader$trimmed")
        val historySnapshot = _uiState.value.messages
            .filter { !it.isError }
            .takeLast(20)
            .map { ChatMessage(role = it.role, text = it.text) }

        val updatedWithUser = _uiState.value.messages + userItem
        _uiState.update {
            it.copy(
                messages = updatedWithUser,
                isBusy = true,
                activeToolName = null,
            )
        }
        persistMessages(updatedWithUser)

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
                    userMessage = effectivePrompt,
                    history = historySnapshot,
                    systemInstruction = systemInstruction,
                    thinkingLevel = activeSettings.textThinkingLevel,
                    attachments = attachments,
                    toolDispatcher = container.toolRegistry,
                    onToolStart = { toolName ->
                        _uiState.update { it.copy(activeToolName = toolName) }
                    },
                    onToolFinish = {
                        _uiState.update { it.copy(activeToolName = null) }
                    },
                )
                val safeText = SecretRedactor.redact(result.text.ifBlank { "Done." })
                val nextMessages = _uiState.value.messages + UiChatItem(
                    id = nextMsgId++,
                    role = ChatRole.ASSISTANT,
                    text = safeText,
                    toolTraces = result.toolTraces,
                    modelUsed = result.modelUsed,
                )
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        activeToolName = null,
                        messages = nextMessages,
                    )
                }
                persistMessages(nextMessages)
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
        persistMessages(emptyList())
    }

    fun toggleSpeakMessage(messageId: String, text: String) {
        container.readAloudManager.speak(messageId, text, speechRate = settings.value.speakRateMultiplier)
    }

    fun stopSpeaking() {
        container.readAloudManager.stop()
    }

    // --- Canvas Workspace Actions ---

    fun openCanvasForText(title: String, content: String, format: String = "markdown") {
        val doc = container.memoryStore.saveCanvasDoc(title, format, content)
        _activeCanvasDoc.value = doc
    }

    fun openCanvasDoc(doc: CanvasDocItem) {
        _activeCanvasDoc.value = doc
    }

    fun saveCanvasEdits(docId: String, title: String, format: String, content: String) {
        val updated = container.memoryStore.saveCanvasDoc(title, format, content, id = docId)
        _activeCanvasDoc.value = updated
    }

    fun closeCanvas() {
        _activeCanvasDoc.value = null
    }

    fun deleteCanvasDoc(docId: String) {
        container.memoryStore.deleteCanvasDoc(docId)
        if (_activeCanvasDoc.value?.id == docId) {
            _activeCanvasDoc.value = null
        }
    }

    // --- Hub Memory / Gems / Routines / Scheduled Actions ---

    fun addNote(title: String, content: String, listName: String = "general") {
        container.memoryStore.addOrUpdateNote(title, content, listName)
    }

    fun deleteNote(id: String) {
        container.memoryStore.deleteNote(id)
    }

    fun completeReminder(id: String) {
        container.memoryStore.completeReminder(id)
    }

    fun deleteReminder(id: String) {
        container.memoryStore.deleteReminder(id)
    }

    fun addSavedMemory(fact: String, category: String = "preference") {
        container.memoryStore.addSavedMemory(fact, category)
    }

    fun deleteSavedMemory(id: String) {
        container.memoryStore.deleteSavedMemory(id)
    }

    fun selectGem(idOrName: String) {
        container.memoryStore.selectActiveGem(idOrName)
    }

    fun createGem(name: String, description: String, instructions: String) {
        container.memoryStore.saveCustomGem(name, description, instructions)
    }

    fun deleteGem(id: String) {
        container.memoryStore.deleteGem(id)
    }

    fun addScheduledAction(title: String, prompt: String, cadence: String) {
        container.memoryStore.saveScheduledAction(title, prompt, cadence)
    }

    fun toggleScheduledAction(id: String) {
        container.memoryStore.toggleScheduledAction(id)
    }

    fun runScheduledActionNow(id: String) {
        ScheduledActionScheduler.runNow(getApplication(), id)
    }

    fun deleteScheduledAction(id: String) {
        container.memoryStore.deleteScheduledAction(id)
    }

    fun deleteRoutine(id: String) {
        container.memoryStore.deleteRoutine(id)
    }

    fun addRoutine(name: String, instructions: String) {
        container.memoryStore.saveRoutine(name, instructions)
    }

    // --- Activity Launcher UI Helpers ---

    fun listInstalledPackages(query: String? = null, includeSystem: Boolean = true): List<AppPackageSummary> =
        container.toolRegistry.listInstalledPackages(query, includeSystem)

    fun listActivitiesForPackage(packageOrApp: String, filter: String? = null): List<AppActivityEntry> =
        container.toolRegistry.listActivitiesForPackage(packageOrApp, filter).second

    fun pinActivityShortcut(entry: AppActivityEntry): Boolean =
        container.toolRegistry.pinActivityShortcut(entry)

    fun launchActivityEntry(
        entry: AppActivityEntry,
        extrasJson: String? = null,
        onResult: (Boolean, String) -> Unit,
    ) {
        viewModelScope.launch {
            val res = container.toolRegistry.executeTool(
                ToolCallInput(
                    id = "act_${System.currentTimeMillis()}",
                    name = "launch_app_activity",
                    args = buildJsonObject {
                        put("package_or_app", entry.packageName)
                        put("activity_name", entry.className)
                        if (!extrasJson.isNullOrBlank()) put("extras_json", extrasJson)
                    },
                )
            )
            onResult(res.ok, res.displaySummary)
        }
    }

    fun resolveConfirmation(requestId: String, decision: ConfirmationDecision) {
        container.confirmationGate.resolve(requestId, decision)
    }

    fun resolvePermissionPrompt(requestId: String, granted: Boolean) {
        container.permissionBroker.resolve(requestId, granted)
    }

    // --- Voice Live & Vision ---

    fun startVoice() {
        container.voiceController.startSession()
    }

    fun stopVoice() {
        container.voiceController.stopSession()
        loadActiveSessionMessages()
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

    fun sendVoiceCameraStreamFrame(jpegBytes: ByteArray) {
        container.voiceController.sendCameraStreamFrame(jpegBytes)
    }

    fun setVoiceCameraStreaming(active: Boolean, useFrontCamera: Boolean) {
        container.voiceController.setCameraStreaming(active, useFrontCamera)
    }

    fun toggleGuidedVision() {
        container.voiceController.toggleGuidedVision()
    }

    fun interruptLiveOutput() {
        container.voiceController.interruptLiveOutput()
    }

    // --- Settings Updates ---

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
        interruptLiveResponses: Boolean = settings.value.interruptLiveResponses,
        speakSpeedLabel: String = settings.value.speakSpeedLabel,
        translateLanguage: String = settings.value.translateLanguage,
        guidedVisionEnabled: Boolean = settings.value.guidedVisionEnabled,
    ) {
        viewModelScope.launch {
            container.settingsRepository.update {
                val updated = it.copy(
                    voiceInputMode = inputMode,
                    voiceOutputRoute = outputRoute,
                    busNoiseGuard = busNoiseGuard,
                    interruptLiveResponses = interruptLiveResponses,
                    speakSpeedLabel = speakSpeedLabel,
                    translateLanguage = translateLanguage,
                    guidedVisionEnabled = guidedVisionEnabled,
                )
                container.voiceController.syncAudioOptions(updated)
                updated
            }
        }
    }

    fun updateLockScreenAndMemory(
        allowLockScreenOverlay: Boolean,
        allowLockScreenSensitive: Boolean,
        useSavedMemory: Boolean,
    ) {
        viewModelScope.launch {
            container.settingsRepository.update {
                it.copy(
                    allowLockScreenOverlay = allowLockScreenOverlay,
                    allowLockScreenSensitive = allowLockScreenSensitive,
                    useSavedMemory = useSavedMemory,
                )
            }
        }
    }

    fun updateV06Controls(
        floatingBubbleEnabled: Boolean,
        autoStartVoiceOnShortcut: Boolean,
        autoAnnounceNotifications: AutoAnnounceMode,
    ) {
        viewModelScope.launch {
            container.settingsRepository.update {
                it.copy(
                    floatingBubbleEnabled = floatingBubbleEnabled,
                    autoStartVoiceOnShortcut = autoStartVoiceOnShortcut,
                    autoAnnounceNotifications = autoAnnounceNotifications,
                )
            }
        }
    }

    fun updateSiriParitySettings(
        siriPauseTime: SiriPauseTime,
        speakRateMultiplier: Float,
        alwaysShowRequest: Boolean,
        silentResponsesOnly: Boolean,
        autoSendMessages: Boolean,
        reduceInterruptionsMode: Boolean,
        excludedApps: Set<String>,
    ) {
        viewModelScope.launch {
            container.settingsRepository.update {
                val updated = it.copy(
                    siriPauseTime = siriPauseTime,
                    speakRateMultiplier = speakRateMultiplier.coerceIn(0.6f, 2.0f),
                    alwaysShowRequest = alwaysShowRequest,
                    silentResponsesOnly = silentResponsesOnly,
                    autoSendMessages = autoSendMessages,
                    reduceInterruptionsMode = reduceInterruptionsMode,
                    excludedApps = excludedApps,
                )
                container.voiceController.syncAudioOptions(updated)
                updated
            }
        }
    }

    fun updateMyCardProfile(
        displayName: String,
        pronunciation: String,
        homeAddress: String,
        workAddress: String,
        schoolAddress: String,
        emergencyContact: String,
    ) {
        container.memoryStore.updateUserProfile {
            it.copy(
                displayName = displayName,
                pronunciation = pronunciation,
                homeAddress = homeAddress,
                workAddress = workAddress,
                schoolAddress = schoolAddress,
                emergencyContact = emergencyContact,
            )
        }
    }

    fun setMyCardRelationship(relation: String, contactName: String) {
        container.memoryStore.setRelationship(relation, contactName)
    }

    fun removeMyCardRelationship(relation: String) {
        container.memoryStore.removeRelationship(relation)
    }

    fun saveVocalShortcut(phrase: String, actionType: String, target: String) {
        container.memoryStore.saveVocalShortcut(phrase, actionType, target)
    }

    fun deleteVocalShortcut(id: String) {
        container.memoryStore.deleteVocalShortcut(id)
    }

    fun saveWebMonitor(title: String, url: String, keyword: String) {
        container.memoryStore.saveWebMonitor(title, url, keyword)
    }

    fun deleteWebMonitor(id: String) {
        container.memoryStore.deleteWebMonitor(id)
    }

    fun checkWebMonitorsNow(onDone: (String) -> Unit) {
        viewModelScope.launch {
            val res = container.toolRegistry.executeTool(
                ToolCallInput(
                    id = "wm_${System.currentTimeMillis()}",
                    name = "safari_ai_tools",
                    args = buildJsonObject { put("action", "notify_check") },
                ),
            )
            onDone(res.displaySummary)
        }
    }

    fun runNamedTimerAction(
        action: String,
        label: String,
        minutes: Int? = null,
        onDone: ((String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val res = container.toolRegistry.executeTool(
                ToolCallInput(
                    id = "tm_${System.currentTimeMillis()}",
                    name = "manage_multi_timers",
                    args = buildJsonObject {
                        put("action", action)
                        put("label", label)
                        if (minutes != null) put("minutes", minutes)
                    },
                ),
            )
            onDone?.invoke(res.displaySummary)
        }
    }

    fun runParkedCarAction(
        action: String,
        note: String? = null,
        floor: String? = null,
        onDone: ((String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val res = container.toolRegistry.executeTool(
                ToolCallInput(
                    id = "car_${System.currentTimeMillis()}",
                    name = "manage_parked_car",
                    args = buildJsonObject {
                        put("action", action)
                        if (!note.isNullOrBlank()) put("note", note)
                        if (!floor.isNullOrBlank()) put("floor", floor)
                    },
                ),
            )
            onDone?.invoke(res.displaySummary)
        }
    }

    fun updateSmartHomeAndMcp(
        homeAssistantUrl: String,
        homeAssistantToken: String,
        customMcpUrl: String,
        customMcpToken: String,
    ) {
        viewModelScope.launch {
            container.settingsRepository.update {
                it.copy(
                    homeAssistantUrl = homeAssistantUrl.trim(),
                    customMcpUrl = customMcpUrl.trim(),
                )
            }
            if (homeAssistantToken.isNotBlank()) {
                container.settingsRepository.setHomeAssistantToken(homeAssistantToken.trim())
            }
            if (customMcpToken.isNotBlank()) {
                container.settingsRepository.setCustomMcpToken(customMcpToken.trim())
            }
        }
    }

    fun hasHomeAssistantToken(): Boolean = container.settingsRepository.hasHomeAssistantToken()

    fun clearSessionApprovals() {
        container.confirmationGate.clearSessionApprovals()
    }

    fun clearAuditLog() {
        container.auditLogStore.clear()
    }

    private fun buildTextSystemInstruction(
        deviceSummary: String,
        settings: AgentSettings,
    ): String = buildString {
        appendLine("You are PhoneAgent, a complete on-device Android AI assistant with Shizuku/root shell capabilities and native Android assistant tools.")
        val activeGem = container.memoryStore.activeGem()
        if (activeGem.instructions.isNotBlank()) {
            appendLine("Active Persona (${activeGem.name}): ${activeGem.instructions}")
        }
        val memoryBlock = if (settings.useSavedMemory) container.memoryStore.savedMemoryPromptBlock() else ""
        if (memoryBlock.isNotBlank()) {
            appendLine(memoryBlock)
        }
        val profile = container.memoryStore.getUserProfile()
        if (profile.displayName.isNotBlank() || profile.homeAddress.isNotBlank() || profile.workAddress.isNotBlank() || profile.relationships.isNotEmpty()) {
            append("My Card: ")
            val parts = mutableListOf<String>()
            if (profile.displayName.isNotBlank()) parts += "Name=${profile.displayName}"
            if (profile.homeAddress.isNotBlank()) parts += "Home=${profile.homeAddress}"
            if (profile.workAddress.isNotBlank()) parts += "Work=${profile.workAddress}"
            if (profile.relationships.isNotEmpty()) {
                parts += "Relations=${profile.relationships.entries.joinToString(", ") { "${it.key}->${it.value}" }}"
            }
            appendLine(parts.joinToString(" | "))
        }
        if (settings.silentResponsesOnly) {
            appendLine("Silent Responses Mode: Keep responses concise and text-focused unless audio is explicitly requested.")
        }
        if (settings.excludedApps.isNotEmpty()) {
            appendLine("Privacy Excluded Apps (${settings.excludedApps.size}): ${settings.excludedApps.joinToString(", ")} — do not inspect their screens or notifications.")
        }
        if (!settings.translateLanguage.equals("off", ignoreCase = true) && settings.translateLanguage.isNotBlank()) {
            appendLine("Translation Preference: Respond in or translate as requested for ${settings.translateLanguage}.")
        }
        appendLine("The user may be commuting (on a bus, metro, or walking), so keep answers concise, scannable, and action-oriented.")
        appendLine("Use dedicated free tools before run_shell: web_search, deep_research, read_webpage, get_weather, get_location, search_places, youtube_info, news_briefing, dictionary_lookup, calculate_and_convert, random_utility, world_clock, stopwatch, sleep_timer, flashlight_brightness, focus_profile, call_audio_route, screen_record, spell_nato, emergency_check_in, close_assistant, writing_tools, safari_ai_tools, manage_my_card, manage_excluded_apps, search_personal_context, get_call_context, organize_reminders_calendar, notification_intelligence, manage_parked_car, navigate_with_options, accessibility_reader, manage_multi_timers, set_repeating_alarm, manage_vocal_shortcuts, device_help, extended_system_control, volume_control, set_ringer_mode, media_control, play_media, get_now_playing, launch_song_search, set_brightness, set_dnd, set_flashlight, set_battery_saver, set_alarm, set_timer, manage_clock, list_apps, launch_app, list_app_activities, launch_app_activity, open_url, navigate_to, search_contacts, query_calendar, add_calendar_event, manage_calendar, manage_notes, manage_reminders, manage_routines, manage_saved_info, manage_gems, manage_scheduled_actions, create_canvas, search_past_chats, place_call, phone_call_action, send_sms, send_app_message, read_notifications, reply_to_notification, dismiss_notification, search_device_photos, clipboard_control, open_camera, take_screenshot, see_screen, get_screen_ui, ui_interact, toggle_connectivity, toggle_system_setting, open_settings, find_my_phone, get_device_diagnostics, smart_home_control, custom_mcp_call, speak_aloud, device_power.")
        appendLine("Screen reading & accurate clicking rules: you have multiple inspection ways — call see_screen (combined visual reading + multi-window UI nodes + display pixel size) OR get_screen_ui (multi-window clickable/editable/scrollable nodes with exact centerX/centerY and uiautomator fallback). When clicking/typing ('click this then click that'), ALWAYS prefer semantic ui_interact(action=\"click_text\", text=...) / click_id / input_text(target_hint=...) / scroll_down / scroll_up, or pass exact centerX/centerY from get_screen_ui/postActionUiNodes rather than guessing coordinates (or pass normalized=true for 0..1000 coords).")
        appendLine("When the user says to close/hide/shut down the assistant or stop voice mode, call close_assistant.")
        appendLine("When creating long reports, HTML mini-apps, slide outlines, or code files, consider saving them to Canvas via create_canvas so the user can edit, preview, and export them.")
        appendLine("When a user invokes a routine (e.g. 'Good morning', 'Commute Mode', 'Quiet Transit'), call manage_routines(action=\"run\", name=...) and execute its steps.")
        appendLine("When using run_shell: prefer read-only whitelisted commands; current security mode: ${settings.securityMode.name}; set agentMarkedRisky=true in AUTO_AGENT mode for mutating commands; never print secrets or keys.")
        appendLine()
        append(deviceSummary)
    }
}
