package dev.phoneagent.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.SecurityMode
import dev.phoneagent.app.gemini.ChatRole
import dev.phoneagent.app.gemini.ImageAttachment
import dev.phoneagent.app.gemini.ToolTraceItem
import dev.phoneagent.app.privilege.PrivilegeBackend
import dev.phoneagent.app.privilege.PrivilegeSnapshot
import dev.phoneagent.app.tools.ScreenBitmapUtils
import dev.phoneagent.app.ui.AssistantUiState
import dev.phoneagent.app.ui.UiChatItem
import dev.phoneagent.app.ui.theme.AmberWarn
import dev.phoneagent.app.ui.theme.CyanAccent
import dev.phoneagent.app.ui.theme.EmeraldSafe
import dev.phoneagent.app.ui.theme.MidnightBg
import dev.phoneagent.app.ui.theme.MidnightBorder
import dev.phoneagent.app.ui.theme.MidnightCard
import dev.phoneagent.app.ui.theme.MidnightSurface
import dev.phoneagent.app.ui.theme.RoseRisk
import dev.phoneagent.app.ui.theme.TextPrimary
import dev.phoneagent.app.ui.theme.TextSecondary

private data class QuickActionChip(
    val label: String,
    val prompt: String,
)

private val COMMUTER_QUICK_ACTIONS = listOf(
    QuickActionChip("Morning Briefing", "Run my Morning Briefing routine."),
    QuickActionChip("Weather", "What is the weather right now?"),
    QuickActionChip("Top News", "Give me today's top news headlines."),
    QuickActionChip("Commute Mode", "Run my Commute Mode routine."),
    QuickActionChip("Battery & Net", "Check my battery level, charging state, Wi-Fi, and mobile network status."),
    QuickActionChip("What's on screen?", "Read what is currently on my screen and summarize it."),
    QuickActionChip("Read Notifications", "Read my recent notifications and summarize anything important."),
    QuickActionChip("Now Playing", "What song or media is playing right now?"),
    QuickActionChip("Mute Media", "Mute media volume right now."),
    QuickActionChip("DND Priority", "Set Do Not Disturb to priority only."),
    QuickActionChip("15m Timer", "Set a 15 minute timer."),
    QuickActionChip("Flashlight", "Toggle the flashlight."),
)

@Composable
fun AssistantScreen(
    uiState: AssistantUiState,
    settings: AgentSettings,
    privilegeStatus: PrivilegeSnapshot,
    activeGemName: String,
    speakingMessageId: String?,
    onSendMessage: (String, List<ImageAttachment>) -> Unit,
    onClearChat: () -> Unit,
    onNewChatSession: () -> Unit,
    onNavigateToVoice: () -> Unit,
    onNavigateToHub: () -> Unit,
    onToggleSpeak: (String, String) -> Unit,
    onOpenCanvas: (String, String, String) -> Unit,
    onConsumeSharedPrompt: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var inputText by rememberSaveable { mutableStateOf("") }
    val pendingAttachments = remember { mutableStateListOf<ImageAttachment>() }
    var showAttachMenu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    LaunchedEffect(uiState.pendingSharedText) {
        val incoming = uiState.pendingSharedText
        if (!incoming.isNullOrBlank()) {
            inputText = incoming
            onConsumeSharedPrompt()
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            val jpeg = ScreenBitmapUtils.bitmapToScaledJpeg(
                bitmap = bitmap,
                maxDim = 1024,
                quality = 78,
                recycleInput = false,
            )
            pendingAttachments += ImageAttachment(jpeg, "image/jpeg", "camera.jpg")
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            readUriAsAttachment(context, uri, forceImageCompress = true)?.let {
                pendingAttachments += it
            }
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            readUriAsAttachment(context, uri, forceImageCompress = false)?.let {
                pendingAttachments += it
            }
        }
    }

    LaunchedEffect(uiState.messages.size, uiState.isBusy) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MidnightBg),
    ) {
        // Top status strip
        Surface(
            color = MidnightSurface,
            border = BorderStroke(1.dp, MidnightBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val (backendLabel, backendColor) = when (privilegeStatus.activeBackend) {
                        PrivilegeBackend.SHIZUKU -> "Shizuku" to EmeraldSafe
                        PrivilegeBackend.ROOT -> "Root" to AmberWarn
                        PrivilegeBackend.NONE -> "Native" to CyanAccent
                    }
                    StatusChip(text = backendLabel, accent = backendColor)

                    val secColor = when (settings.securityMode) {
                        SecurityMode.ASK_RISKY -> CyanAccent
                        SecurityMode.AUTO_AGENT -> AmberWarn
                        SecurityMode.DISABLED -> RoseRisk
                    }
                    StatusChip(text = settings.securityMode.label, accent = secColor)

                    StatusChip(text = settings.textModel, accent = TextSecondary)
                    Surface(
                        color = CyanAccent.copy(alpha = 0.13f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.4f)),
                        modifier = Modifier.clickable { onNavigateToHub() },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(13.dp))
                            Text(activeGemName, style = MaterialTheme.typography.labelMedium, color = CyanAccent, maxLines = 1)
                        }
                    }
                }

                IconButton(
                    onClick = onNewChatSession,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "New Chat",
                        tint = CyanAccent,
                    )
                }

                if (uiState.messages.isNotEmpty()) {
                    IconButton(
                        onClick = onClearChat,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Clear chat",
                            tint = TextSecondary,
                        )
                    }
                }
            }
        }

        // Chat Messages
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (uiState.messages.isEmpty() && !uiState.isBusy) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        color = CyanAccent.copy(alpha = 0.12f),
                        shape = CircleShape,
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.3f)),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier
                                .padding(18.dp)
                                .size(34.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Ready for your commute",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Tap a quick action above, ask anything below, or switch to Voice for hands-free Gemini 3.8 Live.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(uiState.messages, key = { it.id }) { msg ->
                        ChatBubble(
                            item = msg,
                            isSpeaking = speakingMessageId == "msg_${msg.id}",
                            onToggleSpeak = { onToggleSpeak("msg_${msg.id}", msg.text) },
                            onOpenCanvas = {
                                val firstLine = msg.text.lineSequence().firstOrNull()?.take(36)?.ifBlank { "Assistant Draft" } ?: "Assistant Draft"
                                val fmt = if (msg.text.contains("<html", ignoreCase = true)) "html" else "markdown"
                                onOpenCanvas(firstLine, msg.text, fmt)
                            },
                            onCopy = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("PhoneAgent", msg.text))
                            },
                        )
                    }

                    if (uiState.isBusy) {
                        item(key = "busy_indicator") {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MidnightSurface,
                                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.4f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = CyanAccent,
                                    )
                                    Text(
                                        text = uiState.activeToolName?.let { "Running $it..." }
                                            ?: "Thinking...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = CyanAccent,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Thumb-zone Commuter Quick Actions (hidden while keyboard is open so typing has max space)
        if (!isImeVisible) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                COMMUTER_QUICK_ACTIONS.forEach { action ->
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MidnightCard,
                        border = BorderStroke(1.dp, MidnightBorder),
                        modifier = Modifier
                            .heightIn(min = 56.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(enabled = !uiState.isBusy) {
                                onSendMessage(action.prompt, emptyList())
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = CyanAccent,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        // Thumb-zone composer
        Surface(
            color = MidnightSurface,
            border = BorderStroke(1.dp, MidnightBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (pendingAttachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 12.dp, end = 12.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pendingAttachments.forEachIndexed { idx, att ->
                            Surface(
                                color = EmeraldSafe.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, EmeraldSafe.copy(alpha = 0.5f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "${att.fileName.ifBlank { att.mimeType }} (${att.bytes.size / 1024} KB)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = EmeraldSafe,
                                        maxLines = 1,
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Remove attachment",
                                        tint = EmeraldSafe,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clickable { pendingAttachments.removeAt(idx) },
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MidnightCard,
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { onNavigateToVoice() },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Mic,
                                contentDescription = "Open Voice Live",
                                tint = CyanAccent,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }

                    Box {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MidnightCard,
                            border = BorderStroke(1.dp, MidnightBorder),
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .clickable { showAttachMenu = true },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.AttachFile,
                                    contentDescription = "Attach file, photo, or camera",
                                    tint = TextPrimary,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = showAttachMenu,
                            onDismissRequest = { showAttachMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Take Camera Photo") },
                                leadingIcon = { Icon(Icons.Rounded.CameraAlt, contentDescription = null) },
                                onClick = {
                                    showAttachMenu = false
                                    cameraLauncher.launch(null)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Pick Photo from Gallery") },
                                leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null) },
                                onClick = {
                                    showAttachMenu = false
                                    galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Attach PDF / Audio / Doc / Code") },
                                leadingIcon = { Icon(Icons.Rounded.Description, contentDescription = null) },
                                onClick = {
                                    showAttachMenu = false
                                    fileLauncher.launch(arrayOf("application/pdf", "text/*", "audio/*", "image/*"))
                                },
                            )
                        }
                    }

                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp, max = 180.dp),
                        placeholder = {
                            Text("Ask PhoneAgent...", color = TextSecondary)
                        },
                        minLines = 1,
                        maxLines = 6,
                        shape = RoundedCornerShape(18.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CyanAccent,
                            unfocusedBorderColor = MidnightBorder,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedContainerColor = MidnightBg,
                            unfocusedContainerColor = MidnightBg,
                        ),
                    )

                    val canSend = (inputText.isNotBlank() || pendingAttachments.isNotEmpty()) && !uiState.isBusy
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = if (canSend) CyanAccent else MidnightCard,
                        modifier = Modifier
                            .size(58.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(enabled = canSend) {
                                val toSend = inputText
                                val atts = pendingAttachments.toList()
                                inputText = ""
                                pendingAttachments.clear()
                                onSendMessage(toSend, atts)
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send",
                                tint = if (canSend) Color(0xFF041421) else TextSecondary,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusChip(text: String, accent: Color) {
    Surface(
        color = accent.copy(alpha = 0.13f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun ChatBubble(
    item: UiChatItem,
    isSpeaking: Boolean,
    onToggleSpeak: () -> Unit,
    onOpenCanvas: () -> Unit,
    onCopy: () -> Unit,
) {
    val isUser = item.role == ChatRole.USER
    val bubbleColor = when {
        item.isError -> RoseRisk.copy(alpha = 0.14f)
        isUser -> Color(0xFF0D3A58)
        else -> MidnightSurface
    }
    val borderColor = when {
        item.isError -> RoseRisk.copy(alpha = 0.55f)
        isUser -> CyanAccent.copy(alpha = 0.45f)
        else -> MidnightBorder
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 6.dp,
                bottomEnd = if (isUser) 6.dp else 18.dp,
            ),
            color = bubbleColor,
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier.widthIn(max = 330.dp),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (item.isError) RoseRisk else TextPrimary,
                )

                if (item.toolTraces.isNotEmpty()) {
                    ToolTracesSection(traces = item.toolTraces)
                }

                if (!isUser && !item.isError) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.modelUsed.orEmpty(),
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            IconButton(onClick = onToggleSpeak, modifier = Modifier.size(34.dp)) {
                                Icon(
                                    imageVector = if (isSpeaking) Icons.Rounded.Stop else Icons.Rounded.VolumeUp,
                                    contentDescription = if (isSpeaking) "Stop listening" else "Listen",
                                    tint = if (isSpeaking) RoseRisk else CyanAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(onClick = onOpenCanvas, modifier = Modifier.size(34.dp)) {
                                Icon(
                                    imageVector = Icons.Rounded.Description,
                                    contentDescription = "Open in Canvas",
                                    tint = CyanAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(onClick = onCopy, modifier = Modifier.size(34.dp)) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = "Copy",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }
                    }
                } else {
                    item.modelUsed?.let { model ->
                        Text(
                            text = model,
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary,
                        )
                    }
                }
            }
        }
    }
}

private fun readUriAsAttachment(
    context: Context,
    uri: Uri,
    forceImageCompress: Boolean,
): ImageAttachment? = runCatching {
    val mime = context.contentResolver.getType(uri) ?: if (forceImageCompress) "image/jpeg" else "application/octet-stream"
    var name = uri.lastPathSegment ?: "file"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) name = c.getString(0) ?: name
    }
    val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    if (rawBytes.size > 15 * 1024 * 1024) return null
    if (mime.startsWith("image/") && (forceImageCompress || rawBytes.size > 1_200_000)) {
        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
        if (bmp != null) {
            val scaled = ScreenBitmapUtils.bitmapToScaledJpeg(bmp, maxDim = 1280, quality = 80, recycleInput = true)
            return@runCatching ImageAttachment(scaled, "image/jpeg", name)
        }
    }
    ImageAttachment(rawBytes, mime, name)
}.getOrNull()

@Composable
private fun ToolTracesSection(traces: List<ToolTraceItem>) {
    var expanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            color = MidnightCard,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MidnightBorder),
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Build,
                    contentDescription = null,
                    tint = CyanAccent,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "${traces.size} tool ${if (traces.size == 1) "call" else "calls"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = CyanAccent,
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                traces.forEach { trace ->
                    val statusColor = if (trace.ok) EmeraldSafe else RoseRisk
                    Surface(
                        color = MidnightBg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MidnightBorder),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = if (trace.ok) {
                                            Icons.Rounded.CheckCircle
                                        } else {
                                            Icons.Rounded.ErrorOutline
                                        },
                                        contentDescription = null,
                                        tint = statusColor,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = trace.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = TextPrimary,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                Text(
                                    text = "${trace.backend} · ${if (trace.ok) "OK" else "FAIL"}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = statusColor,
                                )
                            }
                            if (trace.summary.isNotBlank()) {
                                Text(
                                    text = trace.summary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
