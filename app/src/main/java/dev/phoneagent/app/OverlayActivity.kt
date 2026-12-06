package dev.phoneagent.app

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.phoneagent.app.data.AuditEntry
import dev.phoneagent.app.data.AuditOutcome
import dev.phoneagent.app.data.SavedChatMessage
import dev.phoneagent.app.gemini.ChatRole
import dev.phoneagent.app.gemini.ImageAttachment
import dev.phoneagent.app.security.SecretRedactor
import dev.phoneagent.app.service.PhoneAgentAccessibilityService
import dev.phoneagent.app.ui.screens.ConfirmationModal
import dev.phoneagent.app.ui.theme.CyanAccent
import dev.phoneagent.app.ui.theme.EmeraldSafe
import dev.phoneagent.app.ui.theme.MidnightBorder
import dev.phoneagent.app.ui.theme.MidnightCard
import dev.phoneagent.app.ui.theme.MidnightSurface
import dev.phoneagent.app.ui.theme.PhoneAgentTheme
import dev.phoneagent.app.ui.theme.RoseRisk
import dev.phoneagent.app.ui.theme.TextPrimary
import dev.phoneagent.app.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/**
 * Gemini-style translucent assistant sheet launched over any foreground app via
 * Default Digital Assistant (`ACTION_ASSIST`), Voice Command, or Quick Settings Tile.
 */
class OverlayActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as PhoneAgentApplication).container
        val settings = container.currentSettings.value
        setShowWhenLocked(settings.allowLockScreenOverlay)

        val a11yPkg = PhoneAgentAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
        val screenUiText = PhoneAgentAccessibilityService.instance?.captureScreenNodes(60)?.second
            ?.mapNotNull { n -> listOf(n.text, n.contentDescription).firstOrNull { it.isNotBlank() } }
            ?.distinct()
            ?.take(25)
            ?.joinToString(" | ")
            .orEmpty()

        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isLocked = km?.isKeyguardLocked == true
        val autoVoice = intent?.action == Intent.ACTION_VOICE_COMMAND

        setContent {
            PhoneAgentTheme {
                OverlayAssistantSheet(
                    container = container,
                    foregroundPackage = a11yPkg,
                    capturedUiSummary = screenUiText,
                    isDeviceLocked = isLocked,
                    autoStartVoiceHint = autoVoice,
                    onOpenFullApp = { openVoice ->
                        val i = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra(EXTRA_START_VOICE, openVoice)
                            if (openVoice) {
                                putExtra(VoiceLaunchExtras.EXTRA_AUTO_START_VOICE, true)
                                putExtra(VoiceLaunchExtras.EXTRA_LAUNCH_SOURCE, "overlay")
                            }
                        }
                        startActivity(i)
                        finish()
                    },
                    onDismiss = { finish() },
                )
            }
        }
    }

    companion object {
        const val ACTION_TILE_OVERLAY = "dev.phoneagent.app.ACTION_TILE_OVERLAY"
        const val EXTRA_START_VOICE = "extra_start_voice"
    }
}

@Composable
private fun OverlayAssistantSheet(
    container: PhoneAgentContainer,
    foregroundPackage: String?,
    capturedUiSummary: String,
    isDeviceLocked: Boolean,
    autoStartVoiceHint: Boolean,
    onOpenFullApp: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var promptText by remember { mutableStateOf("") }
    var answerText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var capturedScreenJpeg by remember { mutableStateOf<ByteArray?>(null) }

    val pendingConfirmations by container.confirmationGate.pendingRequests.collectAsStateWithLifecycle()

    LaunchedEffect(container) {
        container.voiceController.closeAssistantEvents.collect { mode ->
            if (mode == "overlay" || mode == "all") {
                onDismiss()
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!isDeviceLocked && container.screenCaptureManager.hasZeroPromptCapture()) {
            val cap = container.screenCaptureManager.captureOnce(maxDim = 1024, quality = 72)
            if (cap.ok) capturedScreenJpeg = cap.jpegBytes
        }
        if (autoStartVoiceHint) {
            onOpenFullApp(true)
        }
    }

    val contextualLabel = remember(foregroundPackage) {
        val pkg = foregroundPackage.orEmpty().lowercase()
        when {
            pkg.contains("youtube") -> "Ask about this video"
            pkg.contains("pdf") || pkg.contains("adobe") || pkg.contains("docs") -> "Ask about this PDF"
            pkg.contains("chrome") || pkg.contains("firefox") || pkg.contains("browser") -> "Ask about this page"
            else -> "Ask about this screen"
        }
    }

    fun submitOverlayQuery(question: String, includeScreen: Boolean = false) {
        val clean = question.trim()
        if (clean.isEmpty() || busy) return
        val key = container.settingsRepository.getApiKey()?.trim().orEmpty()
        if (key.isEmpty()) {
            errorText = "Configure your Gemini API key in PhoneAgent Settings first."
            return
        }
        busy = true
        errorText = null
        scope.launch {
            runCatching {
                val settings = container.currentSettings.value
                val deviceCtx = container.contextCollector.collect(container.commandExecutor.status.value).toPromptSummary()
                val gem = container.memoryStore.activeGem()
                val mem = if (settings.useSavedMemory) container.memoryStore.savedMemoryPromptBlock() else ""
                val sys = buildString {
                    appendLine("You are PhoneAgent Overlay invoked over the user's current Android screen.")
                    if (gem.instructions.isNotBlank()) appendLine("Active Persona (${gem.name}): ${gem.instructions}")
                    if (mem.isNotBlank()) appendLine(mem)
                    if (!foregroundPackage.isNullOrBlank()) appendLine("Underlying app: $foregroundPackage")
                    if (includeScreen && capturedUiSummary.isNotBlank()) {
                        appendLine("Underlying screen UI text: $capturedUiSummary")
                    }
                    appendLine("Be concise and mobile-friendly.")
                    appendLine(deviceCtx)
                }
                val photo = if (includeScreen) capturedScreenJpeg?.let { ImageAttachment(it, "image/jpeg", "screen.jpg") } else null
                val turn = container.textAgent.runTurn(
                    apiKey = key,
                    model = settings.textModel,
                    userMessage = clean,
                    systemInstruction = sys,
                    thinkingLevel = settings.textThinkingLevel,
                    imageAttachment = photo,
                    toolDispatcher = container.toolRegistry,
                )
                val safeAnswer = SecretRedactor.redact(turn.text).ifBlank { "Done." }
                answerText = safeAnswer
                container.chatHistoryStore.appendToSessionOrNew(
                    newMessages = listOf(
                        SavedChatMessage(role = ChatRole.USER, text = clean, hasAttachment = photo != null),
                        SavedChatMessage(role = ChatRole.ASSISTANT, text = safeAnswer, modelUsed = turn.modelUsed),
                    ),
                    source = "overlay",
                    defaultTitle = clean.take(40),
                )
                container.auditLogStore.record(
                    AuditEntry(
                        actionName = "overlay_turn",
                        detail = clean.take(120),
                        backend = "Overlay",
                        riskLevel = "SAFE",
                        outcome = AuditOutcome.ALLOWED,
                        resultSummary = safeAnswer.take(100),
                    )
                )
            }.onFailure { err ->
                errorText = SecretRedactor.redact(err.message ?: "Overlay request failed")
            }
            busy = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .clickable(enabled = false) {},
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MidnightSurface,
            border = BorderStroke(1.dp, MidnightBorder),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = CyanAccent)
                        Text(
                            text = if (isDeviceLocked) "PhoneAgent (Lock Screen)" else "PhoneAgent Overlay",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = { onOpenFullApp(false) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = "Open full app", tint = CyanAccent)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close overlay", tint = TextSecondary)
                        }
                    }
                }

                // Contextual action chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!isDeviceLocked) {
                        OverlayChip(contextualLabel, CyanAccent) {
                            submitOverlayQuery("Analyze and summarize what is on my current screen.", includeScreen = true)
                        }
                    }
                    OverlayChip("Live Voice", EmeraldSafe) {
                        onOpenFullApp(true)
                    }
                    OverlayChip("Weather") { submitOverlayQuery("What is the current weather?") }
                    OverlayChip("Notifications") { submitOverlayQuery("Read and summarize my recent notifications.") }
                    OverlayChip("10m Timer") { submitOverlayQuery("Set a 10 minute timer.") }
                }

                if (busy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(vertical = 8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = CyanAccent, strokeWidth = 2.dp)
                        Text("Thinking...", color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                    }
                }

                errorText?.let { err ->
                    Text(err, color = RoseRisk, style = MaterialTheme.typography.bodyMedium)
                }

                answerText?.let { ans ->
                    Surface(
                        color = MidnightCard,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MidnightBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(ans, color = TextPrimary, style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                IconButton(
                                    onClick = { container.readAloudManager.speak("overlay", ans) },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(Icons.Rounded.VolumeUp, contentDescription = "Listen", tint = CyanAccent)
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = promptText,
                        onValueChange = { promptText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Ask PhoneAgent anything...") },
                        maxLines = 4,
                        shape = RoundedCornerShape(20.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CyanAccent,
                            unfocusedBorderColor = MidnightBorder,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                        ),
                    )
                    Button(
                        onClick = { onOpenFullApp(true) },
                        modifier = Modifier.size(54.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MidnightCard, contentColor = CyanAccent),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    ) {
                        Icon(Icons.Rounded.Mic, contentDescription = "Voice Live")
                    }
                    Button(
                        onClick = {
                            val q = promptText
                            promptText = ""
                            submitOverlayQuery(q, includeScreen = capturedScreenJpeg != null)
                        },
                        enabled = promptText.isNotBlank() && !busy,
                        modifier = Modifier.size(54.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = Color(0xFF041421)),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send")
                    }
                }
            }
        }

        pendingConfirmations.firstOrNull()?.let { request ->
            ConfirmationModal(
                request = request,
                onDecision = { decision -> container.confirmationGate.resolve(request.id, decision) },
            )
        }
    }
}

@Composable
private fun OverlayChip(label: String, accent: Color = TextSecondary, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MidnightCard,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
        modifier = Modifier.heightIn(min = 44.dp),
    ) {
        Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
            Text(label, color = if (accent == TextSecondary) TextPrimary else accent, style = MaterialTheme.typography.labelLarge)
        }
    }
}
