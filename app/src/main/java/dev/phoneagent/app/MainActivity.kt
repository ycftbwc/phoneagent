package dev.phoneagent.app

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import dev.phoneagent.app.gemini.ImageAttachment
import dev.phoneagent.app.service.FloatingAssistService
import dev.phoneagent.app.tools.PermissionPromptRequest
import dev.phoneagent.app.tools.ScreenBitmapUtils
import dev.phoneagent.app.tools.SpecialPermissionKind
import dev.phoneagent.app.ui.PhoneAgentViewModel
import dev.phoneagent.app.ui.screens.AssistantScreen
import dev.phoneagent.app.ui.screens.AuditScreen
import dev.phoneagent.app.ui.screens.CanvasModal
import dev.phoneagent.app.ui.screens.ConfirmationModal
import dev.phoneagent.app.ui.screens.HubScreen
import dev.phoneagent.app.ui.screens.OnboardingScreen
import dev.phoneagent.app.ui.screens.PermissionPromptModal
import dev.phoneagent.app.ui.screens.SettingsScreen
import dev.phoneagent.app.ui.screens.VoiceScreen
import dev.phoneagent.app.ui.theme.CyanAccent
import dev.phoneagent.app.ui.theme.MidnightBg
import dev.phoneagent.app.ui.theme.MidnightCard
import dev.phoneagent.app.ui.theme.MidnightSurface
import dev.phoneagent.app.ui.theme.PhoneAgentTheme
import dev.phoneagent.app.ui.theme.TextSecondary

private enum class AgentTab(val label: String, val icon: ImageVector) {
    CHAT("Chat", Icons.Rounded.ChatBubbleOutline),
    VOICE("Voice", Icons.Rounded.Mic),
    HUB("Hub", Icons.Rounded.AutoAwesome),
    AUDIT("Audit", Icons.Rounded.History),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

class MainActivity : ComponentActivity() {
    private val latestIntent = mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        latestIntent.value = intent
        val launchedFromAssist = intent?.action == Intent.ACTION_ASSIST ||
            intent?.getBooleanExtra(OverlayActivity.EXTRA_START_VOICE, false) == true ||
            intent?.getBooleanExtra(VoiceLaunchExtras.EXTRA_AUTO_START_VOICE, false) == true
        setContent {
            PhoneAgentTheme {
                PhoneAgentRoot(
                    startOnVoice = launchedFromAssist,
                    incomingIntent = latestIntent.value,
                    onConsumeIncomingIntent = { latestIntent.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        latestIntent.value = intent
    }
}

@Composable
private fun PhoneAgentRoot(
    startOnVoice: Boolean,
    incomingIntent: Intent?,
    onConsumeIncomingIntent: () -> Unit,
    viewModel: PhoneAgentViewModel = viewModel(),
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val apiKeyPresent by viewModel.apiKeyPresent.collectAsStateWithLifecycle()
    val privilegeStatus by viewModel.privilegeStatus.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val auditEntries by viewModel.auditEntries.collectAsStateWithLifecycle()
    val pendingConfirmations by viewModel.pendingConfirmations.collectAsStateWithLifecycle()
    val pendingPermissions by viewModel.pendingPermissions.collectAsStateWithLifecycle()
    val permissionSummary by viewModel.permissionSummary.collectAsStateWithLifecycle()
    val permissionStatusNote by viewModel.permissionStatusNote.collectAsStateWithLifecycle()
    val memorySnapshot by viewModel.memorySnapshot.collectAsStateWithLifecycle()
    val chatSessions by viewModel.chatSessions.collectAsStateWithLifecycle()
    val activeSessionId by viewModel.activeSessionId.collectAsStateWithLifecycle()
    val activeCanvasDoc by viewModel.activeCanvasDoc.collectAsStateWithLifecycle()
    val speakingMessageId by viewModel.speakingMessageId.collectAsStateWithLifecycle()

    val appContainer = (context.applicationContext as PhoneAgentApplication).container
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiScope = rememberCoroutineScope()
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissionSummary()
                if (appContainer.currentSettings.value.floatingBubbleEnabled &&
                    FloatingAssistService.hasOverlayPermission(context)
                ) {
                    FloatingAssistService.start(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var currentTab by rememberSaveable {
        mutableStateOf(if (startOnVoice) AgentTab.VOICE else AgentTab.CHAT)
    }

    LaunchedEffect(settings.floatingBubbleEnabled) {
        if (settings.floatingBubbleEnabled && FloatingAssistService.hasOverlayPermission(context)) {
            FloatingAssistService.start(context)
        } else if (!settings.floatingBubbleEnabled) {
            FloatingAssistService.stop(context)
        }
    }

    LaunchedEffect(appContainer) {
        appContainer.voiceController.closeAssistantEvents.collect { mode ->
            when (mode) {
                "all" -> (context as? Activity)?.finish()
                "voice" -> currentTab = AgentTab.CHAT
            }
        }
    }

    LaunchedEffect(incomingIntent) {
        val intent = incomingIntent ?: return@LaunchedEffect
        val autoStartVoice = intent.getBooleanExtra(VoiceLaunchExtras.EXTRA_AUTO_START_VOICE, false)
        val goVoice = intent.getBooleanExtra(OverlayActivity.EXTRA_START_VOICE, false) || autoStartVoice
        if (goVoice) {
            currentTab = AgentTab.VOICE
            if (autoStartVoice) {
                val hasMic = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (hasMic) {
                    viewModel.startVoice()
                }
            }
        } else {
            when (intent.action) {
                Intent.ACTION_PROCESS_TEXT -> {
                    val selected = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
                    if (selected.isNotBlank()) {
                        viewModel.stageSharedPrompt("Use writing_tools or help me proofread, rewrite, summarize, or act on this selected text:\n\n$selected")
                        currentTab = AgentTab.CHAT
                    }
                }

                Intent.ACTION_SEND -> {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                    @Suppress("DEPRECATION")
                    val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    val att = streamUri?.let { readSharedUri(context, it) }
                    if (att != null) {
                        viewModel.sendMessage(
                            text = sharedText.ifBlank { "Analyze this shared file/image." },
                            attachments = listOf(att),
                        )
                    } else if (sharedText.isNotBlank()) {
                        viewModel.stageSharedPrompt(sharedText)
                    }
                    currentTab = AgentTab.CHAT
                }

                Intent.ACTION_SEND_MULTIPLE -> {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                    @Suppress("DEPRECATION")
                    val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    }
                    val atts = uris.orEmpty().take(5).mapNotNull { readSharedUri(context, it) }
                    if (atts.isNotEmpty()) {
                        viewModel.sendMessage(
                            text = sharedText.ifBlank { "Analyze these shared files/images." },
                            attachments = atts,
                        )
                    } else if (sharedText.isNotBlank()) {
                        viewModel.stageSharedPrompt(sharedText)
                    }
                    currentTab = AgentTab.CHAT
                }
            }
        }
        onConsumeIncomingIntent()
    }

    // Track active permission prompt ID for ActivityResult callbacks
    var activePermissionPrompt by remember { mutableStateOf<PermissionPromptRequest?>(null) }

    // Guided batch "Give All Permissions" queue for special Settings screens
    val specialSettingsQueue = remember { mutableStateListOf<SpecialPermissionKind>() }

    lateinit var launchNextSpecialFromQueue: () -> Unit

    val queuedSpecialLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshPermissionSummary()
        launchNextSpecialFromQueue()
    }

    launchNextSpecialFromQueue = {
        viewModel.refreshPermissionSummary()
        val next = specialSettingsQueue.removeFirstOrNull()
        if (next == null) {
            val s = viewModel.permissionSummary.value
            viewModel.setPermissionStatusNote(
                "Permission check finished (${s.totalGranted}/${s.totalCount} active)."
            )
        } else {
            val intent = when (next) {
                SpecialPermissionKind.WRITE_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
                SpecialPermissionKind.NOTIFICATION_POLICY ->
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                SpecialPermissionKind.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
                SpecialPermissionKind.NOTIFICATION_LISTENER ->
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                SpecialPermissionKind.ACCESSIBILITY ->
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                SpecialPermissionKind.SHIZUKU -> null
            }
            if (intent != null) {
                runCatching { queuedSpecialLauncher.launch(intent) }
                    .onFailure { launchNextSpecialFromQueue() }
            } else {
                launchNextSpecialFromQueue()
            }
        }
    }

    val batchRuntimePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissionSummary()
        val summary = viewModel.permissionSummary.value
        specialSettingsQueue.clear()
        if (!summary.canWriteSettings) specialSettingsQueue.add(SpecialPermissionKind.WRITE_SETTINGS)
        if (!summary.canNotificationPolicy) specialSettingsQueue.add(SpecialPermissionKind.NOTIFICATION_POLICY)
        if (!summary.canDrawOverlays) specialSettingsQueue.add(SpecialPermissionKind.OVERLAY)
        if (!summary.notificationListenerEnabled) specialSettingsQueue.add(SpecialPermissionKind.NOTIFICATION_LISTENER)
        launchNextSpecialFromQueue()
    }

    fun startGiveAllPermissions() {
        uiScope.launch {
            viewModel.grantAllViaPrivilegeIfPossible()
            val missingRuntime = viewModel.missingRuntimePermissions()
            if (missingRuntime.isNotEmpty()) {
                batchRuntimePermissionLauncher.launch(missingRuntime.toTypedArray())
            } else {
                val summary = viewModel.permissionSummary.value
                specialSettingsQueue.clear()
                if (!summary.canWriteSettings) specialSettingsQueue.add(SpecialPermissionKind.WRITE_SETTINGS)
                if (!summary.canNotificationPolicy) specialSettingsQueue.add(SpecialPermissionKind.NOTIFICATION_POLICY)
                if (!summary.canDrawOverlays) specialSettingsQueue.add(SpecialPermissionKind.OVERLAY)
                if (!summary.notificationListenerEnabled) specialSettingsQueue.add(SpecialPermissionKind.NOTIFICATION_LISTENER)
                if (specialSettingsQueue.isNotEmpty()) {
                    launchNextSpecialFromQueue()
                }
            }
        }
    }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val prompt = activePermissionPrompt
        activePermissionPrompt = null
        if (prompt != null) {
            val allGranted = prompt.runtimePermissions.all { perm ->
                grants[perm] == true
            }
            viewModel.resolvePermissionPrompt(prompt.id, allGranted)
        }
    }

    val specialSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val prompt = activePermissionPrompt
        activePermissionPrompt = null
        if (prompt != null) {
            val granted = when (prompt.specialPermission) {
                SpecialPermissionKind.WRITE_SETTINGS ->
                    Settings.System.canWrite(context)

                SpecialPermissionKind.NOTIFICATION_POLICY -> {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.isNotificationPolicyAccessGranted == true
                }

                SpecialPermissionKind.OVERLAY ->
                    Settings.canDrawOverlays(context)

                SpecialPermissionKind.ACCESSIBILITY,
                SpecialPermissionKind.NOTIFICATION_LISTENER,
                SpecialPermissionKind.SHIZUKU,
                null -> true
            }
            viewModel.resolvePermissionPrompt(prompt.id, granted)
        }
    }

    fun handleGrantPermissionPrompt(prompt: PermissionPromptRequest) {
        if (prompt.runtimePermissions.isNotEmpty()) {
            activePermissionPrompt = prompt
            runtimePermissionLauncher.launch(prompt.runtimePermissions.toTypedArray())
            return
        }

        when (prompt.specialPermission) {
            SpecialPermissionKind.WRITE_SETTINGS -> {
                activePermissionPrompt = prompt
                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
                specialSettingsLauncher.launch(intent)
            }

            SpecialPermissionKind.NOTIFICATION_POLICY -> {
                activePermissionPrompt = prompt
                specialSettingsLauncher.launch(
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                )
            }

            SpecialPermissionKind.ACCESSIBILITY -> {
                activePermissionPrompt = prompt
                specialSettingsLauncher.launch(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                )
            }

            SpecialPermissionKind.NOTIFICATION_LISTENER -> {
                activePermissionPrompt = prompt
                specialSettingsLauncher.launch(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                )
            }

            SpecialPermissionKind.SHIZUKU -> {
                viewModel.requestShizukuPermission()
                viewModel.resolvePermissionPrompt(prompt.id, true)
            }

            SpecialPermissionKind.OVERLAY -> {
                activePermissionPrompt = prompt
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
                specialSettingsLauncher.launch(intent)
            }

            null -> {
                viewModel.resolvePermissionPrompt(prompt.id, false)
            }
        }
    }

    val density = LocalDensity.current
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0

    Box(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding(),
    ) {
        if (!settings.onboarded) {
            OnboardingScreen(
                settings = settings,
                uiState = uiState,
                apiKeyPresent = apiKeyPresent,
                privilegeStatus = privilegeStatus,
                onRefreshPrivileges = { viewModel.refreshPrivileges(probeRoot = true) },
                onRequestShizuku = { viewModel.requestShizukuPermission() },
                onTestAndContinue = { key ->
                    viewModel.saveAndTestApiKey(key, completeOnboarding = true)
                },
                onSaveWithoutTesting = { key ->
                    viewModel.saveApiKeyOffline(key, completeOnboarding = true)
                },
                onContinueIfConfigured = { viewModel.skipOnboardingIfConfigured() },
                onSelectSecurityMode = { mode -> viewModel.updateSecurityMode(mode) },
            )
        } else {
            Scaffold(
                containerColor = MidnightBg,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (!isImeVisible) {
                        NavigationBar(
                            containerColor = MidnightSurface,
                            modifier = Modifier.heightIn(min = 76.dp),
                        ) {
                            AgentTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    icon = {
                                        Icon(
                                            imageVector = tab.icon,
                                            contentDescription = tab.label,
                                            modifier = Modifier.size(26.dp),
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = CyanAccent,
                                        selectedTextColor = CyanAccent,
                                        indicatorColor = MidnightCard,
                                        unselectedIconColor = TextSecondary,
                                        unselectedTextColor = TextSecondary,
                                    ),
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                val contentModifier = Modifier.padding(innerPadding)
                when (currentTab) {
                    AgentTab.CHAT -> AssistantScreen(
                        uiState = uiState,
                        settings = settings,
                        privilegeStatus = privilegeStatus,
                        activeGemName = memorySnapshot.gems.firstOrNull { it.id == memorySnapshot.activeGemId }?.name ?: "Default",
                        speakingMessageId = speakingMessageId,
                        onSendMessage = { text, atts -> viewModel.sendMessage(text, atts) },
                        onClearChat = { viewModel.clearChat() },
                        onNewChatSession = { viewModel.createNewChatSession() },
                        onNavigateToVoice = { currentTab = AgentTab.VOICE },
                        onNavigateToHub = { currentTab = AgentTab.HUB },
                        onToggleSpeak = { id, text -> viewModel.toggleSpeakMessage(id, text) },
                        onOpenCanvas = { title, content, format -> viewModel.openCanvasForText(title, content, format) },
                        onConsumeSharedPrompt = { viewModel.consumeSharedPrompt() },
                        modifier = contentModifier,
                    )

                    AgentTab.VOICE -> VoiceScreen(
                        voiceState = voiceState,
                        settings = settings,
                        onStartVoice = { viewModel.startVoice() },
                        onStopVoice = { viewModel.stopVoice() },
                        onToggleMute = { viewModel.toggleVoiceMute() },
                        onPushToTalkChanged = { viewModel.setPushToTalkPressed(it) },
                        onSendVoiceText = { viewModel.sendVoiceText(it) },
                        onUpdateVoiceOptions = { inputMode, outputRoute, busNoiseGuard ->
                            viewModel.updateVoiceOptions(inputMode, outputRoute, busNoiseGuard)
                        },
                        hasZeroPromptScreenCapture = { viewModel.hasZeroPromptScreenCapture() },
                        onCreateMediaProjectionIntent = { viewModel.createMediaProjectionIntent() },
                        onStartScreenShareDirect = { viewModel.startScreenShareDirect() },
                        onStopScreenShare = { viewModel.stopScreenShare() },
                        onAttachMediaProjectionAndShare = { code, data ->
                            viewModel.attachMediaProjectionAndShare(code, data)
                        },
                        onSendVoiceCameraFrame = { bytes -> viewModel.sendVoiceCameraFrame(bytes) },
                        onSendVoiceCameraStreamFrame = { bytes -> viewModel.sendVoiceCameraStreamFrame(bytes) },
                        onSetCameraStreaming = { active, front -> viewModel.setVoiceCameraStreaming(active, front) },
                        onToggleGuidedVision = { viewModel.toggleGuidedVision() },
                        onInterruptLiveOutput = { viewModel.interruptLiveOutput() },
                        modifier = contentModifier,
                    )

                    AgentTab.HUB -> HubScreen(
                        snapshot = memorySnapshot,
                        sessions = chatSessions,
                        activeSessionId = activeSessionId,
                        onSelectChatSession = { id ->
                            viewModel.selectChatSession(id)
                            currentTab = AgentTab.CHAT
                        },
                        onNewChatSession = {
                            viewModel.createNewChatSession()
                            currentTab = AgentTab.CHAT
                        },
                        onDeleteChatSession = { id -> viewModel.deleteChatSession(id) },
                        onListPackages = { q, incSys -> viewModel.listInstalledPackages(q, incSys) },
                        onListActivities = { pkg, flt -> viewModel.listActivitiesForPackage(pkg, flt) },
                        onLaunchActivity = { act, extras, cb -> viewModel.launchActivityEntry(act, extras, cb) },
                        onPinActivityShortcut = { act -> viewModel.pinActivityShortcut(act) },
                        onSelectGem = { id -> viewModel.selectGem(id) },
                        onCreateGem = { name, desc, inst -> viewModel.createGem(name, desc, inst) },
                        onDeleteGem = { id -> viewModel.deleteGem(id) },
                        onAddSavedMemory = { fact, cat -> viewModel.addSavedMemory(fact, cat) },
                        onDeleteSavedMemory = { id -> viewModel.deleteSavedMemory(id) },
                        onAddScheduledAction = { title, prompt, cadence ->
                            viewModel.addScheduledAction(title, prompt, cadence)
                        },
                        onToggleScheduledAction = { id -> viewModel.toggleScheduledAction(id) },
                        onRunScheduledActionNow = { id -> viewModel.runScheduledActionNow(id) },
                        onDeleteScheduledAction = { id -> viewModel.deleteScheduledAction(id) },
                        onRunRoutinePrompt = { prompt ->
                            currentTab = AgentTab.CHAT
                            viewModel.sendMessage(prompt)
                        },
                        onAddNote = { t, c, l -> viewModel.addNote(t, c, l) },
                        onDeleteNote = { id -> viewModel.deleteNote(id) },
                        onCompleteReminder = { id -> viewModel.completeReminder(id) },
                        onDeleteReminder = { id -> viewModel.deleteReminder(id) },
                        onOpenCanvasDoc = { doc -> viewModel.openCanvasDoc(doc) },
                        onCreateBlankCanvas = { viewModel.openCanvasForText("New Document", "# Untitled\n", "markdown") },
                        onDeleteCanvasDoc = { id -> viewModel.deleteCanvasDoc(id) },
                        onTimerAction = { action, label, mins, cb ->
                            viewModel.runNamedTimerAction(action, label, mins, cb)
                        },
                        onParkedCarAction = { action, note, floor, cb ->
                            viewModel.runParkedCarAction(action, note, floor, cb)
                        },
                        onSaveVocalShortcut = { phrase, actionType, target ->
                            viewModel.saveVocalShortcut(phrase, actionType, target)
                        },
                        onDeleteVocalShortcut = { id -> viewModel.deleteVocalShortcut(id) },
                        onSaveWebMonitor = { title, url, keyword ->
                            viewModel.saveWebMonitor(title, url, keyword)
                        },
                        onDeleteWebMonitor = { id -> viewModel.deleteWebMonitor(id) },
                        onCheckWebMonitorsNow = { cb -> viewModel.checkWebMonitorsNow(cb) },
                        onUpdateMyCard = { name, pron, home, work, school, emerg ->
                            viewModel.updateMyCardProfile(name, pron, home, work, school, emerg)
                        },
                        onSetRelationship = { rel, target -> viewModel.setMyCardRelationship(rel, target) },
                        onRemoveRelationship = { rel -> viewModel.removeMyCardRelationship(rel) },
                        modifier = contentModifier,
                    )

                    AgentTab.AUDIT -> AuditScreen(
                        entries = auditEntries,
                        onClearLog = { viewModel.clearAuditLog() },
                        onClearSessionApprovals = { viewModel.clearSessionApprovals() },
                        modifier = contentModifier,
                    )

                    AgentTab.SETTINGS -> SettingsScreen(
                        settings = settings,
                        uiState = uiState,
                        apiKeyPresent = apiKeyPresent,
                        privilegeStatus = privilegeStatus,
                        permissionSummary = permissionSummary,
                        permissionStatusNote = permissionStatusNote,
                        onSaveAndTestApiKey = { key ->
                            viewModel.saveAndTestApiKey(key, completeOnboarding = false)
                        },
                        onClearApiKey = { viewModel.clearApiKey() },
                        onUpdateModels = { textModel, liveModel, voiceName ->
                            viewModel.updateModels(textModel, liveModel, voiceName)
                        },
                        onUpdateThinkingLevels = { textLevel, liveLevel ->
                            viewModel.updateThinkingLevels(textLevel, liveLevel)
                        },
                        onUpdatePrivilegePreference = { pref ->
                            viewModel.updatePrivilegePreference(pref)
                        },
                        onRefreshPrivileges = { viewModel.refreshPrivileges(probeRoot = true) },
                        onRequestShizuku = { viewModel.requestShizukuPermission() },
                        onGrantAllPermissions = { startGiveAllPermissions() },
                        onUpdateSecurityMode = { mode -> viewModel.updateSecurityMode(mode) },
                        onClearSessionApprovals = { viewModel.clearSessionApprovals() },
                        onUpdateVoiceOptions = { inputMode, outputRoute, busNoiseGuard, interruptLive, speed, translateLang, guidedVision ->
                            viewModel.updateVoiceOptions(
                                inputMode = inputMode,
                                outputRoute = outputRoute,
                                busNoiseGuard = busNoiseGuard,
                                interruptLiveResponses = interruptLive,
                                speakSpeedLabel = speed,
                                translateLanguage = translateLang,
                                guidedVisionEnabled = guidedVision,
                            )
                        },
                        onUpdateLockScreenAndMemory = { lockOverlay, lockSensitive, useMemory ->
                            viewModel.updateLockScreenAndMemory(lockOverlay, lockSensitive, useMemory)
                        },
                        hasHomeAssistantToken = viewModel.hasHomeAssistantToken(),
                        onSaveSmartHomeAndMcp = { haUrl, haTok, mcpUrl, mcpTok ->
                            viewModel.updateSmartHomeAndMcp(haUrl, haTok, mcpUrl, mcpTok)
                        },
                        onUpdateV06Controls = { bubble, autoVoice, announce ->
                            viewModel.updateV06Controls(bubble, autoVoice, announce)
                        },
                        onUpdateSiriParity = { pause, rate, alwaysShow, silentOnly, autoSend, reduceInterrupt, excluded ->
                            viewModel.updateSiriParitySettings(
                                siriPauseTime = pause,
                                speakRateMultiplier = rate,
                                alwaysShowRequest = alwaysShow,
                                silentResponsesOnly = silentOnly,
                                autoSendMessages = autoSend,
                                reduceInterruptionsMode = reduceInterrupt,
                                excludedApps = excluded,
                            )
                        },
                        modifier = contentModifier,
                    )
                }
            }
        }

        // Canvas Editor / Preview Modal
        activeCanvasDoc?.let { doc ->
            CanvasModal(
                doc = doc,
                onSave = { id, title, format, content ->
                    viewModel.saveCanvasEdits(id, title, format, content)
                },
                onClose = { viewModel.closeCanvas() },
            )
        }

        // Security Confirmation Modal Overlay
        pendingConfirmations.firstOrNull()?.let { request ->
            ConfirmationModal(
                request = request,
                onDecision = { decision ->
                    viewModel.resolveConfirmation(request.id, decision)
                },
            )
        }

        // Runtime / Special Permission Prompt Overlay
        if (pendingConfirmations.isEmpty()) {
            pendingPermissions.firstOrNull()?.let { prompt ->
                PermissionPromptModal(
                    request = prompt,
                    onGrantClick = { handleGrantPermissionPrompt(prompt) },
                    onDenyClick = { viewModel.resolvePermissionPrompt(prompt.id, false) },
                )
            }
        }
    }
}

private fun readSharedUri(context: Context, uri: Uri): ImageAttachment? = runCatching {
    val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
    var name = uri.lastPathSegment ?: "shared"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) name = c.getString(0) ?: name
    }
    val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    if (raw.size > 15 * 1024 * 1024) return null
    if (mime.startsWith("image/")) {
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size)
        if (bmp != null) {
            val scaled = ScreenBitmapUtils.bitmapToScaledJpeg(bmp, maxDim = 1280, quality = 80, recycleInput = true)
            return@runCatching ImageAttachment(scaled, "image/jpeg", name)
        }
    }
    ImageAttachment(raw, mime, name)
}.getOrNull()
